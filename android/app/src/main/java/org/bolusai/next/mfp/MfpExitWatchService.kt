package org.bolusai.next.mfp

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import org.bolusai.meals.MealKind
import org.bolusai.mfp.MfpDiaryInterpreter
import org.bolusai.mfp.MfpDiaryReader
import org.bolusai.mfp.MfpFailure
import org.bolusai.mfp.MfpPause
import org.bolusai.mfp.MfpSha256
import org.bolusai.mfp.ReadStableMfpDiary
import org.bolusai.next.MainActivity
import org.bolusai.next.application.ImportMfpMeal
import org.bolusai.next.application.MealCoverageNotice
import org.bolusai.next.application.MfpDraftImport
import org.bolusai.next.application.MfpExitRead
import org.bolusai.next.application.ReadMfpOnExit
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.status.TechnicalLog
import org.bolusai.next.ui.MfpExitText
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ADR 0035: notices that the user left the MyFitnessPal app and then reads today's diary, as Legacy's Companion does
 * before it calls Hermes. Here everything happens on the phone.
 *
 * - It is an accessibility service because that is how Android tells an app which activity came to the front without
 *   a process that polls. It asks for window state changes only and declares that it cannot retrieve window content:
 *   it receives a package and a class name and reads nothing of any screen.
 * - Android runs it only after the user enables it in the system settings. Even then it does nothing, and tracks
 *   nothing, unless the link and its «leer al salir» switch are both on.
 * - The reading is the one of the screen: the same session class, the same stable reading, the same import into the
 *   draft. It only writes meal drafts. Nothing is calculated, selected for Bolo or sent anywhere.
 * - During instrumentation the switch is off and forgets, so no test makes it read.
 */
class MfpExitWatchService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val tracker = MfpExitTracker()
    private val reading = AtomicBoolean(false)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (!MainActivity.mfpSwitch(applicationContext).readOnExit) {
            tracker.reset()
            return
        }
        val packageName = event.packageName?.toString() ?: return
        val className = event.className?.toString() ?: return
        // Keyboards, the notification shade and dialogs also change windows; only an activity is an app in front.
        if (!tracker.cares(packageName) || !isActivity(packageName, className)) return
        val candidate = tracker.shown(packageName, SystemClock.elapsedRealtime()) ?: return
        main.postDelayed({ confirm(candidate) }, MfpExitTracker.WAIT_BEFORE_READING_MS)
    }

    override fun onInterrupt() = Unit

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected = true
    }

    override fun onDestroy() {
        connected = false
        main.removeCallbacksAndMessages(null)
        worker.shutdown()
        super.onDestroy()
    }

    private fun isActivity(packageName: String, className: String): Boolean = try {
        packageManager.getActivityInfo(ComponentName(packageName, className), 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** Runs on the main thread once the wait has passed. */
    private fun confirm(candidate: Long) {
        val switch = MainActivity.mfpSwitch(applicationContext)
        if (!switch.readOnExit || !tracker.confirm(candidate, SystemClock.elapsedRealtime())) return
        if (!reading.compareAndSet(false, true)) return
        val session = try {
            MfpWebSession(applicationContext, MainActivity.mfpAnswers)
        } catch (_: RuntimeException) {
            // No usable web view on this phone right now: the diary was not read, and that is said.
            reading.set(false)
            report(switch, MfpExitRead.NotRead(MfpFailure.TRANSPORT_FAILED))
            return
        }
        worker.execute {
            val outcome = try {
                read(session)
            } finally {
                main.post { session.destroy() }
                reading.set(false)
            }
            report(switch, outcome)
        }
    }

    private fun read(session: MfpWebSession): MfpExitRead {
        val context = applicationContext
        val clock = MainActivity.clock
        val stable = ReadStableMfpDiary(MfpDiaryReader { session.read(it) }, MfpPause { Thread.sleep(it) }, INTERPRETER)
        return (MainActivity.mealRepositoryFactory?.invoke(context) ?: SqliteMealRepository(context)).use { meals ->
            val import = ImportMfpMeal({ meals.read(MealKind.DRAFT) }, meals::save)
            ReadMfpOnExit(
                today = { Instant.ofEpochMilli(clock()).atZone(ZoneId.systemDefault()).toLocalDate().toString() },
                read = stable::read,
                clock = clock,
                import = import::import,
            ).run()
        }
    }

    private fun report(switch: MfpLinkSwitch, outcome: MfpExitRead) {
        switch.noteExitRead(MfpExitNote(MainActivity.clock(), MfpExitText.summary(outcome)))
        // ADR 0065: «Estado» shows the last correct reading and the last error, as codes only.
        val (result, code) = when (outcome) {
            MfpExitRead.DayUnknown -> DiagnosticOutcome.FAILED to "mfp.exit.day_unknown"
            is MfpExitRead.NotRead -> DiagnosticOutcome.FAILED to outcome.failure.code
            is MfpExitRead.Read -> if (outcome.notSaved.isEmpty() && outcome.changed.isEmpty()) DiagnosticOutcome.OK to "mfp.exit.read_ok"
                else DiagnosticOutcome.FAILED to "mfp.exit.incomplete"
        }
        TechnicalLog.record(applicationContext, DiagnosticSources.MFP_EXIT, result, code, MainActivity.clock())
        // ADR 0064: a meal already dosed in part says what is covered and what is new; read only, after saving.
        val coverage = (outcome as? MfpExitRead.Read)?.saved?.map { MfpDraftImport.draftId(it.meal) }
            ?.let { MealCoverageNotice.read(applicationContext, it) }.orEmpty()
        MfpReviewNotifier(applicationContext).show(outcome, coverage)
        // ADR 0108: with Next already open, Bolo lists the meal at once; the notice is not the only way to it.
        if ((outcome as? MfpExitRead.Read)?.saved?.isNotEmpty() == true) main.post { draftsSaved?.invoke() }
    }

    companion object {
        private val INTERPRETER = MfpDiaryInterpreter(MfpSha256 { text ->
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        })

        /**
         * Whether Android has this service bound in this process right now. The setting alone does not say it: seen on
         * the Pixel on 2026-11-29, after the app was stopped by a test run the system kept the service enabled and
         * listed it as crashed, unbound, until the user switched it off and on. A new process starts at `false`.
         */
        @Volatile internal var connected: Boolean = false
            private set

        /** Called on the main thread after a reading saved drafts; set by the activity only while it is resumed. */
        @Volatile internal var draftsSaved: (() -> Unit)? = null

        /** Whether the user has enabled this service in the system settings. Read only; Next never enables it. */
        internal fun enabledBySystem(context: Context): Boolean {
            val own = ComponentName(context, MfpExitWatchService::class.java)
            return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == own }
        }
    }
}
