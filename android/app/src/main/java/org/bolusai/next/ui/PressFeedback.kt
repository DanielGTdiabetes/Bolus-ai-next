package org.bolusai.next.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.core.view.doOnLayout
import org.bolusai.next.R

/**
 * What a touch on a button looks and feels like (ADR 0077). Next builds its screens again after almost every touch,
 * so the button under the finger is thrown away before its ripple is drawn: the touch looked ignored. Here every
 * touched button gives the tick of the phone and a short bump, and when the screen is built again the button with the
 * same tag shows the press that the old one could not. Presentation only: it never runs, delays or blocks an action,
 * and a click that does not come from a finger (accessibility, tests) is untouched.
 */
internal object PressFeedback {
    /** How long after a touch a rebuilt button still shows it, and how long it stays pressed. Presentation only. */
    const val REPLAY_WINDOW_MS = 400L
    const val HOLD_MS = 160L

    /** Opacity of the ripple over the button, of 255: enough to be seen on white and on the accent. */
    const val RIPPLE_ALPHA = 0x4D

    private var touchedTag: Any? = null
    private var touchedAtMs = 0L

    /** The tag of the last rebuilt button that showed a touch; read by the device test. */
    var replayedTag: Any? = null
        private set

    /** [rgb] with [alpha] of 255 as its opacity. */
    fun withAlpha(rgb: Int, alpha: Int): Int = (rgb and 0x00FFFFFF) or (alpha shl 24)

    /** Whether a button tagged [tag], built [elapsedMs] after a touch on [touched], shows that touch. */
    fun replays(tag: Any?, touched: Any?, elapsedMs: Long): Boolean =
        touched != null && tag == touched && elapsedMs in 0..REPLAY_WINDOW_MS

    /** The ripple of a button: the accent over a surface, the ink of the accent button over a filled one. */
    fun ripple(context: Context, filled: Boolean = false): ColorStateList = ColorStateList.valueOf(
        withAlpha(context.getColor(if (filled) R.color.on_accent else R.color.accent), RIPPLE_ALPHA))

    @SuppressLint("ClickableViewAccessibility") // It only watches: it returns false, so the click is the view's own.
    private val watch = View.OnTouchListener { view, event ->
        if (event.actionMasked == MotionEvent.ACTION_UP && event.x >= 0 && event.x <= view.width &&
            event.y >= 0 && event.y <= view.height) {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            touchedTag = view.tag
            touchedAtMs = SystemClock.uptimeMillis()
            bump(view)
        }
        false
    }

    /** Called after each repaint with the root of the screen: watches every button and replays the last touch. */
    fun install(root: View) {
        val touched = touchedTag
        val elapsed = SystemClock.uptimeMillis() - touchedAtMs
        touchedTag = null
        visit(root) { view ->
            view.setOnTouchListener(watch)
            if (replays(view.tag, touched, elapsed)) press(view)
        }
    }

    private fun visit(view: View, each: (View) -> Unit) {
        if (view.hasOnClickListeners() && view !is EditText) each(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index), each)
    }

    private fun press(view: View) {
        replayedTag = view.tag
        view.doOnLayout {
            it.drawableHotspotChanged(it.width / 2f, it.height / 2f)
            it.isPressed = true
            it.postDelayed({ it.isPressed = false }, HOLD_MS)
            bump(it)
        }
    }

    private fun bump(view: View) {
        view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(60).withEndAction {
            view.animate().scaleX(1f).scaleY(1f).setDuration(140)
        }
    }
}
