package org.bolusai.next.alerts

import org.bolusai.engine.alerts.AlertAction
import org.bolusai.engine.alerts.AlertAgainReason
import org.bolusai.engine.alerts.AlertCycle
import org.bolusai.engine.alerts.AlertEpisode
import org.bolusai.engine.alerts.AlertEventCycle
import org.bolusai.engine.alerts.AlertEvents
import org.bolusai.engine.alerts.AlertInput
import org.bolusai.engine.alerts.AlertIob
import org.bolusai.engine.alerts.AlertKind
import org.bolusai.engine.alerts.AlertPreferences
import org.bolusai.engine.alerts.AlertStatus
import java.time.Instant
import java.time.ZoneId

/** Where the notices of the alerts go. Production shows them in Android; tests record them. */
internal interface AlertNotices {
    /** Shows [episode], with the active insulin of the evaluation that raised it when it was known. */
    fun show(episode: AlertEpisode, iob: AlertIob)

    /** Shows again an [episode] already answered, saying why ([reason]) (ADR 0114, 0122). */
    fun showAgain(episode: AlertEpisode, iob: AlertIob, reason: AlertAgainReason) = show(episode, iob)

    /** Shows [episode] without sound or vibration (ADR 0122). */
    fun showSilently(episode: AlertEpisode, iob: AlertIob)

    /** Removes every shown notice whose episode is not in [keep]. */
    fun keepOnly(keep: Set<String>)

    /** Removes the notice of [episodeId], if shown: a button pressed always takes its notice away (ADR 0091). */
    fun withdraw(episodeId: String)
}

/**
 * What the evaluations and the answers of the process share (ADR 0122). It is the lock that keeps an answer from landing
 * between the decision to sound and the notice, and the answers a failed store could not keep, applied with the next
 * change that is stored. Lost with the process: the notice then sounds again.
 */
internal class AlertTurn {
    class Unstored(val episodeId: String, val action: AlertAction, val atEpochMs: Long)

    /** Answers so far: an evaluation whose inputs were read before the last one reads them again. */
    @Volatile var answers: Int = 0
    var unstored: List<Unstored> = emptyList()
}

/**
 * Use case of the alerts on the phone (ADR 0053), Legacy's `companion_check` and the three buttons of its message. It
 * reads the inputs outside the store, then evaluates and stores in one transaction with the single engine, and shows
 * at most one notice with sound per evaluation. ADR 0122: what an answer silences is the whole event ([AlertEvents]), and
 * an answer and an evaluation never overlap ([AlertTurn]). Nothing is sent anywhere, calculated for a dose or written to another store.
 */
internal class GlucoseAlertService(
    private val store: () -> GlucoseAlertStore,
    private val inputs: (Long) -> AlertInput,
    private val notices: AlertNotices,
    private val zone: () -> ZoneId,
    private val turn: AlertTurn = AlertTurn(),
    private val newId: () -> String,
) {
    /** Whether the user has turned the alerts on: the alarm is kept only then. Unknown is not on. */
    fun enabled(): Boolean = (store().use { it.read() } as? GlucoseAlertRead.Available)?.data?.preferences?.enabled == true

    /**
     * One evaluation at [nowEpochMs]. Without saved preferences nothing is evaluated: there is no default. Returns the
     * cycle, or null when nothing was evaluated or the store failed (then nothing is shown).
     */
    fun evaluate(nowEpochMs: Long): AlertCycle? = evaluate { nowEpochMs }

    /** The same with the instant read when the evaluation starts, and again if a button was pressed meanwhile. */
    fun evaluate(clock: () -> Long): AlertCycle? {
        while (true) {
            val answers = turn.answers
            val now = clock()
            val input = inputs(now)
            require(input.nowEpochMs == now) { "glucose_alerts.input_instant_mismatch" }
            synchronized(turn) { if (turn.answers == answers) return commit(input) }
        }
    }

    private fun commit(input: AlertInput): AlertCycle? {
        var result: AlertEventCycle? = null
        val read = change { data ->
            val preferences = data.preferences ?: return@change null
            AlertEvents.cycle(data.events, data.episodes, preferences, input, secondOfDay(input.nowEpochMs), newId)
                .also { result = it }.let { data.copy(episodes = it.cycle.episodes, events = it.state) }
        }
        val done = result
        if (read !is GlucoseAlertRead.Available || done == null) {
            sync(read)
            return null
        }
        // Only what is still pending in the store is shown; a store that cannot say so does not hold a notice back.
        val current = if (done.cycle.notify == null && done.silent == null) read else read()
        val pending = (current as? GlucoseAlertRead.Available)?.let { pending(it.data) }
        done.silent?.takeIf { pending == null || it.id in pending }?.let { notices.showSilently(it, input.iob) }
        done.cycle.notify?.takeIf { pending == null || it.id in pending }?.let {
            val reason = done.again
            if (reason == null) notices.show(it, input.iob) else notices.showAgain(it, input.iob, reason)
        }
        sync(current)
        return done.cycle
    }

    /** One stored change, after the answers an earlier failure left waiting. */
    private fun change(change: (GlucoseAlertData) -> GlucoseAlertData?): GlucoseAlertRead {
        val waiting = turn.unstored
        val read = store().use { s ->
            s.update { stored ->
                val data = waiting.fold(stored) { data, it -> answered(data, it.episodeId, it.action, it.atEpochMs) }
                change(data) ?: data.takeIf { it != stored }
            }
        }
        if (read is GlucoseAlertRead.Available) turn.unstored = turn.unstored - waiting.toSet()
        return read
    }

    private fun answered(data: GlucoseAlertData, episodeId: String, action: AlertAction, atEpochMs: Long): GlucoseAlertData =
        if (data.episodes.none { it.id == episodeId }) data
        else AlertEvents.act(data.events, data.episodes, episodeId, action, atEpochMs)
            .let { data.copy(episodes = it.episodes, events = it.state) }

    /**
     * The button of a notice or of Compañero. An episode that no longer exists or is not active changes nothing. ADR
     * 0091: the notice of the episode goes first, whatever the store answers, so a pressed button never leaves a notice
     * that looks untouched; a store that fails is returned as [GlucoseAlertRead.Failed] for the caller to log, and the
     * answer waits for the next change that is stored (ADR 0122).
     */
    fun act(episodeId: String, action: AlertAction, nowEpochMs: Long): GlucoseAlertRead {
        notices.withdraw(episodeId)
        return synchronized(turn) {
            turn.answers++
            val read = change { data -> answered(data, episodeId, action, nowEpochMs).takeIf { it != data } }
            if (read is GlucoseAlertRead.Failed) turn.unstored += AlertTurn.Unstored(episodeId, action, nowEpochMs)
            sync(read)
            read
        }
    }

    /**
     * ADR 0113: a rescue was noted. The risk of hypoglycaemia still pending, if any, is answered as «Entendido»; one
     * already answered or postponed is left as it is. Returns the store as it was left.
     */
    fun rescued(nowEpochMs: Long): GlucoseAlertRead = synchronized(turn) {
        val read = read()
        val pending = (read as? GlucoseAlertRead.Available)?.data?.episodes.orEmpty().filter {
            it.kind == AlertKind.HYPO_RISK && (it.status == AlertStatus.OPEN || it.status == AlertStatus.NOTIFIED)
        }
        pending.fold(read) { _, episode -> act(episode.id, AlertAction.ACKNOWLEDGE, nowEpochMs) }
    }

    /** «Guardar» of the preferences. Turning them off resolves nothing here: the next evaluation does, as Legacy. */
    fun save(preferences: AlertPreferences): GlucoseAlertRead = synchronized(turn) {
        change { data -> data.copy(preferences = preferences) }.also(::sync)
    }

    fun read(): GlucoseAlertRead = store().use { it.read() }

    /** Only open and notified episodes keep a notice; the alerts turned off keep none. */
    private fun sync(read: GlucoseAlertRead) {
        val data = (read as? GlucoseAlertRead.Available)?.data ?: return
        notices.keepOnly(pending(data))
    }

    private fun pending(data: GlucoseAlertData): Set<String> = if (data.preferences?.enabled != true) emptySet() else
        data.episodes.filter { it.status == AlertStatus.OPEN || it.status == AlertStatus.NOTIFIED }.map { it.id }.toSet()

    private fun secondOfDay(nowEpochMs: Long): Int =
        Instant.ofEpochMilli(nowEpochMs).atZone(zone()).toLocalTime().toSecondOfDay()
}
