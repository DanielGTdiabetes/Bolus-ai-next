package org.bolusai.next.supplies

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.status.TechnicalLog
import org.bolusai.next.ui.SupplyText
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import org.bolusai.supplies.SupplyItem
import org.bolusai.supplies.SupplyLog
import org.bolusai.supplies.SupplyRead

/**
 * The local low-stock notice (ADR 0052), in place of bolus_ai's Telegram «Aviso de Suministros». It is shown when a
 * dose leaves fewer than the user's threshold, at most once per item and local day, as Legacy's daily check with its
 * ~21 h silence. It opens Suministros. Instrumentation never posts it.
 */
internal object SupplyNotifier {
    const val CHANNEL = "supplies-low"
    const val ACTION_OPEN_SUPPLIES = "org.bolusai.next.action.OPEN_SUPPLIES"

    /** Shows the notice of [item] if it is due on [day] and records it; nothing when notices are off. */
    fun notifyIfLow(context: Context, log: SupplyLog, item: SupplyItem, day: String) {
        if (SupplyStorageGuard.active) return
        val state = (log.read() as? SupplyRead.Available)?.state ?: return
        if (!state.noticeDue(item, day)) return
        val quantity = state.stock(item).quantity ?: return
        val manager = context.getSystemService(NotificationManager::class.java)
        // Not recorded when notices are off: Suministros still shows the low stock and a later dose may warn.
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, SupplyText.CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT).apply { description = SupplyText.CHANNEL_ABOUT })
        val open = Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_SUPPLIES)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val text = SupplyText.notice(item, quantity)
        manager.notify("supplies-${item.key}", 0, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(SupplyText.NOTICE_TITLE)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(PendingIntent.getActivity(context, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build())
        log.noticed(item, day, quantity)
        // ADR 0065: «Estado» shows when the notice was last shown; the code names the item, never its quantity.
        TechnicalLog.record(context, DiagnosticSources.SUPPLIES_NOTICE, DiagnosticOutcome.OK, "supplies_notice.notified.${item.key}")
    }
}
