package org.bolusai.next.lockscreen

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.edit

/** What the lock screen shows besides the line (ADR 0132). An absent value is the default: number yes, insulin no. */
internal data class LockScreenChoice(val hideNumber: Boolean = false, val showInsulin: Boolean = false)

/** Local preferences of the wallpaper: presentation only, private to this phone and part of the local copy. */
internal object StoredLockScreenChoice {
    const val FILE = "lock-screen"
    const val HIDE_NUMBER = "hide_number"
    const val SHOW_INSULIN = "show_insulin"

    fun read(context: Context): LockScreenChoice = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).run {
        LockScreenChoice(getBoolean(HIDE_NUMBER, false), getBoolean(SHOW_INSULIN, false))
    }

    /** Synchronous, so the screen painted next already says what was stored. */
    fun save(context: Context, choice: LockScreenChoice): Boolean {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit(commit = true) {
            putBoolean(HIDE_NUMBER, choice.hideNumber)
            putBoolean(SHOW_INSULIN, choice.showInsulin)
        }
        return read(context) == choice
    }
}

/** Where Android keeps the wallpaper. Next never sets it: it opens the chooser of the system and the user decides. */
internal object LockScreenWallpaper {
    private fun component(context: Context) = ComponentName(context, GlucoseWallpaperService::class.java)

    /** The system's own preview of this wallpaper, with its question of which screen to put it on. */
    fun chooser(context: Context): Intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
        .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component(context))

    /** Whether the lock screen shows it now. */
    fun isOn(context: Context): Boolean = try {
        val manager = WallpaperManager.getInstance(context)
        val shown = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) manager.wallpaperInfo
            // Without a wallpaper of its own the lock screen shows the one of the home screen.
            else if (manager.getWallpaperId(WallpaperManager.FLAG_LOCK) < 0) manager.getWallpaperInfo(WallpaperManager.FLAG_SYSTEM)
            else manager.getWallpaperInfo(WallpaperManager.FLAG_LOCK)
        shown?.component == component(context)
    } catch (_: RuntimeException) {
        false
    }
}
