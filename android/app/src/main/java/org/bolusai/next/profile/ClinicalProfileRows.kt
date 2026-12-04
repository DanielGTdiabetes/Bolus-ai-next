package org.bolusai.next.profile

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.bolusai.profile.*

/** Signals a stored content schema or event kind this build does not know: never guessed, never repaired. */
internal class UnsupportedProfileSchema : RuntimeException()

/**
 * Strict row codec of `clinical-profile.db` v6, shared by the adapter and the migration. Any unexpected storage type,
 * unknown code or impossible value throws; nothing is coerced or defaulted. Limit rows exist only for content schemas
 * that define limits (ADR 0025): a schema 1 version with a limit row, or a schema 2 version missing one, is corrupt.
 * Exactly one curve row exists for each content schema 3 version and none for earlier ones (ADR 0027), and exactly one
 * Warsaw strategy row for each content schema 7 version and none for earlier ones (ADR 0048).
 */
internal object ClinicalProfileRows {
    fun insertVersion(db: SQLiteDatabase, version: ProfileVersion) {
        val content = version.content
        db.insertOrThrow("profile_versions", null, ContentValues().apply {
            put("version", version.version)
            put("schema_version", content.schemaVersion)
            when (val unit = content.glucoseUnit) {
                Setting.NotConfigured -> putNull("glucose_unit")
                is Setting.Declared -> put("glucose_unit", unit.value.code)
            }
            when (val zone = content.timeZone) {
                Setting.NotConfigured -> putNull("time_zone")
                is Setting.Declared -> put("time_zone", zone.value.id)
            }
            put("content_sha256", version.contentSha256)
            put("origin", version.origin.code)
            version.restoredFrom?.let { put("restored_from", it) } ?: putNull("restored_from")
            put("created_at_ms", version.createdAtEpochMs)
            put("writer", version.writer)
        })
        content.schedules.forEach { schedule ->
            schedule.segments.forEach { segment ->
                db.insertOrThrow("profile_segments", null, ContentValues().apply {
                    put("version", version.version)
                    put("parameter", schedule.parameter.code)
                    put("start_minute", segment.startMinute)
                    put("end_minute", segment.endMinute)
                    when (val value = segment.value) {
                        ProfileValue.NotConfigured -> putNull("value")
                        is ProfileValue.Entered -> put("value", value.decimal.text)
                    }
                })
            }
        }
        content.limits.forEach { (limit, value) ->
            db.insertOrThrow("profile_limits", null, ContentValues().apply {
                put("version", version.version)
                put("limit_code", limit.code)
                when (value) {
                    ProfileValue.NotConfigured -> putNull("value")
                    is ProfileValue.Entered -> put("value", value.decimal.text)
                }
            })
        }
        content.insulinCurve?.let { curve ->
            db.insertOrThrow("profile_insulin_curve", null, ContentValues().apply {
                put("version", version.version)
                when (curve) {
                    Setting.NotConfigured -> putNull("curve")
                    is Setting.Declared -> put("curve", curve.value.code)
                }
            })
        }
        content.warsawStrategy?.let { strategy ->
            db.insertOrThrow("profile_warsaw_strategy", null, ContentValues().apply {
                put("version", version.version)
                when (strategy) {
                    Setting.NotConfigured -> putNull("strategy")
                    is Setting.Declared -> put("strategy", strategy.value.code)
                }
            })
        }
    }

    fun insertEvent(db: SQLiteDatabase, event: ConfirmationEvent) {
        db.insertOrThrow("profile_confirmation_events", null, ContentValues().apply {
            put("seq", event.seq)
            put("operation_id", event.operationId.value)
            put("kind", event.kind.code)
            put("contract_version", event.contractVersion)
            event.profileVersion?.let { put("profile_version", it) } ?: putNull("profile_version")
            event.contentSha256?.let { put("content_sha256", it) } ?: putNull("content_sha256")
            event.revokesSeq?.let { put("revokes_seq", it) } ?: putNull("revokes_seq")
            put("observed_event_seq", event.observedEventSeq)
            put("recorded_at_ms", event.recordedAtEpochMs)
            put("writer", event.writer)
        })
    }

    private class Row(
        val version: Long, val schemaVersion: Int, val unit: String?, val zone: String?, val sha: String,
        val origin: String, val restoredFrom: Long?, val createdAt: Long, val writer: String,
    )

    private class SegmentRow(val parameter: String, val start: Int, val end: Int, val value: String?)

    private class LimitRow(val code: String, val value: String?)

    /** One curve row; [curve] null is a stored "not configured". */
    private class CurveRow(val curve: String?)

    /** One Warsaw strategy row; [strategy] null is a stored "not configured". */
    private class StrategyRow(val strategy: String?)

    /** Every version, decoded and individually validated; chain rules are validated by the shared domain. */
    fun readVersions(db: SQLiteDatabase): List<ProfileVersion> {
        val rows = db.rawQuery("SELECT * FROM profile_versions ORDER BY version", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(row(cursor)) }
        }
        val segments = db.rawQuery(
            "SELECT version, parameter, start_minute, end_minute, value FROM profile_segments ORDER BY version, parameter, start_minute",
            null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to segmentRow(cursor)) }
        }.groupBy({ it.first }, { it.second })
        val limits = db.rawQuery("SELECT version, limit_code, value FROM profile_limits ORDER BY version, limit_code",
            null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to limitRow(cursor)) }
        }.groupBy({ it.first }, { it.second })
        val curves = db.rawQuery("SELECT version, curve FROM profile_insulin_curve ORDER BY version", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to curveRow(cursor)) }
        }.groupBy({ it.first }, { it.second })
        val strategies = db.rawQuery("SELECT version, strategy FROM profile_warsaw_strategy ORDER BY version", null)
            .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to strategyRow(cursor)) } }
            .groupBy({ it.first }, { it.second })
        // Orphan segments, limits, curves or strategies (no version row) are corruption, never ignored.
        require(segments.keys.all { number -> rows.any { it.version == number } })
        require(limits.keys.all { number -> rows.any { it.version == number } })
        require(curves.keys.all { number -> rows.any { it.version == number } })
        require(strategies.keys.all { number -> rows.any { it.version == number } })
        return rows.map {
            decode(it, segments[it.version].orEmpty(), limits[it.version].orEmpty(), curves[it.version].orEmpty(),
                strategies[it.version].orEmpty())
        }
    }

    fun readVersion(db: SQLiteDatabase, number: Long): ProfileVersion? {
        val row = db.rawQuery("SELECT * FROM profile_versions WHERE version = ?", arrayOf(number.toString())).use {
            if (it.moveToFirst()) row(it) else null
        } ?: return null
        val segments = db.rawQuery(
            "SELECT version, parameter, start_minute, end_minute, value FROM profile_segments WHERE version = ? ORDER BY parameter, start_minute",
            arrayOf(number.toString())).use { cursor -> buildList { while (cursor.moveToNext()) add(segmentRow(cursor)) } }
        val limits = db.rawQuery("SELECT version, limit_code, value FROM profile_limits WHERE version = ? ORDER BY limit_code",
            arrayOf(number.toString())).use { cursor -> buildList { while (cursor.moveToNext()) add(limitRow(cursor)) } }
        val curves = db.rawQuery("SELECT version, curve FROM profile_insulin_curve WHERE version = ?",
            arrayOf(number.toString())).use { cursor -> buildList { while (cursor.moveToNext()) add(curveRow(cursor)) } }
        val strategies = db.rawQuery("SELECT version, strategy FROM profile_warsaw_strategy WHERE version = ?",
            arrayOf(number.toString())).use { cursor -> buildList { while (cursor.moveToNext()) add(strategyRow(cursor)) } }
        return decode(row, segments, limits, curves, strategies)
    }

    /** Every confirmation event, in seq order, each well formed; history rules are validated by the shared domain. */
    fun readEvents(db: SQLiteDatabase): List<ConfirmationEvent> =
        db.rawQuery("SELECT * FROM profile_confirmation_events ORDER BY seq", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val kind = ConfirmationEventKind.fromCode(requireNotNull(cursor.text("kind"))) ?: throw UnsupportedProfileSchema()
                    add(ConfirmationEvent(
                        seq = requireNotNull(cursor.integer("seq")),
                        operationId = OperationId(requireNotNull(cursor.text("operation_id"))),
                        kind = kind,
                        contractVersion = Math.toIntExact(requireNotNull(cursor.integer("contract_version"))),
                        profileVersion = cursor.integer("profile_version"),
                        contentSha256 = cursor.text("content_sha256"),
                        revokesSeq = cursor.integer("revokes_seq"),
                        observedEventSeq = requireNotNull(cursor.integer("observed_event_seq")),
                        recordedAtEpochMs = requireNotNull(cursor.integer("recorded_at_ms")),
                        writer = requireNotNull(cursor.text("writer")),
                    ))
                }
            }
        }

    /** The single retention row of v5 (ADR 0034); a missing, extra or malformed row is corruption. */
    fun readMark(db: SQLiteDatabase): RetentionMark =
        db.rawQuery("SELECT * FROM profile_retention", null).use { cursor ->
            require(cursor.moveToFirst())
            val mark = RetentionMark(requireNotNull(cursor.integer("oldest_kept_version")),
                requireNotNull(cursor.integer("events_pruned_through")))
            require(cursor.integer("id") == 1L && !cursor.moveToNext())
            mark
        }

    /** Versions, events and the retention mark from the caller's transaction, validated together (ADR 0014, 4.5). */
    fun readRecord(db: SQLiteDatabase): ProfileRecordRead =
        ProfileRecord.validate(readVersions(db), readEvents(db), readMark(db))

    /**
     * Applies [retention] inside the caller's transaction (ADR 0034): raises the mark first, because the v5 delete
     * triggers only allow rows the mark has passed, then deletes events newest first (a revocation before the
     * confirmation it revokes) and then each removed version's segments, limits, curve and Warsaw strategy before the
     * version itself, newest first. Every statement must remove exactly the expected rows; anything else throws and rolls back.
     */
    fun applyRetention(db: SQLiteDatabase, retention: RetentionPlan) {
        val mark = retention.mark
        db.compileStatement("UPDATE profile_retention SET oldest_kept_version = ?, events_pruned_through = ? WHERE id = 1")
            .use { statement ->
                statement.bindLong(1, mark.oldestKeptVersion)
                statement.bindLong(2, mark.eventsPrunedThrough)
                check(statement.executeUpdateDelete() == 1)
            }
        retention.droppedEvents.forEach { seq ->
            check(db.delete("profile_confirmation_events", "seq = ?", arrayOf(seq.toString())) == 1)
        }
        retention.droppedVersions.forEach { number ->
            val version = arrayOf(number.toString())
            check(db.delete("profile_segments", "version = ?", version) > 0)
            db.delete("profile_limits", "version = ?", version)
            db.delete("profile_insulin_curve", "version = ?", version)
            db.delete("profile_warsaw_strategy", "version = ?", version)
            check(db.delete("profile_versions", "version = ?", version) == 1)
        }
    }

    private fun Cursor.text(key: String): String? = getColumnIndexOrThrow(key).let { index ->
        when (getType(index)) {
            Cursor.FIELD_TYPE_NULL -> null
            Cursor.FIELD_TYPE_STRING -> getString(index)
            else -> throw IllegalArgumentException(ProfileFailure.INVALID_RECORD.code)
        }
    }

    private fun Cursor.integer(key: String): Long? = getColumnIndexOrThrow(key).let { index ->
        when (getType(index)) {
            Cursor.FIELD_TYPE_NULL -> null
            Cursor.FIELD_TYPE_INTEGER -> getLong(index)
            else -> throw IllegalArgumentException(ProfileFailure.INVALID_RECORD.code)
        }
    }

    private fun row(cursor: Cursor) = Row(
        requireNotNull(cursor.integer("version")),
        Math.toIntExact(requireNotNull(cursor.integer("schema_version"))),
        cursor.text("glucose_unit"), cursor.text("time_zone"), requireNotNull(cursor.text("content_sha256")),
        requireNotNull(cursor.text("origin")), cursor.integer("restored_from"),
        requireNotNull(cursor.integer("created_at_ms")), requireNotNull(cursor.text("writer")),
    )

    private fun segmentRow(cursor: Cursor): SegmentRow {
        require(cursor.getType(1) == Cursor.FIELD_TYPE_STRING && cursor.getType(2) == Cursor.FIELD_TYPE_INTEGER &&
            cursor.getType(3) == Cursor.FIELD_TYPE_INTEGER &&
            cursor.getType(4) in listOf(Cursor.FIELD_TYPE_NULL, Cursor.FIELD_TYPE_STRING))
        return SegmentRow(cursor.getString(1), Math.toIntExact(cursor.getLong(2)), Math.toIntExact(cursor.getLong(3)),
            if (cursor.isNull(4)) null else cursor.getString(4))
    }

    private fun limitRow(cursor: Cursor): LimitRow {
        require(cursor.getType(1) == Cursor.FIELD_TYPE_STRING &&
            cursor.getType(2) in listOf(Cursor.FIELD_TYPE_NULL, Cursor.FIELD_TYPE_STRING))
        return LimitRow(cursor.getString(1), if (cursor.isNull(2)) null else cursor.getString(2))
    }

    private fun curveRow(cursor: Cursor): CurveRow {
        require(cursor.getType(0) == Cursor.FIELD_TYPE_INTEGER &&
            cursor.getType(1) in listOf(Cursor.FIELD_TYPE_NULL, Cursor.FIELD_TYPE_STRING))
        return CurveRow(if (cursor.isNull(1)) null else cursor.getString(1))
    }

    private fun strategyRow(cursor: Cursor): StrategyRow {
        require(cursor.getType(0) == Cursor.FIELD_TYPE_INTEGER &&
            cursor.getType(1) in listOf(Cursor.FIELD_TYPE_NULL, Cursor.FIELD_TYPE_STRING))
        return StrategyRow(if (cursor.isNull(1)) null else cursor.getString(1))
    }

    private fun decode(row: Row, segments: List<SegmentRow>, limitRows: List<LimitRow>, curveRows: List<CurveRow>,
                       strategyRows: List<StrategyRow>): ProfileVersion {
        val catalog = ProfileCatalog.parameters(row.schemaVersion) ?: throw UnsupportedProfileSchema()
        val limitCatalog = ProfileCatalog.limits(row.schemaVersion) ?: throw UnsupportedProfileSchema()
        val limits = limitRows.associate { limit ->
            requireNotNull(ProfileLimit.fromCode(limit.code)) to
                (limit.value?.let { ProfileValue.Entered(CanonicalDecimal(it)) } ?: ProfileValue.NotConfigured)
        }
        require(limits.size == limitRows.size && limits.keys == limitCatalog.toSet())
        val curve: Setting<InsulinCurveCode>? = if (!ProfileCatalog.hasInsulinCurve(row.schemaVersion)) {
            require(curveRows.isEmpty())
            null
        } else {
            val stored = curveRows.single().curve
            stored?.let { Setting.Declared(requireNotNull(InsulinCurveCode.fromCode(it))) } ?: Setting.NotConfigured
        }
        val strategy: Setting<WarsawStrategyCode>? = if (!ProfileCatalog.hasWarsawStrategy(row.schemaVersion)) {
            require(strategyRows.isEmpty())
            null
        } else {
            val stored = strategyRows.single().strategy
            stored?.let { Setting.Declared(requireNotNull(WarsawStrategyCode.fromCode(it))) } ?: Setting.NotConfigured
        }
        val unit: Setting<GlucoseUnit> = row.unit?.let { Setting.Declared(requireNotNull(GlucoseUnit.fromCode(it))) }
            ?: Setting.NotConfigured
        val zone: Setting<ProfileTimeZone> = row.zone?.let { Setting.Declared(ProfileTimeZone(it)) } ?: Setting.NotConfigured
        val byParameter = segments.groupBy { requireNotNull(ProfileParameter.fromCode(it.parameter)) }
        require(byParameter.keys == catalog.toSet())
        val content = ProfileContent(row.schemaVersion, unit, zone, catalog.map { parameter ->
            ParameterSchedule(parameter, byParameter.getValue(parameter).sortedBy { it.start }.map {
                TimeSegment(it.start, it.end, it.value?.let { text -> ProfileValue.Entered(CanonicalDecimal(text)) }
                    ?: ProfileValue.NotConfigured)
            })
        }, limits, curve, strategy)
        val origin = requireNotNull(ProfileOrigin.fromCode(row.origin))
        // ProfileVersion re-derives the fingerprint from the decoded content and rejects any mismatch.
        return ProfileVersion(row.version, content, row.sha, origin, row.restoredFrom, row.createdAt, row.writer)
    }
}
