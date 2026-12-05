package org.bolusai.next.mfp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.application.MfpDraftImport
import org.bolusai.next.application.MfpExitRead
import org.bolusai.next.ui.MfpExitText
import org.bolusai.next.ui.MfpLinkText

/**
 * ADR 0035: the notice that replaces the review message Legacy sends through Telegram. It is local: nothing leaves
 * the phone. Each meal has its own notice, replaced when the meal changes again; touching it opens the draft in
 * Comidas, where the user reviews it. A reading that failed or was incomplete says why and opens the link screen.
 *
 * Without the notification permission nothing is shown and nothing fails: the drafts are saved all the same and the
 * screen states that the notices are not allowed.
 */
internal class MfpReviewNotifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    val allowed: Boolean get() = manager.areNotificationsEnabled()

    /**
     * [coverage] is, per draft id, the «Ya cubiertos / nuevos» line of a meal already dosed in part (ADR 0064), written
     * beforehand: the notice itself reads no ledger.
     */
    fun show(outcome: MfpExitRead, coverage: Map<String, String> = emptyMap()) {
        if (!allowed) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, MfpExitText.CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = MfpExitText.CHANNEL_ABOUT })
        when (outcome) {
            MfpExitRead.DayUnknown -> problem(MfpExitText.NOT_READ_TITLE, MfpExitText.DAY_UNKNOWN)
            is MfpExitRead.NotRead -> problem(MfpExitText.NOT_READ_TITLE, MfpLinkText.failure(outcome.failure))
            is MfpExitRead.Read -> {
                outcome.saved.forEach { saved ->
                    val draft = MfpDraftImport.draftId(saved.meal)
                    val body = listOfNotNull(MfpExitText.mealBody(saved.meal), coverage[draft]).joinToString("\n")
                    post(TAG_MEAL, draft, MfpExitText.mealTitle(saved.meal, saved.kind), body,
                        Intent(context, MainActivity::class.java).setAction(ACTION_REVIEW).putExtra(EXTRA_DRAFT, draft))
                }
                val incomplete = MfpExitText.incomplete(outcome)
                // A reading that worked replaces the notice of one that did not.
                if (incomplete == null) manager.cancel(TAG_PROBLEM, 0)
                else problem(MfpExitText.INCOMPLETE_TITLE, incomplete)
            }
        }
    }

    private fun problem(title: String, text: String) =
        post(TAG_PROBLEM, "", title, text, Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_LINK))

    private fun post(tag: String, key: String, title: String, text: String, open: Intent) {
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // One pending intent per notice: the request code tells them apart, since extras alone do not.
        val tap = PendingIntent.getActivity(context, (tag + key).hashCode(), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(tag + key, 0, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build())
    }

    companion object {
        const val CHANNEL = "mfp-review"
        const val ACTION_REVIEW = "org.bolusai.next.action.REVIEW_MFP_DRAFT"
        const val ACTION_OPEN_LINK = "org.bolusai.next.action.OPEN_MFP_LINK"
        const val EXTRA_DRAFT = "org.bolusai.next.extra.MFP_DRAFT"
        private const val TAG_MEAL = "mfp-meal:"
        private const val TAG_PROBLEM = "mfp-problem"
    }
}
