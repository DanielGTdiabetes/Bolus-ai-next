package org.bolusai.next.suggestions

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.profile.AndroidOperationIds
import org.bolusai.next.profile.AndroidTimeZoneRules
import org.bolusai.next.profile.ProfileStorageGuard
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.IsfSuggestionText
import org.bolusai.profile.ClinicalProfiles
import org.bolusai.profile.OperationIds
import org.bolusai.profile.ProfileClock
import java.util.UUID

/**
 * What a button of the notice does (ADR 0073), Legacy's `autosens_confirm` and `autosens_cancel`: the same accept and
 * discard use cases as the cards of Ajustes → Análisis. Returns the text that replaces the notice. Pure: the receiver
 * passes the store and the settings.
 */
internal object IsfSuggestionNoticeActions {
    const val ACCEPT = "accept"
    const val DISCARD = "discard"

    fun handle(action: String, id: String, actions: IsfSuggestionActions, profiles: () -> Pair<ClinicalProfiles, OperationIds>): String? =
        when (action) {
            ACCEPT -> profiles().let { (useCases, operations) -> IsfSuggestionText.outcome(actions.accept(id, useCases, operations)) }
            DISCARD -> IsfSuggestionText.discarded(actions.discard(id))
            else -> null
        }
}

/**
 * The local notice of a suggestion (ADR 0073), in place of bolus_ai's Telegram message: «Aceptar (valor)» and
 * «Descartar» act through [IsfSuggestionReceiver]; tapping the body opens Ajustes → Análisis. Nothing leaves the phone.
 * Posted only for a suggestion created away from the screen (the Autosens advisor, ADR 0074); one created by
 * «Ejecutar análisis» is already on the screen.
 */
internal object IsfSuggestionNotices {
    const val CHANNEL = "isf-suggestions"
    const val ACTION_OPEN_ANALYSIS = "org.bolusai.next.action.OPEN_ISF_SUGGESTIONS"
    const val ACTION_BUTTON = "org.bolusai.next.action.ISF_SUGGESTION"
    const val EXTRA_ACTION = "org.bolusai.next.extra.ISF_SUGGESTION_ACTION"
    const val EXTRA_ID = "org.bolusai.next.extra.ISF_SUGGESTION_ID"
    private const val TAG_PREFIX = "isf-suggestion:"

    /** Distinct per suggestion and button: the data makes the intents unequal, so one never replaces another. */
    private fun button(context: Context, id: String, action: String): PendingIntent = PendingIntent.getBroadcast(context,
        "$action:$id".hashCode(), Intent(context, IsfSuggestionReceiver::class.java).setAction(ACTION_BUTTON)
            .setData(Uri.Builder().scheme("bolusai-isf-suggestion").opaquePart("$action:$id").build())
            .putExtra(EXTRA_ACTION, action).putExtra(EXTRA_ID, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun open(context: Context): PendingIntent = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_ANALYSIS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun manager(context: Context): NotificationManager? {
        if (IsfSuggestionGuard.active) return null
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return null
        manager.createNotificationChannel(NotificationChannel(CHANNEL, IsfSuggestionText.CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT).apply { description = IsfSuggestionText.CHANNEL_ABOUT })
        return manager
    }

    /** Shows [suggestion] with its two buttons; false when notices are off or during instrumentation. */
    fun notifySuggestion(context: Context, suggestion: IsfSuggestion): Boolean {
        if (suggestion.status != IsfSuggestionStatus.PENDING) return false
        val manager = manager(context) ?: return false
        val notice = IsfSuggestionText.notice(suggestion)
        manager.notify(TAG_PREFIX + suggestion.id, 0, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(notice.title)
            .setContentText(notice.body)
            .setStyle(Notification.BigTextStyle().bigText(notice.body))
            .setContentIntent(open(context))
            .addAction(Notification.Action.Builder(null, notice.accept, button(context, suggestion.id,
                IsfSuggestionNoticeActions.ACCEPT)).build())
            .addAction(Notification.Action.Builder(null, IsfSuggestionText.DISCARD, button(context, suggestion.id,
                IsfSuggestionNoticeActions.DISCARD)).build())
            .setAutoCancel(true)
            .build())
        return true
    }

    /** Replaces the notice of [id] with [text], without buttons; Legacy edits its message the same way. */
    fun settle(context: Context, id: String, text: String) {
        val manager = manager(context) ?: return
        manager.notify(TAG_PREFIX + id, 0, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(IsfSuggestionText.TITLE)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open(context))
            .setAutoCancel(true)
            .build())
    }

    /** Removes the notice of [id], for a suggestion decided on the screen. */
    fun cancel(context: Context, id: String) {
        if (IsfSuggestionGuard.active) return
        context.getSystemService(NotificationManager::class.java).cancel(TAG_PREFIX + id, 0)
    }

    /** The writer of a settings version saved from a notice, the same text the activity writes. */
    fun writer(context: Context): String {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val code = androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)
        return "android/${info.versionName ?: "unknown"}($code)".filter { it.code in 0x20..0x7e }.take(128)
    }
}

/** Receives only the buttons of Next's own suggestion notices: not exported and without an intent filter. */
class IsfSuggestionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (IsfSuggestionGuard.active || ProfileStorageGuard.active) return
        val action = intent.getStringExtra(IsfSuggestionNotices.EXTRA_ACTION) ?: return
        val id = intent.getStringExtra(IsfSuggestionNotices.EXTRA_ID) ?: return
        val text = try {
            SqliteIsfSuggestionStore(context).use { store ->
                val actions = IsfSuggestionActions(store, { UUID.randomUUID().toString() }, System::currentTimeMillis)
                var repository: SqliteClinicalProfileRepository? = null
                try {
                    IsfSuggestionNoticeActions.handle(action, id, actions) {
                        val opened = SqliteClinicalProfileRepository(context).also { repository = it }
                        ClinicalProfiles(opened, ProfileClock { System.currentTimeMillis() },
                            IsfSuggestionNotices.writer(context), AndroidTimeZoneRules) to AndroidOperationIds
                    }
                } finally {
                    repository?.close()
                }
            }
        } catch (_: RuntimeException) {
            IsfSuggestionText.unavailable(IsfSuggestionCodes.READ_FAILED)
        } ?: return
        IsfSuggestionNotices.settle(context, id, text)
    }
}
