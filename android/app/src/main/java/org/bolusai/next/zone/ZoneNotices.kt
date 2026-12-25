package org.bolusai.next.zone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.status.TechnicalLog
import org.bolusai.profile.CompareZones
import org.bolusai.profile.ProfileGateState
import org.bolusai.profile.ProfileTimeZone
import org.bolusai.profile.Setting
import org.bolusai.profile.ZoneComparison
import org.bolusai.profile.ZoneNoticeRule
import org.bolusai.profile.ZoneNoticeStep
import org.bolusai.profile.ZoneOffsets
import org.bolusai.profile.ZonePair
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import java.util.concurrent.Executors

/** Barrier for instrumentation (ADR 0120): once active, no check runs, so no test reads the record or shows a notice. */
internal object ZoneNoticeGuard {
    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }
}

/** What the notice remembers: the zone last seen in the settings and the pairs already said, the last one at the end. */
internal data class ZoneNoticeMemory(val savedZone: String? = null, val said: List<ZonePair> = emptyList())

/**
 * The notice's own record (ADR 0120). Not clinical and never read by a calculation: the zone is a copy kept only so a
 * Dexcom reading can check it without opening the settings.
 */
internal interface ZoneNoticeRecord {
    fun read(): ZoneNoticeMemory

    /** Whether [memory] is what the record holds now. */
    fun write(memory: ZoneNoticeMemory): Boolean
}

/** Production record: one private preferences file of the app, left out of the local backup (ADR 0070). */
internal class PreferencesZoneNoticeRecord(context: Context) : ZoneNoticeRecord {
    private val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun read(): ZoneNoticeMemory =
        ZoneNoticeRecordText.decode(preferences.getString(SAVED_ZONE, null), preferences.getString(SAID, null))

    /** Written synchronously, then read back: kept only when the file holds it now. */
    override fun write(memory: ZoneNoticeMemory): Boolean {
        preferences.edit(commit = true) {
            putString(SAVED_ZONE, memory.savedZone)
            putString(SAID, ZoneNoticeRecordText.encode(memory.said))
        }
        return read() == memory
    }

    companion object {
        const val FILE = "zone-notice"
        private const val SAVED_ZONE = "saved_zone"
        private const val SAID = "said"
    }
}

/** Text of the record: one pair per line, `saved|phone`. What is not a pair or a zone name is dropped, never guessed. */
internal object ZoneNoticeRecordText {
    fun encode(said: List<ZonePair>): String = said.joinToString("\n") { "${it.savedId}|${it.phoneId}" }

    fun decode(savedZone: String?, said: String?) = ZoneNoticeMemory(
        savedZone?.takeIf(ProfileTimeZone::isWellFormed),
        said.orEmpty().lines().mapNotNull { line ->
            line.split('|').takeIf { it.size == 2 && it.none(String::isBlank) }?.let { ZonePair(it[0], it[1]) }
        })
}

/** One check, without Android: what it remembers, says and withdraws. */
internal class ZoneNoticeCheck(
    private val record: ZoneNoticeRecord,
    private val offsets: ZoneOffsets,
    private val canShow: () -> Boolean,
    private val show: (ZoneComparison.Different) -> Unit,
    private val withdraw: () -> Unit,
) {
    /**
     * [settings] is the state of the settings in memory, or null when the caller has none (a Dexcom reading). A read
     * state replaces the remembered zone; without one, or while it is pending or unreadable, the remembered zone is
     * used, and with nothing remembered nothing is said. Returns the outcome worth a line in the technical log.
     */
    fun run(settings: ProfileGateState?, nowEpochMs: Long, phoneId: String): Pair<DiagnosticOutcome, String>? {
        val before = record.read()
        val zone = when (settings) {
            is ProfileGateState.Evaluated -> (settings.latest.content.timeZone as? Setting.Declared)?.value?.id
            is ProfileGateState.Missing -> null
            else -> before.savedZone
        }
        val comparison = CompareZones.at(nowEpochMs, zone?.let { Setting.Declared(ProfileTimeZone(it)) }, phoneId, offsets)
        val step = ZoneNoticeRule.decide(comparison, before.said)
        // With the notices of Next turned off nothing is said, so nothing counts as said either.
        val silent = step is ZoneNoticeStep.Notify && !canShow()
        val said = when (step) {
            ZoneNoticeStep.Keep -> before.said
            is ZoneNoticeStep.Withdraw -> step.said
            is ZoneNoticeStep.Notify -> if (silent) before.said else step.said
        }
        val after = ZoneNoticeMemory(zone, said)
        // Recorded before it is shown: a failure after this point never shows it a second time.
        if (after != before && !record.write(after)) return DiagnosticOutcome.FAILED to RECORD_FAILED
        return when (step) {
            ZoneNoticeStep.Keep -> null
            is ZoneNoticeStep.Withdraw -> { withdraw(); null }
            is ZoneNoticeStep.Notify -> if (silent) null else { show(step.difference); DiagnosticOutcome.OK to NOTIFIED }
        }
    }

    companion object {
        const val NOTIFIED = "zone_notice.notified"
        const val RECORD_FAILED = "zone_notice.record_failed"
        const val RUN_FAILED = "zone_notice.run_failed"
    }
}

/**
 * The notice that the phone is in another time zone than the segments (ADR 0120). One check runs on its own worker when
 * Next is opened, when the settings are read or saved, and with every reading the Dexcom receiver takes in: no alarm and
 * no receiver of its own. It reads no settings; it takes the state the activity holds or the zone it remembers. Nothing
 * is changed: the notice only opens Ajustes → Cálculo, where the person decides.
 */
internal object ZoneNotices {
    const val CHANNEL = "time-zone"
    const val ACTION_OPEN = "org.bolusai.next.action.OPEN_TIME_ZONE"
    private const val NOTICE_TAG = "time-zone"
    private const val NOTICE_ID = 120

    private val worker = Executors.newSingleThreadExecutor()

    /** One check off the caller's thread. Never during instrumentation; never throws. */
    fun check(context: Context, settings: ProfileGateState? = null) {
        if (ZoneNoticeGuard.active) return
        val app = context.applicationContext
        val phoneId = PhoneZone.id()
        worker.execute {
            val now = System.currentTimeMillis()
            val outcome = try {
                val manager = app.getSystemService(NotificationManager::class.java)
                ZoneNoticeCheck(PreferencesZoneNoticeRecord(app), AndroidZoneOffsets, manager::areNotificationsEnabled,
                    { notify(app, manager, it) }, { manager.cancel(NOTICE_TAG, NOTICE_ID) }).run(settings, now, phoneId)
            } catch (_: RuntimeException) {
                DiagnosticOutcome.FAILED to ZoneNoticeCheck.RUN_FAILED
            }
            outcome?.let { (result, code) -> TechnicalLog.record(app, DiagnosticSources.ZONE_NOTICE, result, code, now) }
        }
    }

    private fun notify(context: Context, manager: NotificationManager, difference: ZoneComparison.Different) {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, ZoneText.CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT).apply { description = ZoneText.CHANNEL_ABOUT })
        val open = Intent(context, MainActivity::class.java).setAction(ACTION_OPEN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // ADR 0124: a saved trip already has its plan of the basal; the notice only says where.
        val trip = org.bolusai.next.basal.BasalTrips.now(context, System.currentTimeMillis())
        val text = ZoneText.notice(difference, trip is org.bolusai.next.basal.BasalTripNow.Active)
        manager.notify(NOTICE_TAG, NOTICE_ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(ZoneText.TITLE)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(PendingIntent.getActivity(context, NOTICE_ID, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build())
    }
}
