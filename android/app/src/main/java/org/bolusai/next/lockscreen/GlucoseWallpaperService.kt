package org.bolusai.next.lockscreen

import android.animation.ValueAnimator
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.graphics.Canvas
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.view.Choreographer
import android.view.Display
import android.view.SurfaceHolder
import androidx.annotation.RequiresApi

/**
 * The glucose as the wallpaper of the lock screen (ADR 0132). Only a viewer: it draws what [LockScreenGlucose] reads.
 * It draws while the screen is on and it is visible; the new readings are played once, then it draws again only when
 * what it says changes. When it stops being seen it leaves the surface black, so that turning the screen on never shows
 * for an instant the number of hours ago. Put on the home screen alone it stays black.
 */
class GlucoseWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = GlucoseEngine()

    private inner class GlucoseEngine : Engine() {
        private val main = Handler(Looper.getMainLooper())
        private val painter = LockPainter(resources.displayMetrics.density)
        private val displays = getSystemService(DisplayManager::class.java)
        private var width = 0
        private var height = 0
        private var showing = false
        private var asked = 0
        private var frame: Choreographer.FrameCallback? = null
        private val again = Runnable { load() }
        private val changed: () -> Unit = { if (showing) load() }

        private val displayListener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) follow()
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            displays.registerDisplayListener(displayListener, main)
            LockScreenGlucose.follow(changed)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            this.width = width
            this.height = height
            draw { it.drawColor(Color.BLACK) }
            showing = false
            follow()
        }

        override fun onVisibilityChanged(visible: Boolean) = follow()

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            stop()
            showing = false
            width = 0
            super.onSurfaceDestroyed(holder)
        }

        override fun onDestroy() {
            stop()
            LockScreenGlucose.unfollow(changed)
            displays.unregisterDisplayListener(displayListener)
            super.onDestroy()
        }

        /** The dark screen can keep a wallpaper "visible": an animation played there would be one nobody sees. */
        private fun screenOn() = displays.getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_ON

        private fun homeOnly() = !isPreview && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            wallpaperFlags == WallpaperManager.FLAG_SYSTEM

        private fun follow() {
            val seen = isVisible && width > 0 && screenOn()
            if (seen == showing) return
            showing = seen
            if (seen) load() else {
                stop()
                draw { it.drawColor(Color.BLACK) }
            }
        }

        private fun stop() {
            asked++
            frame?.let { Choreographer.getInstance().removeFrameCallback(it) }
            frame = null
            main.removeCallbacks(again)
        }

        private fun load() {
            stop()
            if (homeOnly()) return
            val turn = asked
            val choice = StoredLockScreenChoice.read(this@GlucoseWallpaperService)
            LockScreenGlucose.load(this@GlucoseWallpaperService, choice.showInsulin) { view ->
                if (turn != asked || !showing) return@load
                val animation = if (!ValueAnimator.areAnimatorsEnabled()) null else
                    PushAnimation.of(view, if (isPreview) null else LockScreenGlucose.seenAtMs)
                if (animation == null) finish(view, choice) else play(view, choice, animation)
            }
        }

        private fun play(view: LockView, choice: LockScreenChoice, animation: PushAnimation) {
            val start = SystemClock.uptimeMillis()
            val insulinBefore = LockScreenGlucose.seenInsulin
            val step = object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    val elapsed = SystemClock.uptimeMillis() - start
                    if (elapsed >= PushAnimation.TOTAL_MS) {
                        frame = null
                        finish(view, choice)
                    } else {
                        draw { painter.draw(it, width, height, view, choice.hideNumber, animation, elapsed, insulinBefore) }
                        Choreographer.getInstance().postFrameCallback(this)
                    }
                }
            }
            frame = step
            Choreographer.getInstance().postFrameCallback(step)
        }

        private fun finish(view: LockView, choice: LockScreenChoice) {
            draw { painter.draw(it, width, height, view, choice.hideNumber) }
            if (!isPreview) {
                view.points.lastOrNull()?.let { LockScreenGlucose.seenAtMs = it.measuredAtEpochMs }
                LockScreenGlucose.seenInsulin = view.insulinUnits
            }
            main.postDelayed(again, view.nextChangeMs())
        }

        private fun draw(paint: (Canvas) -> Unit) {
            if (width == 0 || !surfaceHolder.surface.isValid) return
            try {
                val canvas = surfaceHolder.lockHardwareCanvas() ?: return
                try {
                    paint(canvas)
                } finally {
                    surfaceHolder.unlockCanvasAndPost(canvas)
                }
            } catch (_: IllegalStateException) {
                // The system took the surface away meanwhile: the next one is drawn from the start.
            }
        }

        /** Black, so the system keeps a light clock on it. */
        @RequiresApi(Build.VERSION_CODES.O_MR1)
        override fun onComputeColors(): WallpaperColors =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                WallpaperColors(Color.valueOf(Color.BLACK), null, null, WallpaperColors.HINT_SUPPORTS_DARK_THEME)
            else WallpaperColors(Color.valueOf(Color.BLACK), null, null)
    }
}
