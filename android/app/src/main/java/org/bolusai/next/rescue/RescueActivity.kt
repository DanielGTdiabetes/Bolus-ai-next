package org.bolusai.next.rescue

import android.app.Activity
import android.app.DatePickerDialog
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import org.bolusai.meallog.MealAppendOutcome
import org.bolusai.meallog.MealClock
import org.bolusai.meallog.MealHistoryLog
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.alerts.GlucoseAlerts
import org.bolusai.next.application.TemporaryModeInputs
import org.bolusai.next.externalsync.ExternalSync
import org.bolusai.next.suggestions.IsfSuggestionNotices
import org.bolusai.next.ui.AmountStepper
import org.bolusai.next.ui.DuoIcon
import org.bolusai.next.ui.DuoTone
import org.bolusai.next.ui.FormKit
import org.bolusai.next.ui.PressFeedback
import org.bolusai.next.ui.ShareArc
import org.bolusai.next.ui.ThemePreference
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The form «He tomado hidratos» (ADR 0113): grams, hour and one «Guardar». It is opened from the notice of the risk of
 * hypoglycaemia, its full screen, its episode in Compañero and the low-glucose guide of Bolo. Like the full screen of ADR
 * 0098 it shows over the lock screen, so it can be answered where that notice was; it shows nothing but its own fields
 * and stores nothing until the person presses «Guardar». Then it notes the carbohydrates in the meal log, marked as a
 * rescue, and answers the pending notice of the risk of hypoglycaemia. It never computes, proposes or notes a dose.
 * Not exported: only Next opens it.
 */
class RescueActivity : Activity() {
    private lateinit var form: RescueForm
    private lateinit var column: LinearLayout
    private var rejection: String? = null
    private var saved: RescueChange.Valid? = null
    private val zone: ZoneId get() = ZoneId.systemDefault()

    /** ADR 0100: the theme chosen in Ajustes → Apariencia, as [MainActivity]. */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        ThemePreference.override(newBase.resources.configuration, ThemePreference.read(newBase))
            ?.let(::applyOverrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        title = RescueText.TITLE
        restore(savedInstanceState)
        if (savedInstanceState == null) answered(intent)
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            fitsSystemWindows = true
            column = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val side = (20 * resources.displayMetrics.density).toInt()
                setPadding(side, side, side, side)
            }
            addView(column, -1, -2)
        })
        render()
    }

    /** Opened again while still on screen: what is being typed stays; after a stored rescue it is a new form. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        answered(intent)
        if (saved != null) {
            restore(null)
            render()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(EVENT, form.eventId)
        outState.putLong(OPENED, form.openedAtEpochMs)
        outState.putString(CARBS, form.carbs)
        outState.putString(WHEN, form.whenText)
        outState.putString(REJECTION, rejection)
        saved?.let {
            outState.putString(SAVED_CARBS, it.carbsText)
            outState.putLong(SAVED_AT, it.takenAtEpochMs)
        }
    }

    private fun restore(state: Bundle?) {
        val event = state?.getString(EVENT)
        val carbs = state?.getString(CARBS)
        val whenText = state?.getString(WHEN)
        form = if (event != null && carbs != null && whenText != null) RescueForm(event, state.getLong(OPENED), carbs, whenText)
            else RescueForm.opened(MainActivity.mealEventIds(), MainActivity.clock(), zone)
        rejection = state?.getString(REJECTION)
        saved = state?.getString(SAVED_CARBS)?.let { RescueChange.Valid(it, state.getLong(SAVED_AT)) }
    }

    /**
     * ADR 0091: the notice whose button was pressed goes away at once, and with it its sound. The episode is not answered
     * yet: leaving without «Guardar» keeps it pending, and it notifies again as any other.
     */
    private fun answered(intent: Intent?) {
        intent?.getStringExtra(EXTRA_EPISODE)?.let { GlucoseAlerts.withdraw(applicationContext, it) }
    }

    @Suppress("DEPRECATION") // Android 8.0 has only the window flag; 8.1 and later have the activity call.
    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
        else window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
    }

    private val countdown = Runnable { if (!isFinishing && !isDestroyed && saved != null) render() }

    private fun render() {
        column.removeCallbacks(countdown)
        column.removeAllViews()
        val kit = FormKit(this)
        val stored = saved
        if (stored != null) {
            // ADR 0126: what is left of the 15 minutes, kept up to date while the screen is open.
            val left = org.bolusai.hyporescue.HypoRescueRules.recheckAt(stored.takenAtEpochMs) - MainActivity.clock()
            val whole = org.bolusai.hyporescue.HypoRescueRules.RECHECK_MINUTES * 60_000L
            if (left > 0) {
                column.addView(ShareArc(this, 14f).show(left.toDouble() / whole, R.color.glucose_in,
                    "${(left + 59_999) / 60_000}", "min", 48f), LinearLayout.LayoutParams(kit.dp(176), kit.dp(176)).apply {
                    gravity = android.view.Gravity.CENTER_HORIZONTAL
                    topMargin = kit.dp(24)
                    bottomMargin = kit.dp(24)
                })
                column.postDelayed(countdown, 15_000)
            }
            kit.saved(column, RescueText.SAVED, RescueText.savedLines(stored, MainActivity.clock(), zone,
                HypoRescueNotices.allowed(this)), TAG, RescueText.CLOSE) { finish() }
        } else {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                tag = TAG
                column.addView(this, LinearLayout.LayoutParams(-1, -2))
            }
            box.addView(DuoIcon.tile(this, R.drawable.ic_meal, DuoTone.RED, 112),
                LinearLayout.LayoutParams(kit.dp(112), kit.dp(112)).apply {
                    gravity = android.view.Gravity.CENTER_HORIZONTAL
                    topMargin = kit.dp(12)
                    bottomMargin = kit.dp(12)
                })
            kit.views.title(box, RescueText.TITLE, "$TAG:title", 24f).apply {
                gravity = android.view.Gravity.CENTER
                if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }
            AmountStepper.field(this, box, kit, RescueText.CARBS, "$TAG:carbs", form.carbs, CARBS_STEP, "g") { form = form.copy(carbs = it) }
            kit.field(box, RescueText.WHEN, "$TAG:when", form.whenText) { form = form.copy(whenText = it) }.apply {
                inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_NORMAL
            }
            kit.views.inline(box, RescueText.CALENDAR, "$TAG:when:pick", true, ::pickWhen)
            rejection?.let {
                kit.views.text(box, RescueText.rejected(it), "$TAG:rejected", 15f, false, R.color.error_text).apply {
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
            }
            kit.views.primary(box, RescueText.SAVE, "$TAG:save", true, ::save)
            kit.views.secondary(box, RescueText.CANCEL, "$TAG:cancel", true) { finish() }
        }
        PressFeedback.install(column)
    }

    /** Date and then time pickers; the result is the same text the field accepts. */
    private fun pickWhen() {
        val pattern = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm")
        val start = runCatching { LocalDateTime.parse(form.whenText.trim(), pattern) }.getOrNull() ?: LocalDateTime.now(zone)
        DatePickerDialog(this, { _, year, month, day ->
            TimePickerDialog(this, { _, hour, minute ->
                form = form.copy(whenText = pattern.format(LocalDateTime.of(year, month + 1, day, hour, minute)))
                render()
            }, start.hour, start.minute, true).show()
        }, start.year, start.monthValue - 1, start.dayOfMonth).show()
    }

    private fun save() {
        when (val change = RescueEditing.read(form, zone)) {
            is RescueChange.Invalid -> rejection = change.code
            is RescueChange.Valid -> {
                val outcome = MainActivity.mealLogStore(applicationContext).use { store ->
                    MealHistoryLog(store, MealClock { MainActivity.clock() }, IsfSuggestionNotices.writer(this))
                        .noteRescue(form.eventId, change.carbsText, change.takenAtEpochMs, modes())
                }
                if (outcome is MealAppendOutcome.Rejected) {
                    rejection = outcome.code
                } else {
                    rejection = null
                    saved = change
                    stored()
                }
            }
        }
        render()
    }

    /** The temporary modes on now, as any meal noted in Historial carries (ADR 0079); unreadable modes are not guessed. */
    private fun modes() = MainActivity.temporaryModeStore(applicationContext).use {
        TemporaryModeInputs.mealModes(TemporaryModeInputs.state(it.read()), MainActivity.clock())
    }

    /** What follows a change of the meal log, and the answer to the notice this form was opened for. */
    private fun stored() {
        HypoRescueNotices.rescueSaved()
        HypoRescueNotices.check(applicationContext)
        GlucoseAlerts.rescued(applicationContext)
        ExternalSync.schedule(applicationContext)
    }

    companion object {
        /** Prefix of the stable tags of the form. */
        const val TAG = "rescue"
        /** Grams that − and + move the typed amount; a step of the control, not a rule. */
        private const val CARBS_STEP = "5"
        const val EXTRA_EPISODE = "org.bolusai.next.extra.RESCUE_EPISODE"
        private const val EVENT = "rescue.event"
        private const val OPENED = "rescue.opened"
        private const val CARBS = "rescue.carbs"
        private const val WHEN = "rescue.when"
        private const val REJECTION = "rescue.rejection"
        private const val SAVED_CARBS = "rescue.saved_carbs"
        private const val SAVED_AT = "rescue.saved_at"

        /** Opens the form; [episodeId] is the episode whose notice it takes away, null from a screen without one. */
        fun intent(context: Context, episodeId: String?): Intent = Intent(context, RescueActivity::class.java).apply {
            if (episodeId != null) putExtra(EXTRA_EPISODE, episodeId)
        }

        /** The button of the notice of [episodeId]. */
        fun pendingIntent(context: Context, episodeId: String): PendingIntent = PendingIntent.getActivity(context,
            episodeId.hashCode(), intent(context, episodeId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
