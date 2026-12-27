package org.bolusai.next

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.core.graphics.withClip
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.basal.BasalEvent
import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.engine.alerts.AlertEpisode
import org.bolusai.engine.alerts.AlertKind
import org.bolusai.engine.alerts.AlertMode
import org.bolusai.engine.alerts.AlertPreferences
import org.bolusai.engine.alerts.AlertRoute
import org.bolusai.engine.alerts.AlertSeverity
import org.bolusai.engine.alerts.AlertStatus
import org.bolusai.engine.alerts.AlertVariant
import org.bolusai.engine.forecast.OutcomeContext
import org.bolusai.engine.forecast.OutcomeSeed
import org.bolusai.engine.forecast.SeedBucket
import org.bolusai.injection.InsulinKind
import org.bolusai.injection.SiteEvent
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.DualPlanEvent
import org.bolusai.meallog.MealEvent
import org.bolusai.meals.draftField
import org.bolusai.meals.MealContent
import org.bolusai.meals.MealKind
import org.bolusai.meals.MealRecord
import org.bolusai.next.alerts.GlucoseAlertData
import org.bolusai.next.alerts.GlucoseAlerts
import org.bolusai.next.alerts.HypoAlertActivity
import org.bolusai.next.alerts.SqliteGlucoseAlertStore
import org.bolusai.next.basal.SqliteBasalLog
import org.bolusai.next.rescue.RescueActivity
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.doses.SqliteDualPlans
import org.bolusai.next.forecast.MealPathSeedIntake
import org.bolusai.next.forecast.MealPathSeedRead
import org.bolusai.next.forecast.SeedIntake
import org.bolusai.next.forecast.SeedRead
import org.bolusai.next.injection.SqliteInjectionSiteLog
import org.bolusai.next.meallog.SqliteMealLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.OutcomeHistoryRead
import org.bolusai.profile.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin

/**
 * ADR 0126: goes through the screens with a synthetic day and leaves a drawing of each in `files/tour`, for the review of
 * the redesign. It asserts that every screen opens; how each looks is judged on the drawings.
 */
@RunWith(AndroidJUnit4::class)
class ScreenTourDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour
    private val at = 1_791_793_800_000L
    private val writer = "test/synthetic"

    private fun mgDl(back: Long): Int {
        val h = (at - back).toDouble() / hour
        return (125 + 34 * sin(h * 1.1) + 22 * cos(h * 0.47)).toInt()
    }

    private fun series(now: Long, window: Long) = GlucoseChartPresentation.Series(now - window, now,
        (window / (5 * minute) downTo 0).map { GlucoseChartPoint(now - it * 5 * minute, mgDl(it * 5 * minute)) }, emptyList(), 0)

    @Before fun synthetic() {
        MainActivity.mealRepositoryFactory = { context ->
            SqliteMealRepository(context, null).also { repository ->
                fun f(text: String) = draftField(text)
                fun save(id: String, kind: MealKind, name: String, c: String, g: String, p: String, fib: String) =
                    repository.save(MealRecord(id, 0, kind, MealContent(f(name), f(c), f(g), f(p), f(fib),
                        basis = org.bolusai.meals.NutritionBasis.TOTAL_GRAMS)))
                save("dish1", MealKind.DISH, "Arroz con pollo", "60", "8", "32", "4")
                save("dish2", MealKind.DISH, "Lentejas", "42", "6", "18", "11")
                save("meal1", MealKind.DRAFT, "Macarrones con tomate", "72", "10", "16", "5")
            }
        }
        MainActivity.profileRepositoryFactory = { context ->
            SqliteClinicalProfileRepository(context, null).also { repository ->
                fun value(text: String) = ProfileValue.Entered(CanonicalDecimal(text))
                val content = ProfileContent(ProfileCatalog.CURRENT_SCHEMA, Setting.Declared(GlucoseUnit.MG_DL),
                    Setting.Declared(ProfileTimeZone("Europe/Madrid")), listOf(
                        ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, value("10")),
                        ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, value("40")),
                        ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, value("110"))))
                    .withLimit(ProfileLimit.ROUND_STEP, value("0.5"))
                    .withLimit(ProfileLimit.MAX_BOLUS, value("12"))
                    .withLimit(ProfileLimit.MAX_CORRECTION, value("5"))
                    .withLimit(ProfileLimit.MAX_IOB, value("0"))
                    .withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, value("0"))
                    .withLimit(ProfileLimit.INSULIN_DIA, value("5"))
                    .withLimit(ProfileLimit.INSULIN_PEAK, value("75"))
                    .withLimit(ProfileLimit.FIBER_FACTOR, value("0")).withLimit(ProfileLimit.FIBER_THRESHOLD, value("0"))
                    .withLimit(ProfileLimit.WARSAW_FACTOR_SIMPLE, value("0.1")).withLimit(ProfileLimit.WARSAW_FACTOR_DUAL, value("0.2"))
                    .withLimit(ProfileLimit.WARSAW_TRIGGER, value("300")).withWarsawStrategy(Setting.Declared(WarsawStrategyCode.NORMAL))
                    .withLimit(ProfileLimit.DUAL_DEFAULT, value("0")).withLimit(ProfileLimit.DUAL_PERCENT_NOW, value("70"))
                    .withLimit(ProfileLimit.DUAL_SECOND_DOSE_AFTER, value("120"))
                    .withInsulinCurve(Setting.Declared(InsulinCurveCode.WALSH))
                check(repository.save(ProfileWrite(0, content, ProfileOrigin.MANUAL, null), at - 1_000, writer) is ProfileSave.Saved)
                val profiles = ClinicalProfiles(repository, ProfileClock { at }, writer, TimeZoneRules { true })
                val state = profiles.readState() as ProfileGateState.Evaluated
                check(profiles.record(profiles.confirmRequest(state, OperationId(UUID.randomUUID().toString())))
                    is ConfirmationOutcome.Recorded)
            }
        }
        MainActivity.doseLedgerFactory = { context ->
            SqliteDoseLedger(context, null).also { log ->
                log.append(DoseEvent.TrackingStarted("t1", at - 30 * day, writer))
                fun dose(id: String, back: Long, units: String) =
                    log.append(DoseEvent.Dose(id, at - back, writer, units, DoseOrigin.USER_NOTE, null))
                // ADR 0128: the dinner of «Cómo fue» keeps the target it was calculated with.
                val request = "codec=bolus-ai-next/candidate-request/v7\nlocal_minute=1260\nprofile.glucose_unit=mg/dL\n" +
                    "profile.target.0-1440=110\n"
                log.append(DoseEvent.Dose("d1", at - 13 * hour, writer, "6.5", DoseOrigin.TEST_CALCULATION,
                    org.bolusai.insulin.CalculationRecord("0".repeat(64), request, "synthetic")))
                dose("d0", day + 2 * hour, "5")
                // ADR 0128: a breakfast whose review the lunch closes. ADR 0129: the last dose is NovoRapid.
                fun meal(id: String, back: Long, units: String) = log.append(DoseEvent.Dose(id, at - back, writer, units,
                    DoseOrigin.TEST_CALCULATION, org.bolusai.insulin.CalculationRecord("0".repeat(64), request, "synthetic")))
                meal("d3", day + 90 * minute, "4"); meal("d4", 22 * hour, "7")
                log.append(DoseEvent.Dose("d2", at - 70 * minute, writer, "4.5", DoseOrigin.USER_NOTE, null,
                    insulin = org.bolusai.insulin.RapidInsulin.NOVORAPID))
            }
        }
        MainActivity.mealLogFactory = { context ->
            SqliteMealLog(context, null).also { log ->
                log.append(MealEvent.TrackingStarted("t1", at - 30 * day, writer))
                fun meal(id: String, back: Long, carbs: String, name: String, dose: String? = null) =
                    log.append(MealEvent.Meal(id, at - back, writer, carbs, "4", "12", "20", name, dose))
                meal("m3", day + 90 * minute, "40", "Desayuno", "d3"); meal("m4", 22 * hour, "70", "Arroz con pollo", "d4")
                meal("m1", 13 * hour, "60", "Lentejas", "d1"); meal("m2", 65 * minute, "45", "Tostada y fruta")
            }
        }
        MainActivity.dualPlanFactory = { context ->
            SqliteDualPlans(context, null).also {
                if (InstrumentationRegistry.getArguments().getString("dual") == "1")
                    it.append(DualPlanEvent.Opened("p1", at - 73 * minute, writer, "d2", "4.5", "2", 120, "6.5"))
            }
        }
        val basal = SqliteBasalLog(instrumentation.targetContext, null).also { log ->
            (1..9).forEach { back ->
                val taken = at - back * day + 11 * hour
                val date = java.time.Instant.ofEpochMilli(taken).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
                log.append(BasalEvent.Dose("b$back", taken, writer, "14", taken, date))
                log.append(BasalEvent.CheckIn("c$back", taken + minute, writer, "${96 + (back * 13) % 44}", taken - 14 * hour, date, "manual"))
            }
        }
        MainActivity.basalLogFactory = { basal }
        val sites = SqliteInjectionSiteLog(instrumentation.targetContext, null).also {
            it.append(SiteEvent("s1", at - 13 * hour, writer, InsulinKind.RAPID, "abd_l_top:1", at - 13 * hour, "d1"))
            it.append(SiteEvent("s2", at - 70 * minute, writer, InsulinKind.RAPID, "abd_l_top:2", at - 70 * minute, "d2"))
        }
        MainActivity.siteLogFactory = { sites }
        MainActivity.dexcomPresentationReader = {
            LatestReadingPresentation.Reading(mgDl(0), at - 2 * minute, 2 * minute, at - 2 * minute,
                ApprovedPermissionSet("adr0023-i2b-2026-10-12", "c".repeat(64)), "ab12cd34",
                InstrumentationRegistry.getArguments().getString("trend") ?: "FLAT")
        }
        MainActivity.dexcomChartReader = { now -> series(now, 3 * hour) }
        MainActivity.glucoseStatsReader = ::series
        // ADR 0128: a dinner that goes well at first and climbs from the third hour on.
        MainActivity.mealReviewReader = { end, window ->
            val eaten = end - window + 7 * minute
            GlucoseChartPresentation.Series(end - window, end, (0..((end - eaten) / minute).toInt() step 5).map { minutes ->
                GlucoseChartPoint(eaten + minutes * minute, when {
                    minutes <= 60 -> 112 + minutes / 4
                    minutes <= 150 -> 127 - (minutes - 60) / 4
                    else -> minOf(105 + (minutes - 150) * 9 / 10, 184)
                })
            }, emptyList(), 0)
        }
        MainActivity.basalNightsReader = ::series
        MainActivity.morningReadingsReader = ::series
        MainActivity.bolusSafetyReader = ::series
        MainActivity.autosensReader = ::series
        MainActivity.isfCheckReader = ::series
        MainActivity.outcomeHistoryReader = { now ->
            OutcomeHistoryRead(series(now, 20 * day), SeedIntake(SeedRead.Loaded(OutcomeSeed("synthetic", "0123456789ab",
                now - 20 * day, now - day, OutcomeContext.entries.flatMap { c -> listOf(30, 60, 90, 120).flatMap { h ->
                    (-15..15).map { SeedBucket(c, h, it * h / 30, 3) } } }), now - day)), MealPathSeedIntake(MealPathSeedRead.None))
        }
        val limits = org.bolusai.next.stats.VolatileStatsRange().also { it.save(org.bolusai.next.stats.StatsRangeValues(70, 180, 250)) }
        MainActivity.statsRangeFactory = { limits }
        MainActivity.dexcomLogReader = { emptyDexcomLog }
        MainActivity.storageReader = { org.bolusai.next.status.StorageUse(mapOf(
            org.bolusai.next.status.StorageKind.GLUCOSE to 13_200_000L, org.bolusai.next.status.StorageKind.INSULIN to 900_000L,
            org.bolusai.next.status.StorageKind.MEALS to 400_000L, org.bolusai.next.status.StorageKind.REST to 4_600_000L), 138_000_000_000L) }
        val stock = org.bolusai.next.supplies.SqliteSupplyStore(instrumentation.targetContext, null).also { log ->
            fun count(id: String, item: org.bolusai.supplies.SupplyItem, left: Int, warn: Int) = log.append(listOf(
                org.bolusai.supplies.SupplyEvent.Count("q$id", at - day, writer, item, left),
                org.bolusai.supplies.SupplyEvent.Threshold("h$id", at - day, writer, item, warn)))
            count("n", org.bolusai.supplies.SupplyItem.NEEDLES, 234, 50); count("s", org.bolusai.supplies.SupplyItem.SENSORS, 1, 2)
            val state = (log.read() as org.bolusai.supplies.SupplyRead.Available).state
            org.bolusai.supplies.SupplyLog(log, { at }, writer).save(state, emptyList(), mapOf(
                org.bolusai.supplies.ExpiryItem.RAPID_PEN_1 to org.bolusai.supplies.ExpiryDeclaration(openedDay = "2026-10-03", lastsDays = 28),
                org.bolusai.supplies.ExpiryItem.GLUCAGON to org.bolusai.supplies.ExpiryDeclaration(expiresDay = "2027-08-31", quantity = 1))) {
                UUID.randomUUID().toString() }
        }
        MainActivity.supplyStoreFactory = { stock }
        val morning = org.bolusai.next.morning.SqliteMorningSummaryStore(instrumentation.targetContext, null).also {
            it.save(org.bolusai.basal.BasalReminderTime.parse("08:00"), org.bolusai.basal.MorningThresholds(
                org.bolusai.basal.MorningEventRule.of(70, 3), org.bolusai.basal.MorningEventRule.of(180, 6)))
        }
        MainActivity.morningStoreFactory = { morning }
        val moves = org.bolusai.next.exercise.SqliteExerciseLog(instrumentation.targetContext, null).also {
            it.append(org.bolusai.exercise.ExerciseEvent.Session("x1", at - 26 * minute, writer, at - 26 * minute, null,
                org.bolusai.exercise.ExerciseIntensity.entries[1]))
        }
        org.bolusai.next.exercise.ExerciseLogs.factory = { moves }
        val trips = org.bolusai.next.basal.SqliteBasalTripStore(instrumentation.targetContext, null).also {
            if (InstrumentationRegistry.getArguments().getString("trip") != null) it.save(org.bolusai.basal.BasalTrip("Europe/Madrid",
                "America/New_York", at + day, at + 9 * day, "14", 22 * 60), at)
        }
        org.bolusai.next.basal.BasalTrips.storeFactory = { trips }
        val high = AlertEpisode("e1", "sustained_high:active", AlertKind.SUSTAINED_HIGH, AlertSeverity.HIGH, AlertStatus.NOTIFIED,
            AlertVariant.HIGH_WAIT_ACTIVE_INSULIN, AlertRoute.FORECAST, null, at - 600_000, at - 600_000, at - 600_000,
            null, null, null, null)
        val notices = SqliteGlucoseAlertStore(instrumentation.targetContext, null).also {
            it.update { GlucoseAlertData(AlertPreferences(true, AlertMode.QUIET, 23 * 60, 7 * 60, 20, 120), listOf(high)) }
        }
        GlucoseAlerts.storeFactory = {
            object : org.bolusai.next.alerts.GlucoseAlertStore by notices { override fun close() = Unit }
        }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.doseLedgerFactory = null
        MainActivity.mealLogFactory = null
        MainActivity.dualPlanFactory = null
        MainActivity.basalLogFactory = null
        MainActivity.siteLogFactory = null
        MainActivity.dexcomPresentationReader = null
        MainActivity.dexcomChartReader = null
        MainActivity.glucoseStatsReader = null
        MainActivity.mealReviewReader = null
        MainActivity.basalNightsReader = null
        MainActivity.morningReadingsReader = null
        MainActivity.bolusSafetyReader = null
        MainActivity.autosensReader = null
        MainActivity.isfCheckReader = null
        MainActivity.outcomeHistoryReader = null
        MainActivity.statsRangeFactory = null
        MainActivity.dexcomLogReader = null
        MainActivity.storageReader = null
        MainActivity.supplyStoreFactory = null
        MainActivity.morningStoreFactory = null
        org.bolusai.next.exercise.ExerciseLogs.factory = null
        org.bolusai.next.basal.BasalTrips.storeFactory = null
        GlucoseAlerts.storeFactory = null
        MainActivity.clock = { System.currentTimeMillis() }
    }

    private lateinit var scenario: ActivityScenario<MainActivity>

    private fun view(activity: MainActivity, tag: String): View? = activity.findViewById<View>(R.id.app_shell).findViewWithTag(tag)

    private fun awaitTag(tag: String) {
        val until = SystemClock.uptimeMillis() + 8_000
        var there = false
        while (!there && SystemClock.uptimeMillis() < until) {
            scenario.onActivity { there = view(it, tag) != null }
            if (!there) SystemClock.sleep(40)
        }
        check(there) { "Missing $tag" }
    }

    private fun click(tag: String) {
        awaitTag(tag)
        scenario.onActivity { check(requireNotNull(view(it, tag)).performClick()) { "No click on $tag" } }
    }

    private fun type(tag: String, value: String) {
        awaitTag(tag)
        scenario.onActivity { (requireNotNull(view(it, tag)) as EditText).setText(value) }
    }

    /** The shell at the size of the window and, under it, what is left of the scrolled content. */
    private fun shot(name: String) {
        SystemClock.sleep(700)
        instrumentation.waitForIdleSync()
        scenario.onActivity { activity ->
            val shell = activity.findViewById<View>(R.id.app_shell)
            val scroll = activity.findViewById<ScrollView>(R.id.screen_scroll)
            val content = activity.findViewById<ViewGroup>(R.id.screen_content)
            scroll.scrollTo(0, 0)
            val extra = maxOf(0, content.height - scroll.height)
            val bitmap = createBitmap(shell.width, shell.height + extra)
            val canvas = Canvas(bitmap)
            canvas.drawColor(activity.getColor(R.color.page_background))
            shell.draw(canvas)
            if (extra > 0) {
                val place = IntArray(2).also(scroll::getLocationInWindow)
                val origin = IntArray(2).also(shell::getLocationInWindow)
                val top = (place[1] - origin[1]).toFloat()
                val left = (place[0] - origin[0]).toFloat()
                canvas.withClip(left, top, shell.width.toFloat(), bitmap.height.toFloat()) {
                    drawColor(activity.getColor(R.color.page_background))
                    translate(left, top)
                    content.draw(this)
                }
            }
            val folder = File(activity.filesDir, "tour").apply { mkdirs() }
            val small = bitmap.scale(bitmap.width / 2, bitmap.height / 2)
            File(folder, "$name.png").outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun via(tab: String, link: String? = null, name: String) {
        click("tab:$tab")
        if (link != null) click("link:$link")
        shot(name)
    }

    @Test fun everyScreenOpensWithASyntheticDay() {
        val only = InstrumentationRegistry.getArguments().getString("only")?.split(',')?.toSet()
        fun wants(name: String) = only == null || name in only
        ActivityScenario.launch(MainActivity::class.java).use { launched ->
            scenario = launched
            SystemClock.sleep(1_500)
            if (wants("home")) via("/", null, "home")
            if (wants("menu")) via("/menu", null, "menu")
            if (wants("companion")) via("/notifications", null, "companion")
            if (wants("scan")) via("/scan", null, "scan")
            mapOf("favorites" to "/favorites", "foods" to "/food-db", "scale" to "/scale", "history" to "/history").forEach { (n, r) ->
                if (wants(n)) via("/", r, n)
            }
            mapOf("stats" to Destination("native/stats"), "morning" to Destination("native/morning"), "bodymap" to Destination("/bodymap"),
                "basal" to Destination("/basal"), "supplies" to Destination("/supplies"), "profile" to Destination("/profile"),
                "status" to Destination("/status"), "manual" to Destination("/manual"), "mfp" to Destination("native/settings"),
                "diagnostics" to Destination("native/diagnostics")).forEach { (n, d) -> if (wants(n)) via("/menu", d.route, n) }
            if (wants("review")) {
                via("/", "/history", "history")
                click("history:review_toggle:m1")
                shot("review")
                click("history:review_toggle:m1")
                click("history:review_toggle:m3")
                shot("review_cut")
                click("history:review_toggle:m3")
                click("history:edit:d2")
                shot("dose_edit")
            }
            if (wants("manual")) {
                mapOf("glucose" to "150", "carbs" to "60", "iob" to "0.5").forEach { (field, value) -> type("emergency:$field", value) }
                shot("manual_total")
                type("emergency:glucose", "62")
                shot("manual_low")
            }
            if (wants("profile")) {
                via("/menu", "/profile", "profile")
                click("profile_modes:sick:on")
                click("profile_modes:alcohol:on")
                shot("profile_on")
            }
            if (wants("foods")) {
                via("/", "/favorites", "favorites")
                click("meal:edit:dish1")
                shot("dish_form")
                via("/", "/food-db", "foods")
                listOf("arroz", "manzana").forEach { word ->
                    type("foods:search", word)
                    awaitTag("foods:list")
                    scenario.onActivity { activity ->
                        val list = view(activity, "foods:list") as ViewGroup
                        check(list.getChildAt(0).performClick())
                    }
                    type("foods:grams", "180")
                    if (word == "arroz") shot("foods_open")
                    click("foods:add")
                }
                shot("foods_plate")
                via("/scan", null, "scan_plate")
                click("product:by_hand")
                shot("product")
            }
            if (wants("mfp")) {
                via("/menu", "native/settings", "mfp")
                click("mfp:toggle")
                shot("mfp_on")
            }
            if (wants("settings")) {
                via("/menu", "/settings", "settings")
                click("settings:CALCULATION")
                click("insulin_in_use:form:toggle")
                click("profile:pre_bolus:toggle")
                shot("pre_bolus_empty")
                click("profile:pre_bolus:propose")
                shot("insulin_in_use")
                click("profile:pre_bolus:toggle")
                click("insulin_in_use:form:toggle")
                listOf("CALCULATION", "ALERTS", "DEXCOM", "NIGHTSCOUT", "VISION", "ANALYSIS", "DATA", "APPEARANCE").forEach {
                    click("settings:$it"); shot("settings_${it.lowercase()}")
                }
            }
            if (wants("bolus")) {
                via("/bolus", null, "bolus")
                click("test_calc:carbs:manual")
                type("test_calc:carbs", "60")
                click("test_calc:run")
                shot("result")
                click("test_calc:change")
                click("link:/favorites")
                awaitTag("meal:select:dish1")
                click("meal:select:dish1")
                awaitTag("selection:name")
                shot("bolus_meal")
                click("test_calc:dual:on")
                click("test_calc:run")
                shot("result_dual")
            }
        }
    }

    /** The full screen of a low glucose and the form of the rescue, which are screens of their own. */
    @Test fun theScreensOverTheLockScreen() {
        val only = InstrumentationRegistry.getArguments().getString("only")?.split(',')?.toSet()
        if (only != null && "hypo" !in only) return
        val context = instrumentation.targetContext
        fun picture(name: String, page: View) {
            val bitmap = createBitmap(page.width, page.height)
            page.draw(Canvas(bitmap))
            val folder = File(context.filesDir, "tour").apply { mkdirs() }
            val small = bitmap.scale(bitmap.width / 2, bitmap.height / 2)
            File(folder, "$name.png").outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        ActivityScenario.launch<HypoAlertActivity>(HypoAlertActivity.intent(context, "e1", "🚨 Riesgo de hipoglucemia",
            "Comprueba la lectura y sigue tu pauta de rescate con hidratos de acción rápida.")).use { hypo ->
            SystemClock.sleep(800)
            hypo.onActivity { picture("hypo", it.window.decorView) }
        }
        ActivityScenario.launch<RescueActivity>(RescueActivity.intent(context, null)).use { rescue ->
            SystemClock.sleep(500)
            rescue.onActivity {
                picture("rescue", it.window.decorView)
                it.window.decorView.findViewWithTag<View>("rescue:save").performClick()
            }
            SystemClock.sleep(500)
            rescue.onActivity { picture("rescue_saved", it.window.decorView) }
        }
    }

    private class Destination(val route: String)
}
