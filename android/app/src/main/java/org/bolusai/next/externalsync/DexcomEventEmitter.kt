package org.bolusai.next.externalsync

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
 * `timestamp` (Long, epoch ms of the entry) and `glucose` (Int, only 1 to 400). It logs nothing.
 */
internal class AndroidDexcomEventEmitter(context: Context) : DexcomEventEmitter {
    private val app = context.applicationContext

    override fun available(): Boolean {
        if (ExternalSyncGuard.active) return false
        return try {
            app.packageManager.queryBroadcastReceivers(intent(DexcomContract.ACTION_INSULIN), PackageManager.MATCH_DEFAULT_ONLY)
                .isNotEmpty()
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun emit(note: DexcomNote): DexcomEmission {
        if (ExternalSyncGuard.active) return DexcomEmission.Failed("instrumentation")
        if (!note.valid()) return DexcomEmission.Failed("invalid_note")
        if (!available()) return DexcomEmission.ReceiverUnavailable
        return try {
            app.sendBroadcast(extras(note))
            DexcomEmission.Sent
        } catch (_: SecurityException) {
            DexcomEmission.Failed("permission")
        } catch (_: RuntimeException) {
            DexcomEmission.Failed("broadcast")
        }
    }

    internal companion object {
        fun intent(action: String): Intent = Intent().setClassName(DexcomContract.PACKAGE, DexcomContract.RECEIVER).setAction(action)

        /** The intent of [note], with exactly the extras of [DexcomExtras], each with its Java type. */
        fun extras(note: DexcomNote): Intent = intent(note.action).apply {
            DexcomExtras.of(note).forEach { (name, value) ->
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

/**
 * The extras of a Dexcom note, in order, with the values whose boxed Java types the receiver reads: `insulinType`
 * (String), `insulinUnits` (Double), `carbs` (Int), `timestamp` (Long, epoch ms of the entry) and `glucose` (Int).
 * Pure, so the JVM tests check names and types without Android.
 *
 * `glucose` must be an Int: the receiver installed in the Dexcom app reads it with `getIntExtra` and loses a Double
 * (its double branch drops the value), so the note took the app's live reading or 0, shown as «BAJO» (ADR 0092,
 * enmienda 2026-12-07). bolus_ai's installed companion sends it as an Int.
 */
internal object DexcomExtras {
    fun of(note: DexcomNote): List<Pair<String, Any>> = listOfNotNull(
        note.insulinType?.let { DexcomContract.EXTRA_INSULIN_TYPE to it },
        note.insulinUnits?.let { DexcomContract.EXTRA_INSULIN_UNITS to it },
        note.carbs?.let { DexcomContract.EXTRA_CARBS to it },
        DexcomContract.EXTRA_TIMESTAMP to note.timestampEpochMs,
        DexcomContract.EXTRA_GLUCOSE to note.glucoseMgDl,
    )
}
