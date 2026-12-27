package org.bolusai.next.exercise

import org.bolusai.engine.mealreview.NotJudged
import org.bolusai.exercise.ExerciseLogRead

/**
 * ADR 0128: whether noted exercise touches a meal's review. The calculation use cases never see the exercise log
 * (ADR 0115); the review only gets this answer, and a log that cannot be read is said, never «no exercise».
 */
internal object ExerciseDuringMeal {
    fun of(read: ExerciseLogRead?, startEpochMs: Long, endEpochMs: Long): NotJudged? = when (read) {
        is ExerciseLogRead.Available -> NotJudged.EXERCISE.takeIf {
            read.state.sessions.any {
                it.startedAtEpochMs <= endEpochMs && (it.endedAtEpochMs ?: Long.MAX_VALUE) >= startEpochMs
            }
        }
        else -> NotJudged.EXERCISE_UNKNOWN
    }
}
