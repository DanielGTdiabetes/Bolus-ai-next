package org.bolusai.next.injection

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.injection.InjectionSiteCodes
import org.bolusai.injection.InjectionSiteLog
import org.bolusai.injection.InjectionSites
import org.bolusai.injection.InsulinKind
import org.bolusai.injection.SiteAppendOutcome
import org.bolusai.injection.SiteClock
import org.bolusai.injection.SiteLogRead
import org.bolusai.injection.SiteLogState
import org.bolusai.next.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0050 on a synthetic database file. Never opens the app's own injection-sites.db. */
@RunWith(AndroidJUnit4::class)
class SqliteInjectionSiteLogDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-injection-sites-test.db"
    private var now = 10_000L

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun <T> withStore(block: (SqliteInjectionSiteLog) -> T): T {
        val store = SqliteInjectionSiteLog(context, name)
        try { return block(store) } finally { store.close() }
    }

    private fun log(store: SqliteInjectionSiteLog) = InjectionSiteLog(store, SiteClock { now }, "test/synthetic")
    private fun state(store: SqliteInjectionSiteLog) = (store.read() as SiteLogRead.Available).state
    private fun site(kind: InsulinKind, id: String) = requireNotNull(InjectionSites.parse(kind, id))

    @Test fun aNewFileIsAnEmptyLog() {
        withStore { assertEquals(SiteLogState(emptyList()), state(it)) }
    }

    @Test fun sitesSurviveReopeningAndTheRotationFollowsThem() {
        withStore { s ->
            assertEquals(SiteAppendOutcome.Appended,
                log(s).noteWithDose("s-d1", InsulinKind.RAPID, site(InsulinKind.RAPID, "abd_l_top:3"), 9_000, "d1"))
            now = 20_000
            assertEquals(SiteAppendOutcome.Appended, log(s).markLast("m1", InsulinKind.BASAL, site(InsulinKind.BASAL, "leg_right:1")))
        }
        withStore { s ->
            val state = state(s)
            assertEquals("abd_l_mid:1", state.next(InsulinKind.RAPID).id)
            assertEquals("glute_left:1", state.next(InsulinKind.BASAL).id)
            assertEquals(listOf("d1"), state.history(InsulinKind.RAPID).map { it.doseEventId })
        }
    }

    @Test fun aRetryIsAReplayAndADoseHasOneSite() {
        withStore { s ->
            val site = site(InsulinKind.RAPID, "abd_r_mid:2")
            log(s).noteWithDose("s-d1", InsulinKind.RAPID, site, 9_000, "d1")
            assertEquals(SiteAppendOutcome.Replayed, log(s).noteWithDose("s-d1", InsulinKind.RAPID, site, 9_000, "d1"))
            assertEquals(SiteAppendOutcome.Rejected(InjectionSiteCodes.EVENT_ID_CONFLICT),
                log(s).noteWithDose("s-d1", InsulinKind.RAPID, site(InsulinKind.RAPID, "abd_r_mid:3"), 9_000, "d1"))
            assertEquals(SiteAppendOutcome.Rejected(InjectionSiteCodes.DOSE_ALREADY_HAS_SITE),
                log(s).noteWithDose("s-d1b", InsulinKind.RAPID, site, 9_000, "d1"))
            assertEquals(1, state(s).events.size)
        }
    }

    @Test fun rowsCannotBeUpdatedOrDeleted() {
        withStore { log(it).markLast("m1", InsulinKind.BASAL, site(InsulinKind.BASAL, "glute_left:1")) }
        raw().use { db ->
            for (sql in listOf("UPDATE site_events SET site = 'leg_left:1'", "DELETE FROM site_events")) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (expected: android.database.SQLException) {
                    assertTrue(expected.message.orEmpty().contains("injection_sites.append_only"))
                }
            }
        }
        withStore { assertEquals("glute_left:1", state(it).events.single().siteId) }
    }

    @Test fun aForeignOrNewerFileIsUnsupportedAndLeftUntouched() {
        raw().use { db ->
            db.execSQL("CREATE TABLE other (x INTEGER)")
            db.version = 1
        }
        withStore { s ->
            assertEquals(SiteLogRead.Failed(InjectionSiteCodes.UNSUPPORTED_SCHEMA), s.read())
            assertEquals(SiteAppendOutcome.Rejected(InjectionSiteCodes.UNSUPPORTED_SCHEMA),
                log(s).markLast("m1", InsulinKind.BASAL, site(InsulinKind.BASAL, "leg_left:1")))
        }
        context.deleteDatabase(name)
        withStore { log(it).markLast("m1", InsulinKind.BASAL, site(InsulinKind.BASAL, "leg_left:1")) }
        raw().use { it.version = 2 }
        withStore { assertEquals(SiteLogRead.Failed(InjectionSiteCodes.UNSUPPORTED_SCHEMA), it.read()) }
    }

    @Test fun aCorruptRowIsReportedNotRepaired() {
        withStore { log(it).markLast("m1", InsulinKind.BASAL, site(InsulinKind.BASAL, "leg_left:1")) }
        raw().use { db ->
            db.execSQL("INSERT INTO site_events (event_id, at_ms, writer, kind, site, used_ms, dose_event_id, status) " +
                "VALUES ('m2', 10000, 'raw', 'basal', 'leg_left:9', 10000, NULL, '${InjectionSiteCodes.STATUS}')")
        }
        withStore { assertEquals(SiteLogRead.Failed(InjectionSiteCodes.CORRUPT_ROW), it.read()) }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqliteInjectionSiteLog(context)
            fail("the app's own injection sites must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(InjectionSiteStorageGuard.REAL_DATABASE_DENIED, expected.message)
        }
        val previous = MainActivity.siteLogFactory
        MainActivity.siteLogFactory = null
        try {
            assertSame(UnavailableSiteLog, MainActivity.siteLog(context))
        } finally {
            MainActivity.siteLogFactory = previous
        }
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
}
