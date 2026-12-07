package org.bolusai.next.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import org.bolusai.dexcomg7.DexcomReadingValidity
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.doses.DualReminder
import org.bolusai.next.glucose.dexcom.readDexcomScreen
import org.bolusai.next.modes.SickReminder
import org.bolusai.next.ui.TrendArrows
import org.bolusai.next.ui.UiText
import java.time.ZoneId
import java.util.concurrent.Executors

/**
 * The home-screen widget (ADR 0083): the current glucose with its age, and «Bolo». It reads the same guarded, read-only
 * presentation as Inicio, never calculates, never writes, never uses the network and logs nothing.
 *
 * Redraws: when a Dexcom message is processed (the receiver calls [refresh]); every
 * [GlucoseWidgetBlock.REFRESH_INTERVAL_MS], or at the expiry of the shown number when it comes first, through a
 * non-waking inexact alarm (a widget is only seen with the screen on, and an alarm that comes due while the phone sleeps
 * is delivered when it wakes); and by the system's own `updatePeriodMillis` (30 min), which rearms the alarm after a
 * restart. The system may defer an inexact alarm: the widget therefore always shows the clock time of the measurement
 * and of its own drawing, so it never states an age without the instant it counts from.
 */
internal object GlucoseWidget {
    const val ACTION_TICK = "org.bolusai.next.action.GLUCOSE_WIDGET_TICK"

    /**
     * Navigation only, reusing the actions MainActivity already opens (ADR 0083, decision 4): Inicio and Bolo. Nothing
     * is calculated or selected by opening them.
     */
    const val ACTION_OPEN_HOME = DualReminder.ACTION_OPEN_HOME
    const val ACTION_OPEN_BOLUS = SickReminder.ACTION_OPEN_BOLUS

    /** One drawing at a time, off the main thread and off the Dexcom writer. */
    private val worker = Executors.newSingleThreadExecutor()

    /** A new reading or message was stored: redraw the widgets, if any. Never throws, never blocks the caller. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        worker.execute { draw(app) }
    }

    /** A system update or the alarm, inside a receiver: the broadcast stays alive until the drawing ends. */
    internal fun refresh(context: Context, done: () -> Unit) {
        val app = context.applicationContext
        worker.execute {
            try {
                draw(app)
            } finally {
                done()
            }
        }
    }

    /** No widget left: no more alarms. */
    fun stop(context: Context) {
        try {
            context.getSystemService(AlarmManager::class.java)?.cancel(tickIntent(context.applicationContext))
        } catch (_: RuntimeException) {
            // Nothing to cancel.
        }
    }

    private fun draw(app: Context) {
        try {
            val manager = AppWidgetManager.getInstance(app) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(app, GlucoseWidgetProvider::class.java))
            if (ids.isEmpty()) {
                stop(app)
                return
            }
            val now = System.currentTimeMillis()
            val presentation = read(app, now)
            val view = GlucoseWidgetBlock.view(presentation, ZoneId.systemDefault(), now)
            manager.updateAppWidget(ids, remoteViews(app, view))
            app.getSystemService(AlarmManager::class.java)
                ?.set(AlarmManager.RTC, GlucoseWidgetBlock.nextRefreshAt(view, now), tickIntent(app))
        } catch (_: RuntimeException) {
            // The widget keeps its last drawing, which states its own measurement and drawing times.
        }
    }

    /**
     * ADR 0098: what the widget would show now, for the full screen of the risk of hypoglycaemia. The same read and
     * composition, so that screen never shows a number without its age or an arrow the reading does not carry.
     */
    fun currentView(app: Context, now: Long): GlucoseWidgetView =
        GlucoseWidgetBlock.view(read(app, now), ZoneId.systemDefault(), now)

    /**
     * The latest reading as Inicio reads it. The chart window is not used by the widget: the shortest meaningful span,
     * the validity itself, keeps the read small.
     */
    private fun read(app: Context, now: Long): LatestReadingPresentation = try {
        readDexcomScreen(app, now, windowMs = DexcomReadingValidity.MAX_AGE_MS).latest
    } catch (_: Exception) {
        LatestReadingPresentation.NoReading(NoReadingCause.LOG_UNREADABLE, "dexcom_presentation.read_failed")
    }

    private fun remoteViews(app: Context, view: GlucoseWidgetView): RemoteViews =
        RemoteViews(app.packageName, R.layout.widget_glucose).apply {
            val value = view.value
            if (value != null) {
                // ADR 0090: the arrow after the number, said in words to a screen reader.
                val number = text(app, value)
                setTextViewText(R.id.widget_value, TrendArrows.withValue(number, view.trend))
                setContentDescription(R.id.widget_value, TrendArrows.described(number, view.trend))
                setTextColor(R.id.widget_value, app.getColor(view.heading.ink ?: R.color.primary_text))
                setViewVisibility(R.id.widget_value, View.VISIBLE)
            } else {
                setViewVisibility(R.id.widget_value, View.GONE)
            }
            setTextViewText(R.id.widget_status, text(app, view.status))
            val measured = view.measured
            if (measured != null) {
                setTextViewText(R.id.widget_measured, text(app, measured))
                setViewVisibility(R.id.widget_measured, View.VISIBLE)
            } else {
                setViewVisibility(R.id.widget_measured, View.GONE)
            }
            setTextViewText(R.id.widget_updated, text(app, view.updated))
            setOnClickPendingIntent(R.id.widget_glucose, open(app, ACTION_OPEN_HOME, 0))
            setOnClickPendingIntent(R.id.widget_bolus, open(app, ACTION_OPEN_BOLUS, 1))
        }

    private fun text(app: Context, text: UiText): String = app.getString(text.id, *text.args.toTypedArray())

    private fun open(app: Context, action: String, request: Int): PendingIntent = PendingIntent.getActivity(app, request,
        Intent(app, MainActivity::class.java).setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun tickIntent(app: Context): PendingIntent = PendingIntent.getBroadcast(app, 0,
        Intent(app, GlucoseWidgetProvider::class.java).setAction(ACTION_TICK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}

/**
 * The widget's provider. Not exported: only the system (widget updates) and Next's own alarm reach it. Its only
 * intent filter is the widget update the system requires to list it.
 */
class GlucoseWidgetProvider : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == GlucoseWidget.ACTION_TICK) {
            val pending = goAsync()
            GlucoseWidget.refresh(context) { pending.finish() }
            return
        }
        super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        GlucoseWidget.refresh(context) { pending.finish() }
    }

    override fun onDisabled(context: Context) {
        GlucoseWidget.stop(context)
    }
}
