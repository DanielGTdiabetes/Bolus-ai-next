package org.bolusai.backup

/** Whether a store holds data the user would lose. Unknown is never empty: it is thrown as a failure. */
enum class Occupancy { EMPTY, HAS_DATA }

/**
 * One store that takes part in the backup (ADR 0070). The platform registers each local store once; a store that is
 * neither registered nor expressly excluded fails the registry test of the app.
 */
interface BackupParticipant {
    /** Stable id in the file. Never renamed: a backup names its stores by it. */
    val id: String
    val kind: StoreKind

    /** The schema version this build writes; a file with a later one is refused. */
    val schemaVersion: Int

    /** Writes this store's section, or nothing and null when the store does not exist on this phone. */
    fun export(writer: BackupWriter): StoreSummary?

    /** Throws [BackupRejected] with [BackupCodes.STORE_UNREADABLE] when it cannot be established. */
    fun occupancy(): Occupancy

    /** Starts building the store from a backup section somewhere the app does not read yet. */
    fun stage(schemaVersion: Int, objects: List<SqlObject>): StoreStage
}

/** A store being rebuilt aside. [complete] proves it (migrations included); [discard] removes it and is idempotent. */
interface StoreStage {
    fun beginTable(name: String, columns: List<String>)
    fun row(values: List<BackupValue>)
    fun endTable()
    fun complete()
    fun discard()
}

/**
 * Puts every completed stage in place at once, or nothing: on any failure it restores what was there and throws
 * [BackupRejected]. Platform code: it knows the files.
 */
fun interface RestoreCommit {
    fun commit(stages: List<Pair<BackupParticipant, StoreStage>>)
}

sealed interface BackupInspection {
    data class Valid(val summary: BackupSummary) : BackupInspection
    data class Invalid(val code: String, val store: String?) : BackupInspection
}

sealed interface RestoreOutcome {
    data class Restored(val summary: BackupSummary) : RestoreOutcome
    data class Rejected(val code: String, val stores: List<String>) : RestoreOutcome
}

/**
 * The backup of the app's local state (ADR 0070), independent of the platform. Export writes every registered store;
 * restore works only on a phone without data, validates the whole file before writing anything and then puts every
 * store in place at once or not at all. Nothing is merged, recalculated or reinterpreted.
 */
class LocalBackup(private val participants: List<BackupParticipant>) {
    init {
        require(participants.map { it.id }.toSet().size == participants.size) { "backup.duplicate_participant" }
    }

    fun export(sink: ByteSink, header: BackupHeader): BackupSummary {
        val writer = BackupWriter(sink, header)
        val stores = participants.mapNotNull { participant ->
            try {
                participant.export(writer)
            } catch (e: BackupRejected) {
                throw e
            } catch (e: RuntimeException) {
                throw BackupRejected(BackupCodes.EXPORT_FAILED, participant.id, e::class.simpleName)
            }
        }
        writer.finish()
        return BackupSummary(header, stores)
    }

    /** Reads and validates the whole file against the stores this build knows. Writes nothing. */
    fun inspect(source: ByteSource): BackupInspection = try {
        BackupInspection.Valid(BackupReader(source).read(CatalogCheck()))
    } catch (e: BackupRejected) {
        BackupInspection.Invalid(e.code, e.store)
    }

    /** Ids of the stores that hold data. Throws [BackupRejected] when one cannot be read. */
    fun occupied(): List<String> = participants.filter { participant ->
        try {
            participant.occupancy() == Occupancy.HAS_DATA
        } catch (e: BackupRejected) {
            throw e
        } catch (e: RuntimeException) {
            throw BackupRejected(BackupCodes.STORE_UNREADABLE, participant.id, e::class.simpleName)
        }
    }.map { it.id }

    /**
     * Restores the file [open] returns (it is opened twice: once to validate everything, once to build). Refused with
     * its cause, and without touching any store, when the file is invalid, when any store holds data or cannot be read,
     * when building a store fails or when the file changed between both readings.
     */
    fun restore(open: () -> ByteSource, commit: RestoreCommit): RestoreOutcome {
        val summary = when (val inspection = inspect(open())) {
            is BackupInspection.Invalid -> return RestoreOutcome.Rejected(inspection.code, listOfNotNull(inspection.store))
            is BackupInspection.Valid -> inspection.summary
        }
        val occupied = try {
            occupied()
        } catch (e: BackupRejected) {
            return RestoreOutcome.Rejected(e.code, listOfNotNull(e.store))
        }
        if (occupied.isNotEmpty()) return RestoreOutcome.Rejected(BackupCodes.NOT_EMPTY, occupied)
        val staging = Staging()
        try {
            val second = BackupReader(open()).read(staging)
            if (second != summary) throw BackupRejected(BackupCodes.CHANGED_DURING_RESTORE)
            commit.commit(staging.stages)
        } catch (e: BackupRejected) {
            staging.discardAll()
            return RestoreOutcome.Rejected(e.code, listOfNotNull(e.store ?: staging.currentId))
        } catch (e: RuntimeException) {
            staging.discardAll()
            return RestoreOutcome.Rejected(BackupCodes.STAGING_FAILED, listOfNotNull(staging.currentId))
        }
        staging.discardAll()
        return RestoreOutcome.Restored(summary)
    }

    private fun participant(id: String, kind: StoreKind, schemaVersion: Int): BackupParticipant {
        val participant = participants.firstOrNull { it.id == id } ?: throw BackupRejected(BackupCodes.UNKNOWN_STORE, id)
        if (participant.kind != kind) throw BackupRejected(BackupCodes.INVALID_STRUCTURE, id, "kind")
        if (schemaVersion > participant.schemaVersion) throw BackupRejected(BackupCodes.FUTURE_SCHEMA, id, "$schemaVersion")
        return participant
    }

    private inner class CatalogCheck : BackupVisitor {
        override fun beginStore(id: String, kind: StoreKind, schemaVersion: Int, objects: List<SqlObject>) {
            participant(id, kind, schemaVersion)
        }
    }

    private inner class Staging : BackupVisitor {
        val stages = ArrayList<Pair<BackupParticipant, StoreStage>>()
        private var current: StoreStage? = null
        var currentId: String? = null
            private set

        override fun beginStore(id: String, kind: StoreKind, schemaVersion: Int, objects: List<SqlObject>) {
            currentId = id
            val participant = participant(id, kind, schemaVersion)
            val stage = participant.stage(schemaVersion, objects)
            stages += participant to stage
            current = stage
        }

        override fun beginTable(name: String, columns: List<String>) = checkNotNull(current).beginTable(name, columns)
        override fun row(values: List<BackupValue>) = checkNotNull(current).row(values)
        override fun endTable() = checkNotNull(current).endTable()

        override fun endStore(summary: StoreSummary) {
            checkNotNull(current).complete()
            current = null
            currentId = null
        }

        fun discardAll() {
            stages.forEach { (_, stage) -> try { stage.discard() } catch (_: RuntimeException) { } }
        }
    }
}
