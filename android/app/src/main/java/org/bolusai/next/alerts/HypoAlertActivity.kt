package org.bolusai.next.alerts

import android.animation.ValueAnimator
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.bolusai.engine.alerts.AlertAction
import org.bolusai.next.R
import org.bolusai.next.rescue.RescueActivity
import org.bolusai.next.rescue.RescueText
import org.bolusai.next.ui.GlucoseAlertText
import org.bolusai.next.ui.TrendArrows
import org.bolusai.next.ui.UiText
import org.bolusai.next.widget.GlucoseWidget
import org.bolusai.next.widget.GlucoseWidgetBlock
import org.bolusai.next.widget.GlucoseWidgetView
import java.lang.ref.WeakReference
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
    private val endTrial = Runnable { if (isTrial) HypoTrial.cancel(applicationContext) }
    private var isTrial = false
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
        if (intent.action == HypoTrial.ACTION && !isTrial) return
        setIntent(intent)
        if (!take(intent)) return
        build(intent)
    }

    override fun onResume() {
        super.onResume()
        current = WeakReference(this)
        if (isTrial) return
        main.post(tick)
        checkStillPending()
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacks(endTrial)
        blink?.cancel()
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    private fun take(intent: Intent?): Boolean {
        main.removeCallbacks(endTrial)
        isTrial = intent?.action == HypoTrial.ACTION
        if (isTrial) {
            val left = (intent?.getLongExtra(HypoTrial.END, 0) ?: 0) - android.os.SystemClock.elapsedRealtime()
            if (left !in 1..HypoTrial.TIMEOUT) {
                finish()
                return false
            }
            main.postDelayed(endTrial, left)
            return true
        }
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

    private fun line(parent: LinearLayout, value: String, tag: String, size: Float, bold: Boolean = false,
                     alpha: Float = 1f, bottom: Int = 12) =
        TextView(this).apply {
            text = value
            this.tag = tag
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.on_hero))
            this.alpha = alpha
            if (bold) setTypeface(typeface, Typeface.BOLD)
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(bottom) })
        }

    /** A rounded surface of the screen: [fill] behind, an optional white [stroke]; ADR 0101, presentation only. */
    private fun surface(fill: Int, radius: Int, stroke: Boolean = false) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (stroke) setStroke(dp(2), getColor(R.color.on_hero))
    }

    private fun button(parent: LinearLayout, id: String, action: AlertAction, main: Boolean) =
        button(parent, GlucoseAlertText.action(action), "$TAG_ACTION${action.code}", main, wide = main) { press(id, action) }

    private fun button(parent: LinearLayout, label: String, tag: String, main: Boolean, wide: Boolean, run: () -> Unit) =
        Button(this).apply {
        text = label
        this.tag = tag
        isAllCaps = false
        textSize = if (main) 22f else 18f
        setTypeface(typeface, Typeface.BOLD)
        minHeight = dp(64)
        minimumHeight = dp(64)
        stateListAnimator = null
        setTextColor(getColor(if (main) R.color.hypo_alert_dark else R.color.on_hero))
        background = RippleDrawable(ColorStateList.valueOf(getColor(if (main) R.color.hypo_alert_bright else R.color.on_hero))
            .withAlpha(0x40), surface(if (main) getColor(R.color.on_hero) else Color.TRANSPARENT, 32, stroke = !main), null)
        setOnClickListener { run() }
        parent.addView(this, LinearLayout.LayoutParams(if (wide) -1 else 0, -2, if (wide) 0f else 1f))
    }

    /**
     * ADR 0101: the warning sign, the title, the glucose large on its own card with its age, the text, and the buttons at
     * the foot: «Entendido» the main one, the other two side by side. Texts, tags and actions are those of ADR 0098. ADR
     * 0113 adds «He tomado hidratos» between them, which opens its form and leaves the episode pending until it is saved.
     */
    private fun build(intent: Intent) {
        if (isTrial) {
            val panel = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(36), dp(24), dp(36))
            }
            line(panel, "SIMULACIÓN", TAG_TITLE, 32f, true)
            line(panel, HypoTrial.BODY, TAG_TEXT, 20f)
            panel.addView(Button(this).apply {
                text = GlucoseAlertText.action(AlertAction.ACKNOWLEDGE)
                isAllCaps = false
                textSize = 22f
                setOnClickListener { HypoTrial.cancel(applicationContext) }
            }, -1, -2)
            setContentView(panel)
            startBlinking(panel)
            return
        }
        val id = requireNotNull(episodeId)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(32), dp(24), dp(24))
        }
        val translucent = Color.argb(0x29, 255, 255, 255)
        column.addView(ImageView(this).apply {
            setImageDrawable(requireNotNull(getDrawable(R.drawable.ic_warning)).mutate().apply { setTint(getColor(R.color.on_hero)) })
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(18), dp(16), dp(18), dp(20))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(translucent) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(88), dp(88)).apply { bottomMargin = dp(20) })
        line(column, intent.getStringExtra(EXTRA_TITLE).orEmpty(), TAG_TITLE, 28f, bold = true, bottom = 20).apply {
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        val reading = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(18), dp(20), dp(8))
            background = surface(translucent, 28)
            column.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) })
        }
        glucoseValue = line(reading, "", TAG_GLUCOSE, 64f, bold = true, bottom = 4).apply {
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            visibility = View.GONE
        }
        glucoseStatus = line(reading, GlucoseAlertText.FULL_SCREEN_READING, TAG_GLUCOSE_STATUS, 17f, alpha = 0.92f)
        glucoseMeasured = line(reading, "", TAG_GLUCOSE_MEASURED, 15f, alpha = 0.85f).apply { visibility = View.GONE }
        line(column, intent.getStringExtra(EXTRA_TEXT).orEmpty(), TAG_TEXT, 18f, alpha = 0.95f)
        // The buttons stay at the foot of the screen; a long text scrolls instead of pushing them off.
        column.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(12) })
        button(column, id, AlertAction.ACKNOWLEDGE, main = true)
        button(column, RescueText.TITLE, TAG_RESCUE, main = false, wide = true) { openRescue(id) }.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(12)
        }
        val pair = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            column.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        AlertAction.entries.filter { it != AlertAction.ACKNOWLEDGE }.forEachIndexed { index, action ->
            button(pair, id, action, main = false).apply {
                if (index > 0) (layoutParams as LinearLayout.LayoutParams).marginStart = dp(12)
            }
        }
        val page = ScrollView(this).apply {
            isFillViewport = true
            // The red reaches behind the system bars; the content keeps clear of them.
            fitsSystemWindows = true
            addView(column, -1, -1)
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
            val view = GlucoseWidget.currentView(app, System.currentTimeMillis())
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

    /** ADR 0113: the form takes the notice away when it opens; this screen closes behind it. */
    private fun openRescue(id: String) {
        val open = rescue
        if (open != null) open(applicationContext, id) else startActivity(RescueActivity.intent(this, id))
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
            if (pending == false) runOnUiThread { if (episodeId == id) finish() }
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
        const val TAG_RESCUE = "hypo_alert:rescue"

        /** Half a period of the blink. A presentation constant, not a clinical parameter. */
        private const val BLINK_MS = 600L

        private val worker = Executors.newSingleThreadExecutor()

        @Volatile private var current: WeakReference<HypoAlertActivity>? = null

        /** Process-local test seam for the buttons; production goes the way of the notice's buttons. */
        @Volatile internal var actions: ((Context, String, AlertAction) -> Unit)? = null

        /** Process-local test seam for «He tomado hidratos»; production opens its form. */
        @Volatile internal var rescue: ((Context, String) -> Unit)? = null

        fun intent(context: Context, episodeId: String, title: String, text: String): Intent =
            Intent(context, HypoAlertActivity::class.java)
                .putExtra(EXTRA_EPISODE, episodeId).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_TEXT, text)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)

        fun pendingIntent(context: Context, episodeId: String, title: String, text: String): PendingIntent =
            PendingIntent.getActivity(context, episodeId.hashCode(), intent(context, episodeId, title, text),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        /** The notice of [episodeId] was withdrawn: its screen, if open, closes. */
        fun closeTrial() {
            val activity = current?.get() ?: return
            activity.runOnUiThread { if (activity.isTrial) activity.finish() }
        }

        fun close(episodeId: String) {
            val activity = current?.get() ?: return
            activity.runOnUiThread { if (activity.episodeId == episodeId) activity.finish() }
        }

        /** Only the notices of [keep] remain: a screen of any other episode closes. */
        fun closeUnless(keep: Set<String>) {
            val activity = current?.get() ?: return
            activity.runOnUiThread { if (!activity.isTrial && activity.episodeId !in keep) activity.finish() }
        }
    }
}
