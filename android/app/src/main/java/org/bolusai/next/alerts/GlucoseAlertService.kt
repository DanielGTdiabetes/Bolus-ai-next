package org.bolusai.next.alerts

import org.bolusai.engine.alerts.AlertAction
import org.bolusai.engine.alerts.AlertCycle
import org.bolusai.engine.alerts.AlertEpisode
import org.bolusai.engine.alerts.AlertInput
import org.bolusai.engine.alerts.AlertIob
import org.bolusai.engine.alerts.AlertKind
import org.bolusai.engine.alerts.AlertPreferences
import org.bolusai.engine.alerts.AlertStatus
import org.bolusai.engine.alerts.HypoRealert
import org.bolusai.engine.alerts.HypoRealertReason
import java.time.Instant
import java.time.ZoneId

/** Where the notices of the alerts go. Production shows them in Android; tests record them. */
internal interface AlertNotices {
    /** Shows [episode], with the active insulin of the evaluation that raised it when it was known. */
    fun show(episode: AlertEpisode, iob: AlertIob)

    /** ADR 0114: shows again an [episode] already answered, saying why ([reason]). */
    fun showAgain(episode: AlertEpisode, iob: AlertIob, reason: HypoRealertReason) = show(episode, iob)

    /** Removes every shown notice whose episode is not in [keep]. */
    fun keepOnly(keep: Set<String>)

    /** Removes the notice of [episodeId], if shown: a button pressed always takes its notice away (ADR 0091). */
    fun withdraw(episodeId: String)
}

/**
 * Use case of the alerts on the phone (ADR 0053), Legacy's `companion_check` and the three buttons of its message. It
 * reads the inputs outside the store, then evaluates and stores in one transaction with the single engine, and shows
 * at most one notice per evaluation. ADR 0114: an answered risk of hypoglycaemia may notify again ([HypoRealert]), a
 * step around the same evaluation. Nothing is sent anywhere, calculated for a dose or written to another store.
 */
internal class GlucoseAlertService(
    private val store: () -> GlucoseAlertStore,
    private val inputs: (Long) -> AlertInput,
    private val notices: AlertNotices,
    private val zone: () -> ZoneId,
    private val newId: () -> String,
) {
    /** Whether the user has turned the alerts on: the alarm is kept only then. Unknown is not on. */
    fun enabled(): Boolean = (store().use { it.read() } as? GlucoseAlertRead.Available)?.data?.preferences?.enabled == true

    /**
     * One evaluation at [nowEpochMs]. Without saved preferences nothing is evaluated: there is no default. Returns the
     * cycle, or null when nothing was evaluated or the store failed (then nothing is shown).
     */
    fun evaluate(nowEpochMs: Long): AlertCycle? {
        val input = inputs(nowEpochMs)
        require(input.nowEpochMs == nowEpochMs) { "glucose_alerts.input_instant_mismatch" }
        var cycle: AlertCycle? = null
        var again: HypoRealertReason? = null
        val read = store().use { s ->
            s.update { data ->
                val preferences = data.preferences ?: return@update null
                val result = HypoRealert.cycle(data.hypoFollowUp, data.episodes, preferences, input,
                    secondOfDay(nowEpochMs), newId)
                cycle = result.cycle
                again = result.reopened
                data.copy(episodes = result.cycle.episodes, hypoFollowUp = result.followUp)
            }
        }
        if (read !is GlucoseAlertRead.Available) return null
        val reason = again
        cycle?.notify?.let { if (reason == null) notices.show(it, input.iob) else notices.showAgain(it, input.iob, reason) }
        sync(read)
        return cycle
    }

    /**
     * The button of a notice or of Compañero. An episode that no longer exists or is not active changes nothing. ADR
     * 0091: the notice of the episode goes first, whatever the store answers, so a pressed button never leaves a notice
     * that looks untouched; a store that fails is returned as [GlucoseAlertRead.Failed] for the caller to log.
     */
    fun act(episodeId: String, action: AlertAction, nowEpochMs: Long): GlucoseAlertRead {
        notices.withdraw(episodeId)
        val read = store().use { s ->
            s.update { data ->
                if (data.episodes.none { it.id == episodeId }) null
                else HypoRealert.act(data.hypoFollowUp, data.episodes, episodeId, action, nowEpochMs)
                    .let { data.copy(episodes = it.episodes, hypoFollowUp = it.followUp) }
            }
        }
        sync(read)
        return read
    }

    /**
     * ADR 0113: a rescue was noted. The risk of hypoglycaemia still pending, if any, is answered as «Entendido»; one
     * already answered or postponed is left as it is. Returns the store as it was left.
     */
    fun rescued(nowEpochMs: Long): GlucoseAlertRead {
        val read = read()
        val pending = (read as? GlucoseAlertRead.Available)?.data?.episodes.orEmpty().filter {
            it.kind == AlertKind.HYPO_RISK && (it.status == AlertStatus.OPEN || it.status == AlertStatus.NOTIFIED)
        }
        return pending.fold(read) { _, episode -> act(episode.id, AlertAction.ACKNOWLEDGE, nowEpochMs) }
    }

    /** «Guardar» of the preferences. Turning them off resolves nothing here: the next evaluation does, as Legacy. */
    fun save(preferences: AlertPreferences): GlucoseAlertRead {
        val read = store().use { s -> s.update { data -> data.copy(preferences = preferences) } }
        sync(read)
        return read
    }

    fun read(): GlucoseAlertRead = store().use { it.read() }

    /** Only open and notified episodes keep a notice; the alerts turned off keep none. */
    private fun sync(read: GlucoseAlertRead) {
        val data = (read as? GlucoseAlertRead.Available)?.data ?: return
        notices.keepOnly(if (data.preferences?.enabled != true) emptySet() else data.episodes
            .filter { it.status == AlertStatus.OPEN || it.status == AlertStatus.NOTIFIED }.map { it.id }.toSet())
    }

    private fun secondOfDay(nowEpochMs: Long): Int =
        Instant.ofEpochMilli(nowEpochMs).atZone(zone()).toLocalTime().toSecondOfDay()
}
