package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.ViewModel
import org.bolusai.engine.alerts.AlertAction
import org.bolusai.engine.alerts.AlertAgainReason
import org.bolusai.engine.alerts.AlertEpisode
import org.bolusai.engine.alerts.AlertEventRules
import org.bolusai.engine.alerts.AlertIob
import org.bolusai.engine.alerts.AlertKind
import org.bolusai.engine.alerts.AlertMode
import org.bolusai.engine.alerts.AlertPreferences
import org.bolusai.engine.alerts.AlertRoute
import org.bolusai.engine.alerts.AlertSeverity
import org.bolusai.engine.alerts.AlertStatus
import org.bolusai.engine.alerts.AlertVariant
import org.bolusai.engine.alerts.CandidateGlucoseAlerts
import org.bolusai.next.R
import org.bolusai.next.alerts.GlucoseAlertData
import org.bolusai.next.alerts.GlucoseAlertRead
import org.bolusai.next.alerts.GlucoseAlertService
import org.bolusai.next.alerts.FullScreenAlertSwitch
import org.bolusai.next.alerts.HypoFullScreen
import org.bolusai.next.navigation.Destination
import org.bolusai.next.rescue.RescueText
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/**
 * Words of the alerts (ADR 0053). Titles, texts and buttons are bolus_ai's (`companion_service.py`, `proactive.py`
 * at the pinned SHA); the texts of the two variants Legacy does not have are Next's and give no advice.
 */
internal object GlucoseAlertText {
    const val CHANNEL_NAME = "Avisos de glucosa"
    const val CHANNEL_ABOUT = "Avisos de bajadas, subidas y lecturas retrasadas de Dexcom"
    const val TITLE = "Avisos de glucosa"
    const val NOT_CONFIGURED = "Sin configurar: elige cómo quieres los avisos en Ajustes → Avisos."
    const val OPEN_SETTINGS = "Ajustes de avisos"
    const val OPEN_SUPPLIES = "Abrir Suministros"
    const val OFF = "Desactivados"
    const val NONE_ACTIVE = "Sin avisos activos"
    const val NOTICES_BLOCKED = "Android tiene bloqueadas las notificaciones de Next: los avisos solo se ven aquí."
    const val ALLOW_NOTICES = "Permitir notificaciones"
    const val FORM_TITLE = "Ajustes de avisos"
    const val ENABLED = "Avisos"
    const val ON = "Activados"
    const val MODE = "Qué avisos suenan"
    const val QUIET_START = "Descanso desde (hh:mm)"
    const val QUIET_END = "Descanso hasta (hh:mm)"
    const val REPEAT_CRITICAL = "Repetir urgentes cada (min)"
    const val REPEAT_HIGH = "Repetir importantes cada (min)"
    const val SAVE = "Guardar"
    const val SAVED = "Ajustes guardados."
    // ADR 0098: the full-screen notice of the risk of hypoglycaemia.
    const val FULL_SCREEN = "Aviso a pantalla completa"
    const val FULL_SCREEN_HELP = "Solo para riesgo de hipoglucemia con avisos activos. Android decide si abre " +
        "la pantalla roja sobre el bloqueo. Este aviso tiene su propio sonido y vibración en Android."
    const val FULL_SCREEN_DENIED = "Android no deja a Next abrir la pantalla completa: el aviso sale solo como " +
        "notificación."
    const val FULL_SCREEN_ALLOW = "Permitir la pantalla completa"
    const val FULL_SCREEN_DND = "Con No molestar o el modo descanso, Android puede no enseñar la pantalla completa: " +
        "este aviso no tiene permiso para saltárselo."
    const val FULL_SCREEN_DND_OPEN = "Sonido y vibración · hipoglucemia"
    fun channelState(importance: Int, sound: Boolean, vibration: Boolean, bypass: Boolean): String {
        if (importance == android.app.NotificationManager.IMPORTANCE_NONE) return "Canal bloqueado en Android"
        val level = when {
            importance >= android.app.NotificationManager.IMPORTANCE_HIGH -> "Alta"
            importance == android.app.NotificationManager.IMPORTANCE_DEFAULT -> "Normal"
            else -> "Baja o desconocida"
        }
        val tone = when {
            importance < android.app.NotificationManager.IMPORTANCE_DEFAULT -> "prioridad insuficiente para sonar"
            sound -> "tono configurado"
            else -> "sin tono"
        }
        return "Importancia $level · $tone · vibración ${if (vibration) "activada" else "desactivada"}" +
            " · ${if (bypass) "puede saltarse" else "respeta"} No molestar"
    }
    const val FULL_SCREEN_CHANNEL_NAME = "Riesgo de hipoglucemia a pantalla completa"
    const val FULL_SCREEN_CHANNEL_ABOUT = "Aviso de riesgo de hipoglucemia con la pantalla completa, con vibración y " +
        "sin sonido"
    const val FULL_SCREEN_READING = "Leyendo la última glucosa…"
    const val LOCAL = "Durante el descanso solo suenan los urgentes. Se evalúa en este móvil con cada lectura de " +
        "Dexcom: no se envía nada a ningún servicio."

    fun mode(mode: AlertMode): String = when (mode) {
        AlertMode.QUIET -> "Solo urgentes"
        AlertMode.BALANCED -> "Equilibrado"
        AlertMode.ACTIVE -> "Muy pendiente"
    }

    fun action(action: AlertAction): String = when (action) {
        AlertAction.ACKNOWLEDGE -> "✅ Entendido"
        AlertAction.SNOOZE -> "🔕 30 min"
        AlertAction.DISMISS -> "Descartar"
    }

    /**
     * ADR 0113: the buttons of a notice. Android shows three at most, so a [rescue] (a risk of hypoglycaemia, which also
     * offers «He tomado hidratos») leaves «Descartar» to the full screen and Compañero.
     */
    fun noticeActions(rescue: Boolean): List<AlertAction> =
        if (rescue) listOf(AlertAction.ACKNOWLEDGE, AlertAction.SNOOZE) else AlertAction.entries

    /** ADR 0114 and 0122: why an answered risk of hypoglycaemia notifies again; it goes before the text of the notice. */
    fun again(reason: AlertAgainReason): String = when (reason) {
        AlertAgainReason.BELOW_LEVEL_2 -> "La glucosa está por debajo de ${AlertEventRules.LEVEL_2_BELOW_MGDL} mg/dL."
        AlertAgainReason.STILL_LOW -> "Han pasado ${AlertEventRules.RECHECK_MINUTES} minutos y la glucosa sigue por " +
            "debajo de ${AlertEventRules.STILL_LOW_BELOW_MGDL} mg/dL, sin subir."
        AlertAgainReason.FELL_AGAIN -> "Habías remontado y la glucosa vuelve a estar por debajo de " +
            "${AlertEventRules.STILL_LOW_BELOW_MGDL} mg/dL."
    }

    /**
     * ADR 0091: the buttons an episode still offers, so a pressed one visibly answers. Acknowledged («entendido») the
     * episode is being watched and offers none; postponed it no longer offers «30 min» again. Only what is shown
     * changes: every action still goes through the same engine rule.
     */
    fun actions(status: AlertStatus): List<AlertAction> = when (status) {
        AlertStatus.OPEN, AlertStatus.NOTIFIED -> AlertAction.entries
        AlertStatus.SNOOZED -> listOf(AlertAction.ACKNOWLEDGE, AlertAction.DISMISS)
        AlertStatus.MONITORING, AlertStatus.DISMISSED, AlertStatus.RESOLVED, AlertStatus.EXPIRED -> emptyList()
    }

    fun icon(severity: AlertSeverity): String = when (severity) {
        AlertSeverity.CRITICAL -> "🚨"
        AlertSeverity.HIGH -> "⚠️"
        AlertSeverity.MEDIUM -> "📌"
        AlertSeverity.INFO -> "ℹ️"
    }

    fun title(variant: AlertVariant): String = when (variant) {
        AlertVariant.HYPO_RISK -> "Riesgo de hipoglucemia"
        AlertVariant.HYPO_RISK_EXERCISE -> "Riesgo de hipoglucemia con ejercicio"
        AlertVariant.HYPO_RECOVERY -> "Recuperación de la hipoglucemia"
        AlertVariant.HIGH_WAIT_ACTIVE_INSULIN, AlertVariant.HIGH_REVIEW_POSSIBLE,
        AlertVariant.HIGH_ACTIVE_INSULIN_UNKNOWN -> "Glucosa alta mantenida"
        AlertVariant.RAPID_RISE -> "Subida rápida"
        AlertVariant.RAPID_DROP -> "Bajada rápida"
        AlertVariant.POSTMEAL_HIGH -> "Revisión después de comer"
        AlertVariant.STALE_READING -> "Lectura de glucosa retrasada"
        AlertVariant.SOURCE_UNAVAILABLE -> "Lecturas de Dexcom no disponibles"
    }

    fun noticeTitle(episode: AlertEpisode) = "${icon(episode.severity)} ${title(episode.variant)}"

    /**
     * The text of the episode. [iob] is the active insulin of the evaluation that raised it: Legacy writes its value
     * in the text of a sustained high; where it is not at hand (the list of Compañero) the sentence names no number.
     */
    fun message(episode: AlertEpisode, iob: AlertIob?): String = when (episode.variant) {
        AlertVariant.HYPO_RISK -> "Comprueba la lectura y sigue tu pauta de rescate con hidratos de acción rápida. " +
            "Te pediré revisar de nuevo la recuperación."
        AlertVariant.HYPO_RISK_EXERCISE -> "Aviso adelantado con ejercicio, con límite de ${episode.detail} mg/dL. " +
            "Comprueba la lectura y la tendencia, y sigue tu pauta para el ejercicio."
        AlertVariant.HYPO_RECOVERY -> "La glucosa ha remontado. Comprueba de nuevo en unos 15 minutos para confirmar " +
            "que la recuperación se mantiene y evitar sobretratar."
        AlertVariant.HIGH_WAIT_ACTIVE_INSULIN -> {
            // Python's `f"{iob_u:.1f}"`: the exact binary value rounded half to even, written with the Spanish comma.
            val units = (iob as? AlertIob.Known)?.let {
                java.math.BigDecimal(it.units).setScale(1, java.math.RoundingMode.HALF_EVEN).toPlainString().replace('.', ',')
            }
            (if (units != null) "Llevas varias lecturas altas y aún quedan aproximadamente $units U activas. "
            else "Llevas varias lecturas altas y aún queda insulina activa. ") +
                "No añadas ahora otra dosis de corrección: abre la tendencia y espera a comprobar el efecto para " +
                "evitar solapamientos."
        }
        AlertVariant.HIGH_REVIEW_POSSIBLE -> "La glucosa sigue alta y hay poca insulina activa. Revisa primero la " +
            "tendencia, los hidratos pendientes y otras causas posibles; si quieres, valora una corrección en la " +
            "calculadora, que aplicará tus parámetros e IOB."
        AlertVariant.HIGH_ACTIVE_INSULIN_UNKNOWN -> "Llevas varias lecturas altas y no se puede saber la insulina " +
            "activa${(iob as? AlertIob.Unknown)?.let { " (${it.cause})" }.orEmpty()}: abre la tendencia antes de " +
            "decidir nada."
        AlertVariant.RAPID_RISE -> "La curva está subiendo. Revisa comida, estrés y la insulina activa; no propongo " +
            "una dosis automática."
        AlertVariant.RAPID_DROP -> "La glucosa desciende con rapidez. Comprueba de nuevo pronto y actúa según tu pauta " +
            "si aparecen síntomas o entras en bajo."
        AlertVariant.POSTMEAL_HIGH -> "La subida continúa tras la comida. Revisa absorción, cantidad estimada e " +
            "insulina activa antes de decidir cualquier corrección."
        AlertVariant.STALE_READING -> "La última lectura tiene ${episode.detail} minutos; no sacaré conclusiones ni " +
            "sugeriré correcciones."
        AlertVariant.SOURCE_UNAVAILABLE -> "No se pueden leer las lecturas de Dexcom (${episode.detail}); no sacaré " +
            "conclusiones ni sugeriré correcciones."
    }

    /** Legacy's `action_label` and where it leads. */
    fun route(episode: AlertEpisode): Pair<String, Destination> = when (episode.route) {
        // ADR 0080: the trend, «Glucosa futura» and what is left to act are on Inicio.
        AlertRoute.FORECAST -> (if (episode.variant == AlertVariant.HIGH_WAIT_ACTIVE_INSULIN) "Ver tendencia" else "Revisar") to
            Destination.HOME
        AlertRoute.BOLUS -> "Valorar corrección" to Destination.BOLUS
        AlertRoute.DIAGNOSTICS -> "Revisar" to Destination.DIAGNOSTICS
    }

    fun status(status: AlertStatus): String = when (status) {
        AlertStatus.OPEN -> "pendiente"
        AlertStatus.NOTIFIED -> "avisado"
        AlertStatus.SNOOZED -> "pospuesto"
        AlertStatus.MONITORING -> "entendido"
        AlertStatus.DISMISSED -> "descartado"
        AlertStatus.RESOLVED -> "resuelto"
        AlertStatus.EXPIRED -> "caducado"
    }

    fun unavailable(code: String) = "Avisos no disponibles ($code)"

    fun rejected(code: String): String = when (code) {
        GlucoseAlertEditing.ENABLED_MISSING -> "Elige si quieres los avisos activados"
        GlucoseAlertEditing.MODE_MISSING -> "Elige qué avisos suenan"
        GlucoseAlertEditing.QUIET_INVALID -> "Escribe las horas del descanso como hh:mm"
        GlucoseAlertEditing.QUIET_EQUAL -> "El descanso debe empezar y acabar a horas distintas"
        GlucoseAlertEditing.REPEAT_INVALID -> "Escribe cada cuántos minutos repetir, un número entero mayor que cero"
        GlucoseAlertEditing.FULL_SCREEN_NOT_SAVED -> "Los avisos se han guardado, pero no el aviso a pantalla completa"
        GlucoseAlertEditing.EXERCISE_NOT_SAVED -> "Los avisos se han guardado, pero no el aviso con ejercicio"
        else -> "No se ha guardado"
    } + " ($code)."

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    fun since(episode: AlertEpisode, zone: ZoneId): String =
        "Desde ${CLOCK.format(Instant.ofEpochMilli(episode.openedAtEpochMs).atZone(zone))} · ${status(episode.status)}" +
            (episode.snoozedUntilEpochMs?.let { " hasta ${CLOCK.format(Instant.ofEpochMilli(it).atZone(zone))}" } ?: "")
}

/** The form of the preferences, as typed. Nothing is chosen for the user: an unsaved form starts blank. */
internal data class GlucoseAlertForm(
    val enabled: Boolean? = null,
    val mode: AlertMode? = null,
    val quietStart: String = "",
    val quietEnd: String = "",
    val repeatCritical: String = "",
    val repeatHigh: String = "",
    /** ADR 0098: born off; shown as stored on this phone, off when nothing is stored. */
    val fullScreen: Boolean = false,
    val insistent: Boolean = false,
    /** ADR 0115: born off; shown as stored on this phone. */
    val exerciseLow: Boolean = false,
)

internal sealed interface GlucoseAlertChange {
    data class Invalid(val code: String) : GlucoseAlertChange
    data class Valid(val preferences: AlertPreferences) : GlucoseAlertChange
}

/** Pure rules of the form (ADR 0053): every field is required and nothing is filled in. */
internal object GlucoseAlertEditing {
    const val ENABLED_MISSING = "glucose_alerts.form.enabled_missing"
    const val MODE_MISSING = "glucose_alerts.form.mode_missing"
    const val QUIET_INVALID = "glucose_alerts.form.quiet_hours_invalid"
    const val QUIET_EQUAL = "glucose_alerts.form.quiet_hours_equal"
    const val REPEAT_INVALID = "glucose_alerts.form.repeat_invalid"
    const val FULL_SCREEN_NOT_SAVED = "glucose_alerts.form.full_screen_not_saved"
    const val EXERCISE_NOT_SAVED = "glucose_alerts.form.exercise_not_saved"

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT)

    private fun clock(minute: Int) = CLOCK.format(LocalTime.of(minute / 60, minute % 60))

    fun of(preferences: AlertPreferences?, fullScreen: Boolean = false): GlucoseAlertForm =
        if (preferences == null) GlucoseAlertForm(fullScreen = fullScreen) else
        GlucoseAlertForm(preferences.enabled, preferences.mode, clock(preferences.quietStartMinute),
            clock(preferences.quietEndMinute), preferences.repeatCriticalMinutes.toString(),
            preferences.repeatHighMinutes.toString(), fullScreen)

    private fun minuteOfDay(text: String): Int? = try {
        LocalTime.parse(text.trim(), CLOCK).let { it.hour * 60 + it.minute }
    } catch (_: java.time.format.DateTimeParseException) {
        null
    }

    private fun minutes(text: String): Int? = text.trim().takeIf { it.matches(Regex("[0-9]{1,5}")) }?.toInt()?.takeIf { it > 0 }

    fun read(form: GlucoseAlertForm): GlucoseAlertChange {
        val enabled = form.enabled ?: return GlucoseAlertChange.Invalid(ENABLED_MISSING)
        val mode = form.mode ?: return GlucoseAlertChange.Invalid(MODE_MISSING)
        val start = minuteOfDay(form.quietStart) ?: return GlucoseAlertChange.Invalid(QUIET_INVALID)
        val end = minuteOfDay(form.quietEnd) ?: return GlucoseAlertChange.Invalid(QUIET_INVALID)
        if (start == end) return GlucoseAlertChange.Invalid(QUIET_EQUAL)
        val critical = minutes(form.repeatCritical) ?: return GlucoseAlertChange.Invalid(REPEAT_INVALID)
        val high = minutes(form.repeatHigh) ?: return GlucoseAlertChange.Invalid(REPEAT_INVALID)
        return GlucoseAlertChange.Valid(AlertPreferences(enabled, mode, start, end, critical, high))
    }
}

/** What Compañero keeps while the activity lives: the last read, the form and the last message. */
internal class GlucoseAlertModel(
    val service: GlucoseAlertService,
    /** ADR 0098: the switch «Aviso a pantalla completa» of this phone. */
    val fullScreen: FullScreenAlertSwitch,
    /** ADR 0115: the switch «Avisar antes de una baja con ejercicio». */
    val exerciseLow: org.bolusai.next.exercise.ExerciseLowAlertSwitch,
) : ViewModel() {
    var read: GlucoseAlertRead? = null
        private set
    var form: GlucoseAlertForm? = null
    var rejection: String? = null
    var saved = false

    fun load() {
        read = service.read()
        if (form == null) form = GlucoseAlertEditing.of((read as? GlucoseAlertRead.Available)?.data?.preferences,
            fullScreen.enabled).copy(insistent = fullScreen.insistent, exerciseLow = exerciseLow.enabled)
    }

    fun applied(read: GlucoseAlertRead) {
        this.read = read
    }

    /** Leaving the screen forgets the typed form; opening it again shows what is stored. */
    fun reset() {
        form = null
        rejection = null
        saved = false
        read = null
    }
}

/**
 * Views of the alerts (ADR 0053). Owner decision 2026-12-05: Compañero shows [render], their state and the active
 * episodes with the three buttons of the notice; Ajustes → Avisos shows [renderForm], the preferences with one
 * «Guardar». The activity stores and repaints.
 */
internal class GlucoseAlertScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: GlucoseAlertModel,
    private val nowEpochMs: Long,
    private val zone: ZoneId,
    private val noticesAllowed: Boolean,
    private val allowNotices: () -> Unit,
    private val act: (AlertEpisode, AlertAction) -> Unit,
    private val open: (Destination) -> Unit,
    /** Opens Ajustes → Avisos; offered in Compañero only while the alerts are not configured or are off. */
    private val openSettings: () -> Unit,
    private val save: () -> Unit,
    /** Repaints after a choice; typing only updates the model so a field keeps its focus. */
    private val refresh: () -> Unit,
    /** ADR 0098: what the system allows the full-screen notice; read only while the form shows it chosen. */
    private val fullScreenAccess: () -> HypoFullScreen.Access = { HypoFullScreen.Access(true, true) },
    /** Opens the system page of the full-screen permission (Android 14 and later). */
    private val allowFullScreen: () -> Unit = {},
    /** Opens the system settings of the channel of the full-screen notice. */
    private val openFullScreenChannel: () -> Unit = {},
    private val openGeneralChannel: () -> Unit = {},
    /** ADR 0113: opens «He tomado hidratos» for an episode of risk of hypoglycaemia; null offers no button. */
    private val rescue: ((AlertEpisode) -> Unit)? = null,
    /** ADR 0126, owner decision 2026-12-25: the low supplies as Suministros says them, item and text; empty shows none. */
    private val lowSupplies: List<Pair<String, String>> = emptyList(),
    /** The recent readings, drawn small in the most recent notice of glucose; null draws none. */
    private val curve: GlucoseChartPlot? = null,
    /** The latest glucose in words for the empty state; null when there is none. */
    private val latest: String? = null,
) {
    private val pieces = Pieces(context)
    private val kit = FormKit(context)

    private fun label(text: String, tag: String, parent: LinearLayout, size: Float = 15f, bold: Boolean = false,
                      ink: Int = R.color.primary_text) = TextView(context).apply {
        this.text = text
        this.tag = tag
        textSize = size
        setTextColor(context.getColor(ink))
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setTextIsSelectable(true)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = kit.dp(6) }
        parent.addView(this)
    }

    fun render() {
        when (val read = model.read) {
            is GlucoseAlertRead.Available -> state(read.data)
            else -> label(GlucoseAlertText.unavailable((read as? GlucoseAlertRead.Failed)?.code ?: "glucose_alerts.read_pending"),
                "alerts:state:line", kit.card(content, GlucoseAlertText.TITLE, "alerts:state"), ink = R.color.error_text)
        }
        if (!suppliesShown) supplies()
    }

    /** ADR 0126: few needles or sensors, with the way to Suministros; it goes away when the count does. */
    private var suppliesShown = false
    private fun supplies() = lowSupplies.forEach { (key, line) ->
        val item = kit.card(content, null, "alerts:supply:$key")
        pieces.row(item, R.drawable.ic_box, DuoTone.BLUE, SupplyText.NOTICE_TITLE, null)
        label(line, "alerts:supply:$key:message", item)
        kit.views.secondary(item, GlucoseAlertText.OPEN_SUPPLIES, "alerts:supply:$key:open", true) { open(Destination.SUPPLIES) }
    }

    fun renderForm() {
        if (model.read is GlucoseAlertRead.Failed || model.read == null) {
            val code = (model.read as? GlucoseAlertRead.Failed)?.code ?: "glucose_alerts.read_pending"
            label(GlucoseAlertText.unavailable(code), "alerts:state:line", kit.card(content, GlucoseAlertText.TITLE, "alerts:state"),
                ink = R.color.error_text)
        }
        form()
    }

    private fun state(data: GlucoseAlertData) {
        val preferences = data.preferences
        if (preferences?.enabled != true) {
            val box = kit.card(content, GlucoseAlertText.TITLE, "alerts:state")
            label(if (preferences == null) GlucoseAlertText.NOT_CONFIGURED else GlucoseAlertText.OFF, "alerts:state:line", box)
            kit.views.secondary(box, GlucoseAlertText.OPEN_SETTINGS, "alerts:open_settings", true, openSettings)
            return
        }
        if (!noticesAllowed) {
            val box = pieces.tinted(content, R.color.non_authoritative_background, R.color.notice_border)
            label(GlucoseAlertText.NOTICES_BLOCKED, "alerts:notices_blocked", box, ink = R.color.error_text)
            kit.views.secondary(box, GlucoseAlertText.ALLOW_NOTICES, "alerts:allow_notices", true, allowNotices)
        }
        val active = CandidateGlucoseAlerts.active(data.episodes, nowEpochMs)
        if (active.isEmpty() && lowSupplies.isEmpty()) nothing()
        else if (active.isEmpty()) label(GlucoseAlertText.NONE_ACTIVE, "alerts:none", content, ink = R.color.secondary_text)
        active.forEachIndexed { index, episode -> episode(episode, index == 0) }
        supplies()
        suppliesShown = true
        val foot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "alerts:state"
            content.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        label("${GlucoseAlertText.ON} · ${GlucoseAlertText.mode(preferences.mode)}", "alerts:state:line", foot, 13f,
            ink = R.color.secondary_text).gravity = android.view.Gravity.CENTER
        kit.views.inline(foot, GlucoseAlertText.OPEN_SETTINGS, "alerts:open_settings", true, openSettings)
            .layoutParams = LinearLayout.LayoutParams(-2, -2).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL }
    }

    /** No notice at all: a shield, the words and the latest glucose with its age. */
    private fun nothing() {
        content.addView(DuoIcon.tile(context, R.drawable.ic_shield, DuoTone.GREEN, 132),
            LinearLayout.LayoutParams(kit.dp(132), kit.dp(132)).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                topMargin = kit.dp(48)
                bottomMargin = kit.dp(20)
            })
        label(GlucoseAlertText.NONE_ACTIVE, "alerts:none", content, 22f, bold = true).gravity = android.view.Gravity.CENTER
        latest?.let { label(it, "alerts:latest", content, ink = R.color.secondary_text).gravity = android.view.Gravity.CENTER }
    }

    private fun episode(episode: AlertEpisode, first: Boolean) {
        val urgent = episode.severity == AlertSeverity.CRITICAL || episode.severity == AlertSeverity.HIGH
        val tag = "alerts:episode:${episode.id}"
        val item = if (urgent) pieces.tinted(content, R.color.danger_surface, R.color.danger_border, tag)
            else kit.card(content, null, tag)
        val (icon, tone) = when (episode.kind) {
            AlertKind.HYPO_RISK, AlertKind.RAPID_DROP -> R.drawable.ic_meal to DuoTone.RED
            AlertKind.SUSTAINED_HIGH -> R.drawable.ic_thermo to DuoTone.RED
            AlertKind.HYPO_RECOVERY -> R.drawable.ic_pulse to DuoTone.TEAL
            AlertKind.RAPID_RISE, AlertKind.POSTMEAL_HIGH -> R.drawable.ic_pulse to DuoTone.AMBER
            AlertKind.DATA_QUALITY -> R.drawable.ic_clock to DuoTone.AMBER
        }
        pieces.row(item, icon, tone, GlucoseAlertText.title(episode.variant), GlucoseAlertText.since(episode, zone),
            titleTag = "$tag:title", detailTag = "$tag:since")
        label(GlucoseAlertText.message(episode, null), "$tag:message", item)
        if (first && episode.kind != AlertKind.DATA_QUALITY) curve?.let { plot ->
            pieces.drawing(item, GlucoseChartCanvas(context).apply {
                show(plot)
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, 130)
        }
        val (routeLabel, destination) = GlucoseAlertText.route(episode)
        if (rescue != null && episode.kind == AlertKind.HYPO_RISK) {
            kit.views.primary(item, RescueText.TITLE, "$tag:rescue", true) { rescue(episode) }
        }
        kit.views.secondary(item, routeLabel, "$tag:open", true) { open(destination) }
        val answers = pieces.cells(item)
        GlucoseAlertText.actions(episode.status).forEachIndexed { index, action ->
            kit.views.secondary(answers, GlucoseAlertText.action(action), "$tag:${action.code}", true) { act(episode, action) }.apply {
                // Three side by side: small enough for «Entendido» to stay in one line on a narrow phone.
                textSize = 13f
                setPadding(kit.dp(4), paddingTop, kit.dp(4), paddingBottom)
                layoutParams = pieces.cell(answers, index == 0, 8)
            }
        }
    }

    /** The preferences as every form of Next: tap, change, one «Guardar». */
    private fun form() {
        val form = model.form ?: return
        val box = kit.card(content, GlucoseAlertText.FORM_TITLE, "alerts:form")
        model.rejection?.let { label(GlucoseAlertText.rejected(it), "alerts:form:rejected", box, ink = R.color.error_text) }
        if (model.saved) label(GlucoseAlertText.SAVED, "alerts:form:saved", box)
        fun update(change: (GlucoseAlertForm) -> GlucoseAlertForm, repaint: Boolean) {
            model.form = model.form?.let(change)
            if (repaint) { model.saved = false; refresh() }
        }
        pieces.row(box, R.drawable.ic_bell, DuoTone.AMBER, GlucoseAlertText.ENABLED, null, 48, titleTag = "alerts:form:enabled:label")
        kit.choices(box, listOf(
            FormKit.Option(GlucoseAlertText.ON, "alerts:form:enabled:on", form.enabled == true) {
                update({ it.copy(enabled = true) }, true)
            },
            FormKit.Option(GlucoseAlertText.OFF, "alerts:form:enabled:off", form.enabled == false) {
                update({ it.copy(enabled = false) }, true)
            },
        ))
        label(GlucoseAlertText.MODE, "alerts:form:mode:label", box, 13f, ink = R.color.secondary_text)
        kit.choices(box, AlertMode.entries.map { mode ->
            FormKit.Option(GlucoseAlertText.mode(mode), "alerts:form:mode:${mode.code}", form.mode == mode) {
                update({ it.copy(mode = mode) }, true)
            }
        })
        // ADR 0126: the rest as a strip of the day; two hours that cannot be read draw nothing.
        val strip = RestStrip(context).show(form.quietStart, form.quietEnd)
        box.addView(strip, LinearLayout.LayoutParams(-1, kit.dp(38)).apply { topMargin = kit.dp(6); bottomMargin = kit.dp(4) })
        val hours = kit.columns(box)
        val time = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
        kit.field(kit.cell(hours), GlucoseAlertText.QUIET_START, "alerts:form:quiet_start", form.quietStart) { v ->
            update({ it.copy(quietStart = v) }, false)
            model.form?.let { strip.show(it.quietStart, it.quietEnd) }
        }.inputType = time
        kit.field(kit.cell(hours), GlucoseAlertText.QUIET_END, "alerts:form:quiet_end", form.quietEnd) { v ->
            update({ it.copy(quietEnd = v) }, false)
            model.form?.let { strip.show(it.quietStart, it.quietEnd) }
        }.inputType = time
        val repeats = kit.columns(box)
        kit.field(kit.cell(repeats), GlucoseAlertText.REPEAT_CRITICAL, "alerts:form:repeat_critical", form.repeatCritical) { v ->
            update({ it.copy(repeatCritical = v) }, false)
        }.inputType = InputType.TYPE_CLASS_NUMBER
        kit.field(kit.cell(repeats), GlucoseAlertText.REPEAT_HIGH, "alerts:form:repeat_high", form.repeatHigh) { v ->
            update({ it.copy(repeatHigh = v) }, false)
        }.inputType = InputType.TYPE_CLASS_NUMBER
        kit.views.title(box, "Sonido y vibración")
        if (!noticesAllowed) {
            kit.views.notice(box, GlucoseAlertText.NOTICES_BLOCKED)
            kit.views.secondary(box, GlucoseAlertText.ALLOW_NOTICES, "alerts:form:allow", true, allowNotices)
        }
        kit.views.help(box, "Android guarda cada cambio de tono o vibración al instante. El volumen, el modo del móvil y el descanso también influyen.")
        val general = context.getSystemService(android.app.NotificationManager::class.java)
            .getNotificationChannel(org.bolusai.next.alerts.GlucoseAlerts.CHANNEL)
        if (general != null) {
            kit.views.text(box, GlucoseAlertText.channelState(general.importance, general.sound != null,
                general.shouldVibrate(), general.canBypassDnd()))
            kit.views.secondary(box, "Sonido y vibración · generales", "alerts:form:channel", true, openGeneralChannel)
        } else kit.views.help(box, "Android aún no ha creado el canal general de glucosa.")
        fullScreen(box, form, ::update)
        exerciseLow(box, form, ::update)
        kit.views.primary(box, GlucoseAlertText.SAVE, "alerts:form:save", true, save)
        kit.views.help(box, GlucoseAlertText.LOCAL, "alerts:form:local")
    }

    /** ADR 0115: the earlier low warning with noted exercise, part of the same form and of its one «Guardar». */
    private fun exerciseLow(box: LinearLayout, form: GlucoseAlertForm,
                            update: ((GlucoseAlertForm) -> GlucoseAlertForm, Boolean) -> Unit) {
        kit.views.divider(box)
        pieces.row(box, R.drawable.ic_exercise, DuoTone.GREEN, ExerciseText.LOW_ALERT, null, 48, titleTag = "alerts:form:exercise_low:label")
        kit.choices(box, listOf(
            FormKit.Option(GlucoseAlertText.ON, "alerts:form:exercise_low:on", form.exerciseLow) {
                update({ it.copy(exerciseLow = true) }, true)
            },
            FormKit.Option(GlucoseAlertText.OFF, "alerts:form:exercise_low:off", !form.exerciseLow) {
                update({ it.copy(exerciseLow = false) }, true)
            },
        ))
        kit.views.help(box, ExerciseText.LOW_ALERT_HELP, "alerts:form:exercise_low:help")
    }

    /**
     * ADR 0098: the switch of the full-screen notice, part of the same form and of its one «Guardar». While it is chosen
     * the form says what the system does not allow, with the way to change it; Next never changes it by itself.
     */
    private fun fullScreen(box: LinearLayout, form: GlucoseAlertForm,
                           update: ((GlucoseAlertForm) -> GlucoseAlertForm, Boolean) -> Unit) {
        kit.views.divider(box)
        pieces.row(box, R.drawable.ic_thermo, DuoTone.RED, GlucoseAlertText.FULL_SCREEN, null, 48, titleTag = "alerts:form:full_screen:label")
        kit.choices(box, listOf(
            FormKit.Option(GlucoseAlertText.ON, "alerts:form:full_screen:on", form.fullScreen) {
                update({ it.copy(fullScreen = true) }, true)
            },
            FormKit.Option(GlucoseAlertText.OFF, "alerts:form:full_screen:off", !form.fullScreen) {
                update({ it.copy(fullScreen = false) }, true)
            },
        ))
        kit.views.help(box, GlucoseAlertText.FULL_SCREEN_HELP, "alerts:form:full_screen:help")
        if (!form.fullScreen) return
        kit.choices(box, listOf(
            FormKit.Option("Alarma insistente", "alerts:alarm", form.insistent) {
                update({ it.copy(insistent = true) }, true)
            },
            FormKit.Option("Aviso normal", "alerts:normal", !form.insistent) {
                update({ it.copy(insistent = false) }, true)
            },
        ))
        kit.views.help(box, "La alarma pide a Android repetir el tono y la vibración hasta responder. " +
            "Comprueba el volumen de alarmas y No molestar en el nuevo canal. Guarda antes de probar.")
        kit.views.secondary(box, "Probar en 10 segundos", "alerts:trial", true) {
            org.bolusai.next.alerts.HypoTrial.arm(context.applicationContext, form.insistent)
        }
        val access = fullScreenAccess()
        val channel = context.getSystemService(android.app.NotificationManager::class.java)
            .getNotificationChannel(HypoFullScreen.channelId(form.insistent))
        if (channel != null) {
            kit.views.text(box, GlucoseAlertText.channelState(channel.importance, channel.sound != null,
                channel.shouldVibrate(), channel.canBypassDnd()))
            if (channel.importance < android.app.NotificationManager.IMPORTANCE_HIGH) {
                kit.views.notice(box, "Este canal no tiene importancia alta. La pantalla completa podría no aparecer. Revisa las notificaciones emergentes en Android.")
            }
        }
        if (!access.fullScreenAllowed) {
            label(GlucoseAlertText.FULL_SCREEN_DENIED, "alerts:form:full_screen:denied", box, ink = R.color.error_text)
            kit.views.secondary(box, GlucoseAlertText.FULL_SCREEN_ALLOW, "alerts:form:full_screen:allow", true,
                allowFullScreen)
        }
        if (access.bypassesDnd == false) {
            label(GlucoseAlertText.FULL_SCREEN_DND, "alerts:form:full_screen:dnd", box, ink = R.color.error_text)
        }
        kit.views.secondary(box, GlucoseAlertText.FULL_SCREEN_DND_OPEN, "alerts:form:full_screen:channel", true,
            openFullScreenChannel)
    }
}
