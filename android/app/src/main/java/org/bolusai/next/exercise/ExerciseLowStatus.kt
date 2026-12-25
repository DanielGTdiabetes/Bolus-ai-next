package org.bolusai.next.exercise

import android.content.Context
import org.bolusai.engine.alerts.CandidateGlucoseAlertRules
import org.bolusai.exercise.ExerciseAlertRules
import org.bolusai.exercise.ExerciseLogRead
import org.bolusai.exercise.ExerciseLogState
import org.bolusai.exercise.ExerciseMoment
import org.bolusai.next.alerts.GlucoseAlertRead
import org.bolusai.next.alerts.GlucoseAlerts
import org.bolusai.next.status.LocalStores
import org.bolusai.next.status.StoreProbe
import org.bolusai.next.ui.DoseHistoryText
import org.bolusai.status.StatusFact
import org.bolusai.status.StatusGroup
import org.bolusai.status.StatusItem
import org.bolusai.status.StatusLevel
import org.bolusai.status.StoreFacts
import org.bolusai.status.StoreStatus
import java.time.ZoneId

/** The earlier low warning with exercise in «Estado» (ADR 0115): the limit in use now, or why it is the fixed one. */
internal object ExerciseLowStatus {
    const val ID = "notice.exercise_low_alert"
    const val TITLE = "Aviso de baja con ejercicio"
    const val OFF = "Desactivado."
    const val ALERTS_OFF = "Activado, pero las alertas de glucosa están apagadas: no avisa."
    private const val FIXED = CandidateGlucoseAlertRules.LOW_AT_OR_BELOW_MGDL

    fun item(read: ExerciseLowRead, alertsOn: Boolean, zone: ZoneId): StatusItem {
        fun item(level: StatusLevel, summary: String, code: String? = null, limit: Int = FIXED) = StatusItem(ID,
            StatusGroup.NOTICES, TITLE, level, summary, code, facts = listOf(StatusFact("low_mg_dl", limit.toString()),
                StatusFact("rules", ExerciseAlertRules.ID)))
        return when (read) {
            ExerciseLowRead.Off -> item(StatusLevel.OFF, OFF)
            is ExerciseLowRead.Failed -> item(StatusLevel.WARNING, "Activado, pero no se puede leer el registro de " +
                "ejercicio (${read.code}): el aviso de baja usa su límite de siempre, $FIXED mg/dL.", read.code)
            is ExerciseLowRead.On -> if (!alertsOn) item(StatusLevel.OFF, ALERTS_OFF) else {
                val limit = ExerciseAlertRules.lowAtOrBelowMgDl(read.moment) ?: FIXED
                when (val moment = read.moment) {
                    ExerciseMoment.None -> item(StatusLevel.OK, "Activado. Sin ejercicio en las últimas " +
                        "${ExerciseAlertRules.AFTER_HOURS} horas: límite de $limit mg/dL.")
                    is ExerciseMoment.During -> item(StatusLevel.OK, "Activado. Ejercicio desde el " +
                        DoseHistoryText.time(moment.session.startedAtEpochMs, zone) +
                        (if (moment.session.running) ", sigue en marcha" else "") + ": límite de $limit mg/dL.", limit = limit)
                    is ExerciseMoment.After -> item(StatusLevel.OK, "Activado. Ejercicio terminado: límite de $limit mg/dL " +
                        "hasta el ${DoseHistoryText.time(moment.untilEpochMs, zone)}.", limit = limit)
                }
            }
        }
    }

    /** Looks without creating or migrating any file, as every provider of «Estado» (ADR 0065). */
    fun item(context: Context, probe: StoreProbe, nowEpochMs: Long, zone: ZoneId): StatusItem {
        val read = ExerciseLowAlert.of(ExerciseLowAlert.switch(context).enabled, nowEpochMs) {
            when (val facts = probe.look(LocalStores.EXERCISE)) {
                StoreFacts.Absent -> ExerciseLogRead.Available(ExerciseLogState(emptyList()))
                is StoreFacts.Present -> if (facts.version == LocalStores.EXERCISE.expectedVersion) {
                    ExerciseLogs.open(context).use { it.read() }
                } else ExerciseLogRead.Failed(StoreStatus.item(LocalStores.EXERCISE, facts).code ?: StoreStatus.OLDER_SCHEMA)
                is StoreFacts.Unreadable -> ExerciseLogRead.Failed(facts.code)
                is StoreFacts.Unavailable -> ExerciseLogRead.Failed(facts.code)
            }
        }
        val alertsOn = probe.current(LocalStores.ALERTS) && GlucoseAlerts.store(context).use { store ->
            (store.read() as? GlucoseAlertRead.Available)?.data?.preferences?.enabled == true
        }
        return item(read, alertsOn, zone)
    }
}
