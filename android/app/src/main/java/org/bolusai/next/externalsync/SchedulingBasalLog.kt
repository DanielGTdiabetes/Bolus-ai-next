package org.bolusai.next.externalsync

import android.content.Context
import org.bolusai.basal.BasalAppendOutcome
import org.bolusai.basal.BasalEvent
import org.bolusai.next.basal.ClosableBasalLog

/**
 * The basal log of the Basal screen, which asks for an external-sync pass after every append (ADR 0092). The log itself
 * is untouched: the append is stored first, by the log, and the pass reads it afterwards on its own worker.
 */
internal class SchedulingBasalLog(
    private val log: ClosableBasalLog,
    private val context: Context,
) : ClosableBasalLog by log {
    override fun append(event: BasalEvent): BasalAppendOutcome = log.append(event).also { ExternalSync.schedule(context) }
}
