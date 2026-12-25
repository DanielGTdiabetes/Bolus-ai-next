package org.bolusai.next.externalsync

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import org.bolusai.externalsync.DexcomContract
import org.bolusai.externalsync.DexcomNote

/** What one emission did. The broadcast has no answer: [Sent] means the system accepted it for the receiver. */
internal sealed interface DexcomEmission {
    data object Sent : DexcomEmission
    data object ReceiverUnavailable : DexcomEmission
    data class Failed(val cause: String) : DexcomEmission
}

/** Seam of the Dexcom notes: production uses [AndroidDexcomEventEmitter]; tests inject a recording one. */
internal interface DexcomEventEmitter {
    /** Whether the Dexcom app on this phone can take notes now. */
    fun available(): Boolean

    fun emit(note: DexcomNote): DexcomEmission
}

/**
 * The only code of the app that sends a broadcast to the Dexcom app (ADR 0092; `scripts/verify.ps1`). The intent is
 * explicit (package and receiver class of the note injector, the contract bolus_ai's companion used), so no other app
 * receives it; its extras are exactly the contract's: `insulinType` (String), `insulinUnits` (Double), `carbs` (Int),
 * `timestamp` (Long, epoch ms of the entry) and `glucose` (Int or Double only for the approved receiver version,
 * 1 to 400). It logs nothing.
 */
internal class AndroidDexcomEventEmitter(context: Context) : DexcomEventEmitter {
    private val app = context.applicationContext

    override fun available(): Boolean {
        if (ExternalSyncGuard.active) return false
        if (compatibleReceiverVersion() == null) return false
        return hasReceiver()
    }

    override fun emit(note: DexcomNote): DexcomEmission {
        if (ExternalSyncGuard.active) return DexcomEmission.Failed("instrumentation")
        if (!note.valid()) return DexcomEmission.Failed("invalid_note")
        val receiverVersion = compatibleReceiverVersion() ?: return DexcomEmission.ReceiverUnavailable
        if (!hasReceiver()) return DexcomEmission.ReceiverUnavailable
        return try {
            val intent = extras(note, receiverVersion) ?: return DexcomEmission.ReceiverUnavailable
            app.sendBroadcast(intent)
            DexcomEmission.Sent
        } catch (_: SecurityException) {
            DexcomEmission.Failed("permission")
        } catch (_: RuntimeException) {
            DexcomEmission.Failed("broadcast")
        }
    }

    private fun hasReceiver(): Boolean = try {
        app.packageManager.queryBroadcastReceivers(intent(DexcomContract.ACTION_INSULIN), PackageManager.MATCH_DEFAULT_ONLY)
            .isNotEmpty()
    } catch (_: RuntimeException) {
        false
    }

    /** The write contract is closed per tested Dexcom receiver release; an unknown release never receives a note. */
    private fun compatibleReceiverVersion(): Long? = try {
        val info = app.packageManager.getPackageInfo(DexcomContract.PACKAGE, 0)
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        versionCode.takeIf(DexcomExtras::supportsVersion)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    internal companion object {
        fun intent(action: String): Intent = Intent().setClassName(DexcomContract.PACKAGE, DexcomContract.RECEIVER).setAction(action)

        /** The intent of [note], with exactly the extras approved for [receiverVersion], each with its Java type. */
        fun extras(note: DexcomNote, receiverVersion: Long): Intent? {
            val values = DexcomExtras.of(note, receiverVersion) ?: return null
            return intent(note.action).apply {
                values.forEach { (name, value) ->
                    when (value) {
                        is String -> putExtra(name, value)
                        is Double -> putExtra(name, value)
                        is Int -> putExtra(name, value)
                        is Long -> putExtra(name, value)
                        else -> throw IllegalArgumentException("external_sync.dexcom.extra_type")
                    }
                }
            }
        }
    }
}

/**
 * The extras of a Dexcom note, in order. The receiver release selects the Java type of `glucose`; the supported set
 * is closed so a future Dexcom update cannot silently inherit a type that was only verified for another receiver.
 * Pure, so the JVM tests check names, types, limits and actions without sending a broadcast.
 */
internal object DexcomExtras {
    /** Receiver installed for the 2026-12-07 regression: `getIntExtra` drops a Double. */
    const val INT_GLUCOSE_VERSION = 4537L

    /** G7 2.16 / versionCode 17825: the tested receiver reads `glucose` with `getDoubleExtra`. */
    const val DOUBLE_GLUCOSE_VERSION = 17825L

    fun supportsVersion(receiverVersion: Long): Boolean = receiverVersion == INT_GLUCOSE_VERSION ||
        receiverVersion == DOUBLE_GLUCOSE_VERSION

    fun of(note: DexcomNote, receiverVersion: Long): List<Pair<String, Any>>? {
        if (!note.valid()) return null
        val glucose: Any = when (receiverVersion) {
            INT_GLUCOSE_VERSION -> note.glucoseMgDl
            DOUBLE_GLUCOSE_VERSION -> note.glucoseMgDl.toDouble()
            else -> return null
        }
        return listOfNotNull(
            note.insulinType?.let { DexcomContract.EXTRA_INSULIN_TYPE to it },
            note.insulinUnits?.let { DexcomContract.EXTRA_INSULIN_UNITS to it },
            note.carbs?.let { DexcomContract.EXTRA_CARBS to it },
            DexcomContract.EXTRA_TIMESTAMP to note.timestampEpochMs,
            DexcomContract.EXTRA_GLUCOSE to glucose,
        )
    }
}
