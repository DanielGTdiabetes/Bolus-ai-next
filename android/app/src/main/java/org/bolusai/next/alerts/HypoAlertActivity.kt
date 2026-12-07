package org.bolusai.next.alerts

import android.animation.ValueAnimator
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.bolusai.dexcomg7.DexcomReadingValidity
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.engine.alerts.AlertAction
import org.bolusai.next.R
import org.bolusai.next.glucose.dexcom.readDexcomScreen
import org.bolusai.next.ui.GlucoseAlertText
import org.bolusai.next.ui.TrendArrows
import org.bolusai.next.ui.UiText
import org.bolusai.next.widget.GlucoseWidgetBlock
import org.bolusai.next.widget.GlucoseWidgetView
import java.lang.ref.WeakReference
import java.time.ZoneId
import java.util.concurrent.Executors

/**
 * The full screen of the risk of hypoglycaemia (ADR 0098). Android opens it from the notice when the phone is locked
 * or its screen is off; it turns the screen on over the lock screen and keeps it on while it is open. The background
 * blinks red (fixed red when the system animations are off), with the title and text of the notice, the latest glucose
 * with its age and its arrow, as the widget shows it, and the three buttons of the notice, which go the same way as
 * the notice's own. It closes with a button, when the notice is withdrawn, and when, back in front, the episode is no
 * longer pending. Not exported: only the app's own notice reaches it.
 */
class HypoAlertActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var blink: ValueAnimator? = null
    private var episodeId: String? = null
    private lateinit var glucoseValue: TextView
    private lateinit var glucoseStatus: TextView
    private lateinit var glucoseMeasured: TextView
    private val tick = object : Runnable {
        override fun run() {
            readGlucose()
            main.postDelayed(this, GlucoseWidgetBlock.REFRESH_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!take(intent)) return
        current = WeakReference(this)
        build(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!take(intent)) return
        build(intent)
    }

    override fun onResume() {
        super.onResume()
        current = WeakReference(this)
        main.post(tick)
        checkStillPending()
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        blink?.cancel()
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    private fun take(intent: Intent?): Boolean {
        val id = intent?.getStringExtra(EXTRA_EPISODE)
        if (id == null) {
            finish()
            return false
        }
        episodeId = id
        return true
    }

    @Suppress("DEPRECATION") // Android 8.0 has only the window flags; 8.1 and later have the activity calls.
    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun line(parent: LinearLayout, value: String, tag: String, size: Float, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            this.tag = tag
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.on_hero))
            if (bold) setTypeface(typeface, Typeface.BOLD)
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }

    private fun build(intent: Intent) {
        val id = requireNotNull(episodeId)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(48), dp(24), dp(32))
        }
        line(column, intent.getStringExtra(EXTRA_TITLE).orEmpty(), TAG_TITLE, 28f, bold = true)
        line(column, intent.getStringExtra(EXTRA_TEXT).orEmpty(), TAG_TEXT, 18f)
        glucoseValue = line(column, "", TAG_GLUCOSE, 48f, bold = true).apply { visibility = View.GONE }
        glucoseStatus = line(column, GlucoseAlertText.FULL_SCREEN_READING, TAG_GLUCOSE_STATUS, 16f)
        glucoseMeasured = line(column, "", TAG_GLUCOSE_MEASURED, 16f).apply { visibility = View.GONE }
        for (action in AlertAction.entries) {
            Button(this).apply {
                text = GlucoseAlertText.action(action)
                tag = "$TAG_ACTION${action.code}"
                isAllCaps = false
                textSize = 20f
                minHeight = dp(64)
                minimumHeight = dp(64)
                setTextColor(getColor(R.color.hypo_alert_dark))
                setBackgroundColor(getColor(R.color.on_hero))
                setOnClickListener { press(id, action) }
                column.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            }
        }
        val page = ScrollView(this).apply {
            isFillViewport = true
            addView(column, -1, -2)
        }
        setContentView(page)
        startBlinking(page)
    }

    /** Blinks between two reds; with the system animations off (accessibility, battery saver) the red stays still. */
    private fun startBlinking(page: View) {
        blink?.cancel()
        val bright = getColor(R.color.hypo_alert_bright)
        page.setBackgroundColor(bright)
        if (!ValueAnimator.areAnimatorsEnabled()) return
        blink = ValueAnimator.ofArgb(bright, getColor(R.color.hypo_alert_dark)).apply {
            duration = BLINK_MS
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { page.setBackgroundColor(it.animatedValue as Int) }
            start()
        }
    }

    private fun text(value: UiText): String = getString(value.id, *value.args.toTypedArray())

    /** The latest reading as the widget composes it: never a number without its age, never an arrow it does not carry. */
    private fun readGlucose() {
        val app = applicationContext
        worker.execute {
            val now = System.currentTimeMillis()
            val presentation = try {
                readDexcomScreen(app, now, windowMs = DexcomReadingValidity.MAX_AGE_MS).latest
            } catch (_: RuntimeException) {
                LatestReadingPresentation.NoReading(NoReadingCause.LOG_UNREADABLE, "dexcom_presentation.read_failed")
            }
            val view = GlucoseWidgetBlock.view(presentation, ZoneId.systemDefault(), now)
            runOnUiThread { if (!isFinishing && !isDestroyed) show(view) }
        }
    }

    private fun show(view: GlucoseWidgetView) {
        if (!::glucoseValue.isInitialized) return
        val value = view.value
        if (value != null) {
            val number = text(value)
            glucoseValue.text = TrendArrows.withValue(number, view.trend)
            glucoseValue.contentDescription = TrendArrows.described(number, view.trend)
            glucoseValue.visibility = View.VISIBLE
        } else {
            glucoseValue.visibility = View.GONE
        }
        glucoseStatus.text = text(view.status)
        val measured = view.measured
        if (measured != null) {
            glucoseMeasured.text = text(measured)
            glucoseMeasured.visibility = View.VISIBLE
        } else {
            glucoseMeasured.visibility = View.GONE
        }
    }

    /** A button: the same way as the notice's own ([GlucoseAlertReceiver]), then the screen closes. */
    private fun press(id: String, action: AlertAction) {
        val act = actions
        if (act != null) act(applicationContext, id, action) else {
            GlucoseAlerts.withdraw(applicationContext, id)
            GlucoseAlerts.act(applicationContext, id, action) {}
        }
        finish()
    }

    /** Back in front: the screen stays only while the episode is still pending and the alerts are on. */
    private fun checkStillPending() {
        val id = episodeId ?: return
        val app = applicationContext
        worker.execute {
            val pending = try {
                HypoFullScreen.pending(GlucoseAlerts.service(app).read(), id)
            } catch (_: RuntimeException) {
                null
            }
            if (pending == false) runOnUiThread { finish() }
        }
    }

    companion object {
        const val EXTRA_EPISODE = "org.bolusai.next.extra.HYPO_ALERT_EPISODE"
        const val EXTRA_TITLE = "org.bolusai.next.extra.HYPO_ALERT_TITLE"
        const val EXTRA_TEXT = "org.bolusai.next.extra.HYPO_ALERT_TEXT"
        const val TAG_TITLE = "hypo_alert:title"
        const val TAG_TEXT = "hypo_alert:text"
        const val TAG_GLUCOSE = "hypo_alert:glucose"
        const val TAG_GLUCOSE_STATUS = "hypo_alert:glucose_status"
        const val TAG_GLUCOSE_MEASURED = "hypo_alert:glucose_measured"
        const val TAG_ACTION = "hypo_alert:"

        /** Half a period of the blink. A presentation constant, not a clinical parameter. */
        private const val BLINK_MS = 600L

        private val worker = Executors.newSingleThreadExecutor()

        @Volatile private var current: WeakReference<HypoAlertActivity>? = null

        /** Process-local test seam for the buttons; production goes the way of the notice's buttons. */
        @Volatile internal var actions: ((Context, String, AlertAction) -> Unit)? = null

        fun intent(context: Context, episodeId: String, title: String, text: String): Intent =
            Intent(context, HypoAlertActivity::class.java)
                .putExtra(EXTRA_EPISODE, episodeId).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_TEXT, text)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)

        fun pendingIntent(context: Context, episodeId: String, title: String, text: String): PendingIntent =
            PendingIntent.getActivity(context, episodeId.hashCode(), intent(context, episodeId, title, text),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        /** The notice of [episodeId] was withdrawn: its screen, if open, closes. */
        fun close(episodeId: String) {
            val activity = current?.get() ?: return
            activity.runOnUiThread { if (activity.episodeId == episodeId) activity.finish() }
        }

        /** Only the notices of [keep] remain: a screen of any other episode closes. */
        fun closeUnless(keep: Set<String>) {
            val activity = current?.get() ?: return
            activity.runOnUiThread { if (activity.episodeId !in keep) activity.finish() }
        }
    }
}
