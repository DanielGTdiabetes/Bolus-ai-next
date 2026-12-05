package org.bolusai.next.suggestions

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.next.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0073 on a synthetic database file. Never opens the app's own isf-suggestions.db. Synthetic values only. */
@RunWith(AndroidJUnit4::class)
class SqliteIsfSuggestionStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-isf-suggestions-test.db"

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun <T> withStore(block: (SqliteIsfSuggestionStore) -> T): T {
        val store = SqliteIsfSuggestionStore(context, name)
        try { return block(store) } finally { store.close() }
    }

    private fun suggestion(id: String, from: Int, to: Int, at: Long = 1_000L, autosens: Boolean = false) = IsfSuggestion(id, at,
        "key_${from}_$to", from, to, IsfSuggestionDirection.INCREASE, "Sintética",
        if (autosens) IsfSuggestionEvidence(IsfSuggestionSource.AUTOSENS_ADVISOR, 50.0, 54.5, autosensRatio = 0.92)
        else IsfSuggestionEvidence(IsfSuggestionSource.ISF_CHECK, 50.0, 55.0, 0.35, "high", 70.0, 14), "synthetic-rules")

    private fun available(store: IsfSuggestionStore) = (store.read() as IsfSuggestionRead.Available).suggestions

    @Test fun aNewFileHasTheFrozenSchemaAndNoSuggestions() {
        withStore { assertEquals(emptyList<IsfSuggestion>(), available(it)) }
        raw().use { db ->
            assertEquals(IsfSuggestionSchema.VERSION, db.version)
            assertTrue(IsfSuggestionSchema.matches(db))
        }
    }

    @Test fun suggestionsAndDecisionsSurviveReopeningAsAfterARestart() {
        val check = suggestion("a", 360, 720)
        val advisor = suggestion("b", 720, 1080, at = 2_000L, autosens = true)
        withStore { s ->
            assertEquals(IsfSuggestionInsert.Inserted(check), s.insert(check))
            assertEquals(IsfSuggestionInsert.Inserted(advisor), s.insert(advisor))
            assertEquals(IsfSuggestionInsert.AlreadyStored(check), s.insert(check))
            assertEquals(IsfSuggestionInsert.Failed(IsfSuggestionCodes.ID_CONFLICT), s.insert(check.copy(reason = "otra")))
            assertEquals(IsfSuggestionInsert.PendingExists(check), s.insert(suggestion("c", 600, 700)))
        }
        withStore { s ->
            assertEquals(listOf(advisor, check), available(s))
            val accepted = s.resolve("a", IsfSuggestionStatus.ACCEPTED, 3_000L, 55.0, 7) as IsfSuggestionResolve.Resolved
            assertEquals(IsfSuggestionStatus.ACCEPTED, accepted.suggestion.status)
            assertEquals(IsfSuggestionResolve.NotPending(accepted.suggestion),
                s.resolve("a", IsfSuggestionStatus.REJECTED, 4_000L, null, null))
            assertTrue(s.resolve("b", IsfSuggestionStatus.REJECTED, 4_000L, null, null) is IsfSuggestionResolve.Resolved)
            assertEquals(IsfSuggestionResolve.NotFound, s.resolve("x", IsfSuggestionStatus.REJECTED, 4_000L, null, null))
        }
        withStore { s ->
            val read = s.read() as IsfSuggestionRead.Available
            assertEquals(emptyList<IsfSuggestion>(), read.pending)
            assertEquals(listOf(7L), read.suggestions.mapNotNull { it.appliedProfileVersion })
            // The stretch takes a new suggestion once the old one is decided.
            assertTrue(s.insert(suggestion("c", 600, 700, at = 5_000L)) is IsfSuggestionInsert.Inserted)
        }
    }

    @Test fun theSchemaKeepsOnePendingPerStretchDecidesOnceAndNeverDeletes() {
        withStore { it.insert(suggestion("a", 360, 720)) }
        raw().use { db ->
            for (sql in listOf(
                "INSERT INTO isf_suggestions SELECT 'z', created_at_ms, bucket_key, from_minute, to_minute, parameter, " +
                    "direction, reason, source, old_isf, new_isf, change_ratio, confidence, median_observed, days_analyzed, " +
                    "autosens_ratio, status, resolved_at_ms, applied_isf, applied_profile_version, rule_set " +
                    "FROM isf_suggestions WHERE id = 'a'",
                "UPDATE isf_suggestions SET status = 'accepted', resolved_at_ms = 1 WHERE id = 'a'",
                "UPDATE isf_suggestions SET new_isf = 60 WHERE id = 'a'",
            )) {
                try {
                    db.execSQL(sql)
                    fail("must be refused: $sql")
                } catch (_: SQLiteConstraintException) {
                } catch (_: SQLiteException) {
                }
            }
            db.execSQL("UPDATE isf_suggestions SET status = 'rejected', resolved_at_ms = 2 WHERE id = 'a'")
            for (sql in listOf("UPDATE isf_suggestions SET status = 'pending', resolved_at_ms = NULL WHERE id = 'a'",
                "DELETE FROM isf_suggestions WHERE id = 'a'")) {
                try {
                    db.execSQL(sql)
                    fail("must be refused: $sql")
                } catch (_: SQLiteException) {
                }
            }
        }
    }

    @Test fun aForeignNewerOrUndecodableFileIsACauseNeverAnEmptyList() {
        raw().use { db ->
            db.execSQL("CREATE TABLE other (x INTEGER)")
            db.version = 1
        }
        withStore { s ->
            assertEquals(IsfSuggestionRead.Failed(IsfSuggestionCodes.UNSUPPORTED_SCHEMA), s.read())
            assertEquals(IsfSuggestionInsert.Failed(IsfSuggestionCodes.UNSUPPORTED_SCHEMA), s.insert(suggestion("a", 0, 60)))
        }
        context.deleteDatabase(name)
        withStore { it.read() }
        raw().use { it.version = 2 }
        withStore { assertEquals(IsfSuggestionRead.Failed(IsfSuggestionCodes.UNSUPPORTED_SCHEMA), it.read()) }
        context.deleteDatabase(name)
        withStore { it.read() }
        // A pending row whose direction contradicts its values does not decode.
        raw().use {
            it.execSQL("INSERT INTO isf_suggestions (id, created_at_ms, bucket_key, from_minute, to_minute, parameter, " +
                "direction, reason, source, old_isf, new_isf, status, rule_set) VALUES ('a', 1, 'k', 0, 60, 'isf', " +
                "'increase', 'Sintética', 'isf_check', 50, 40, 'pending', 'synthetic-rules')")
        }
        withStore { assertEquals(IsfSuggestionRead.Failed(IsfSuggestionCodes.CORRUPT_ROW), it.read()) }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqliteIsfSuggestionStore(context)
            fail("the app's own suggestions must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(IsfSuggestionGuard.REAL_DATABASE_DENIED, expected.message)
        }
        val previous = MainActivity.isfSuggestionStoreFactory
        MainActivity.isfSuggestionStoreFactory = null
        try {
            assertSame(UnavailableIsfSuggestionStore, MainActivity.isfSuggestionStore(context))
        } finally {
            MainActivity.isfSuggestionStoreFactory = previous
        }
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
}
