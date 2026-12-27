package org.bolusai.next

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import org.bolusai.next.backup.AutoBackups
import org.bolusai.next.backup.LocalBackups
import org.bolusai.next.ui.LocalBackupModel
import org.bolusai.next.ui.LocalBackupOperations
import org.bolusai.next.ui.LocalBackupScreen
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import org.bolusai.meals.MealDrafts
import org.bolusai.meals.MealIds
import org.bolusai.meals.MealKind
import org.bolusai.meals.ReviewMealSelection
import org.bolusai.next.ui.MealSelectionScreen
import org.bolusai.next.ui.BolusLayout
import org.bolusai.next.application.ReadOverview
import org.bolusai.next.application.UnavailableOverview
import org.bolusai.next.glucose.PendingDexcomSource
import org.bolusai.next.glucose.ReadLocalGlucoseStatus
import org.bolusai.next.navigation.AppNavigation
import org.bolusai.next.navigation.Destination
import org.bolusai.next.ui.BlockingDetails
import org.bolusai.next.ui.BlockingView
import org.bolusai.next.ui.DexcomLogBlock
import org.bolusai.next.ui.DexcomLogModel
import org.bolusai.next.ui.DexcomLogView
import org.bolusai.next.glucose.dexcom.DexcomReceiverStatus
import org.bolusai.next.glucose.dexcom.DexcomScreenRead
import org.bolusai.next.glucose.dexcom.readDexcomScreen
import org.bolusai.next.glucose.dexcom.storage.readDexcomObservationLog
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.glucose.dexcom.storage.DexcomStorageGuard
import org.bolusai.next.ui.GlucoseChartBlock
import org.bolusai.next.ui.ActivityLaneBlock
import org.bolusai.next.ui.ActivityLaneData
import org.bolusai.engine.forecast.CandidateActivityLane
import org.bolusai.engine.forecast.HypotheticalActivity
import org.bolusai.next.ui.WhatIfText
import org.bolusai.engine.forecast.GlucoseOutcomes
import org.bolusai.engine.forecast.GlucoseTrend
import org.bolusai.next.forecast.OutcomeSeeds
import org.bolusai.next.forecast.SeedIntake
import org.bolusai.next.forecast.UnavailableOutcomeSeedStore
import org.bolusai.next.ui.ForecastBandBlock
import org.bolusai.next.ui.ForecastBandData
import org.bolusai.next.ui.ForecastBenchBlock
import org.bolusai.next.ui.GlucoseOutcomeModel
import org.bolusai.next.ui.OutcomeHistoryRead
import org.bolusai.next.ui.OutcomeInputs
import org.bolusai.dexcomg7.ObservationSummaryRead
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.AutosensInputs
import org.bolusai.next.ui.DexcomReadingBlock
import org.bolusai.next.ui.DexcomReadingModel
import org.bolusai.next.ui.TestCalculationModel
import org.bolusai.next.ui.FoodCatalogModel
import org.bolusai.next.ui.FoodCatalogScreen
import org.bolusai.next.ui.TestCalculationScreen
import org.bolusai.next.ui.ScreenRenderer
import org.bolusai.next.ui.SettingsSection
import org.bolusai.next.ui.MealDraftModel
import org.bolusai.next.ui.MealDraftScreen
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.ui.title
import org.bolusai.next.ui.ClinicalProfileModel
import org.bolusai.next.ui.ClinicalProfileScreen
import org.bolusai.next.profile.AndroidOperationIds
import org.bolusai.next.profile.AndroidTimeZoneRules
import org.bolusai.next.profile.ClosableProfileRepository
import org.bolusai.next.profile.ProfileStorageGuard
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.profile.ClinicalProfiles
import org.bolusai.profile.OperationIds
import org.bolusai.profile.ProfileClock
import org.bolusai.profile.TimeZoneRules
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.insulin.AppendOutcome
import org.bolusai.insulin.DoseClock
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseOrigin
import org.bolusai.next.application.CalculationAudit
import org.bolusai.next.application.MealCoverage
import org.bolusai.next.application.MealCoverageState
import org.bolusai.next.ui.GivenDose
import org.bolusai.next.ui.MealCoverageText
import org.bolusai.basal.BasalClock
import org.bolusai.basal.BasalDoseLog
import org.bolusai.basal.BasalAppendOutcome
import org.bolusai.dexcomg7.PresentGlucoseChart
import org.bolusai.next.basal.BasalStorageGuard
import org.bolusai.next.basal.ClosableBasalLog
import org.bolusai.next.basal.SqliteBasalLog
import org.bolusai.next.basal.UnavailableBasalLog
import org.bolusai.next.ui.BasalChange
import org.bolusai.next.ui.BasalEditing
import org.bolusai.next.ui.BasalModel
import org.bolusai.next.ui.BasalPart
import org.bolusai.next.ui.BasalScreen
import org.bolusai.next.ui.BasalText
import org.bolusai.next.doses.ClosableDoseLedger
import org.bolusai.next.doses.DoseStorageGuard
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.doses.UnavailableDoseLedger
import org.bolusai.next.ui.DoseHistoryModel
import org.bolusai.next.ui.DoseNotesScreen
import org.bolusai.next.ui.DoseRegisterScreen
import org.bolusai.next.ui.FormKit
import org.bolusai.next.ui.CobDiagnosticText
import org.bolusai.next.ui.DoseHistoryText
import org.bolusai.next.ui.HistoryChange
import org.bolusai.next.ui.HistoryEditing
import org.bolusai.next.ui.HistoryKind
import org.bolusai.next.ui.HistoryModel
import org.bolusai.next.ui.HistoryPeriod
import org.bolusai.next.ui.HistoryScreen
import org.bolusai.next.ui.HistoryText
import org.bolusai.next.ui.HomeSummary
import org.bolusai.next.ui.HomeSummaryText
import org.bolusai.next.ui.MealLogModel
import org.bolusai.next.ui.DualPlanModel
import org.bolusai.next.ui.DualText
import org.bolusai.next.ui.SecondDoseScreen
import org.bolusai.next.application.BolusDelivery
import org.bolusai.next.application.DualDelivery
import org.bolusai.next.doses.ClosableDualPlans
import org.bolusai.next.doses.DualPlanStorageGuard
import org.bolusai.next.doses.DualReminder
import org.bolusai.next.doses.SqliteDualPlans
import org.bolusai.next.doses.UnavailableDualPlans
import org.bolusai.insulin.DualPlanEvent
import org.bolusai.insulin.DualPlanOutcome
import org.bolusai.next.ui.MealNotesScreen
import org.bolusai.next.ui.TestCalculationText
import org.bolusai.next.ui.MealLogText
import org.bolusai.next.application.MealActivity
import org.bolusai.next.meallog.ClosableMealLog
import org.bolusai.next.meallog.MealLogStorageGuard
import org.bolusai.next.meallog.SqliteMealLog
import org.bolusai.next.meallog.UnavailableMealLog
import org.bolusai.meallog.MealAppendOutcome
import org.bolusai.meallog.MealClock
import org.bolusai.meallog.MealHistoryLog
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import org.bolusai.mfp.MfpDate
import org.bolusai.mfp.MfpDiaryReader
import org.bolusai.mfp.MfpMeal
import org.bolusai.next.application.ImportMfpMeal
import org.bolusai.next.mfp.MfpExitWatchService
import org.bolusai.next.mfp.MfpHosts
import org.bolusai.next.mfp.MfpLinkGuard
import org.bolusai.next.mfp.MfpLinkSwitch
import org.bolusai.next.mfp.MfpReviewNotifier
import org.bolusai.next.mfp.MfpWebSession
import org.bolusai.next.mfp.StoredMfpLinkSwitch
import org.bolusai.next.mfp.VolatileMfpLinkSwitch
import org.bolusai.next.ui.MfpLinkModel
import org.bolusai.next.ui.MfpLinkScreen
import org.bolusai.next.ui.MfpLinkText
import org.bolusai.injection.InjectionSiteLog
import org.bolusai.injection.InjectionSites
import org.bolusai.injection.InsulinKind
import org.bolusai.injection.SiteClock
import org.bolusai.next.basal.BasalReminder
import org.bolusai.next.basal.BasalReminderGuard
import org.bolusai.next.basal.BasalReminderStore
import org.bolusai.next.basal.SqliteBasalReminderStore
import org.bolusai.next.basal.UnavailableBasalReminderStore
import org.bolusai.next.morning.MorningNightWindow
import org.bolusai.next.morning.MorningSummaryGuard
import org.bolusai.next.morning.MorningSummaryNotices
import org.bolusai.next.morning.MorningSummaryReader
import org.bolusai.next.morning.MorningSummaryStore
import org.bolusai.next.morning.SqliteMorningSummaryStore
import org.bolusai.next.morning.UnavailableMorningSummaryStore
import org.bolusai.next.morning.MorningSummaryRead
import org.bolusai.next.ui.MorningSummaryChange
import org.bolusai.next.ui.MorningSummaryForm
import org.bolusai.basal.MorningThresholds
import org.bolusai.next.ui.MorningSummaryModel
import org.bolusai.next.ui.MorningSummaryScreen
import org.bolusai.next.ui.MorningSummaryText
import org.bolusai.next.injection.ClosableSiteLog
import org.bolusai.next.injection.InjectionSiteStorageGuard
import org.bolusai.next.injection.SqliteInjectionSiteLog
import org.bolusai.next.injection.UnavailableSiteLog
import org.bolusai.next.supplies.ClosableSupplyStore
import org.bolusai.next.supplies.SqliteSupplyStore
import org.bolusai.next.supplies.SupplyNotifier
import org.bolusai.next.supplies.SupplyStorageGuard
import org.bolusai.next.supplies.UnavailableSupplyStore
import org.bolusai.next.ui.BodyMapScreen
import org.bolusai.next.ui.AfterDose
import org.bolusai.next.ui.InjectionSiteModel
import org.bolusai.next.ui.PressFeedback
import org.bolusai.next.ui.ReminderCard
import org.bolusai.next.ui.ReminderChange
import org.bolusai.next.ui.ReminderModel
import org.bolusai.next.ui.ReminderText
import org.bolusai.next.ui.SiteText
import org.bolusai.next.ui.SitePicker
import org.bolusai.next.ui.SuppliesScreen
import org.bolusai.next.ui.AppearanceScreen
import org.bolusai.next.ui.ThemeChoice
import org.bolusai.next.ui.ThemePreference
import org.bolusai.next.ui.SupplyModel
import org.bolusai.supplies.SupplyAppendOutcome
import org.bolusai.supplies.SupplyClock
import org.bolusai.supplies.SupplyItem
import org.bolusai.supplies.SupplyLog
import org.bolusai.next.status.AndroidClockText
import org.bolusai.next.status.AndroidStatusProviders
import org.bolusai.next.status.DexcomStatusSource
import org.bolusai.next.status.DiagnosticExportFile
import org.bolusai.next.status.TechnicalLog
import org.bolusai.next.ui.LocalStatusModel
import org.bolusai.next.ui.LocalStatusScreen
import org.bolusai.next.ui.LocalStatusText
import org.bolusai.status.ClearTechnicalLog
import org.bolusai.status.ReadLocalStatus
import org.bolusai.status.StatusProvider
import java.util.UUID

class MainActivity : ComponentActivity() {
    private lateinit var navigation: AppNavigation
    private lateinit var renderer: ScreenRenderer
    private lateinit var meals: MealDraftModel
    private lateinit var profile: ClinicalProfileModel
    private val scrollPositions = mutableMapOf<String, Int>()
    private var pausedPosition: Pair<Destination, Int>? = null
    /**
     * Until when (uptime) a meal just used in Bolo keeps «Calcular bolo» in view: Bolo repaints a few times while the
     * meal, the Dexcom reading and the ledger are read, and each repaint can fold or unfold a row above the button.
     * A touch of the user ends it. Technical display time, not clinical.
     */
    private var focusCalculationUntil = 0L
    /** ADR 0126: the open section of Ajustes, or null while it shows the grid of its sections. */
    private var settingsSection: SettingsSection? = null
    /** ADR 0058: the theme being edited in Ajustes → Apariencia before «Guardar»; null shows the saved one. */
    private var themeDraft: ThemeChoice? = null
    /** ADR 0132: the choices being edited in Ajustes → Bloqueo before «Guardar»; null shows the saved ones. */
    private var lockScreenDraft: org.bolusai.next.lockscreen.LockScreenChoice? = null
    /** ADR 0059: «Comprobar ISF» of Ajustes → Análisis; the result lives while the activity does. */
    private val isfCheck = org.bolusai.next.ui.IsfCheckState()
    /** ADR 0073: «Sugerencias de ISF» below it; the outcome of the last action lives while the activity does. */
    private val isfSuggestions = org.bolusai.next.ui.IsfSuggestionState()
    /** ADR 0074: the «Autosens» card of Ajustes → Análisis; its last «Calcular ahora» lives while the activity does. */
    private val autosensCheck = org.bolusai.next.ui.AutosensCheckState()
    /** Technical block of the profile screen; deliberately not saved, so it opens folded after recreation (ADR 0016, A3). */
    private var profileDetailsOpen = false
    /**
     * «Detalles del bloqueo» of Bolo and Diagnóstico stays open while the same destination repaints, for example when a
     * profile read finishes, and folds on another destination and after recreation, because it is not saved (B7).
     */
    private var blockingDetailsOpen = false
    private var blockingDetailsDestination: Destination? = null
    private lateinit var dexcomLog: DexcomLogModel
    /** Folded Dexcom log block of Diagnóstico; not saved, folds on another destination and after recreation (F3). */
    private var dexcomLogOpen = false
    private lateinit var dexcomReading: DexcomReadingModel
    /** ADR 0057: every stored reading and the seed, for the band of Inicio and Predicción and the bench of Diagnóstico. */
    private lateinit var outcomes: GlucoseOutcomeModel
    private val dexcomRefreshHandler = android.os.Handler(android.os.Looper.getMainLooper())
    /**
     * While Inicio or Basal stays open the reading is re-read, so a new one appears and an old one stops being shown
     * as current. Bolo has its own tick, [bolusTicker] (ADR 0084). Basal (ADR 0046) skips a tick while a field of its
     * form has the focus, so a repaint never takes the keyboard away; the next tick catches up.
     */
    private val dexcomRefresh = object : Runnable {
        override fun run() {
            refreshDexcomIfShown()
            dexcomRefreshHandler.postDelayed(this, DexcomReadingModel.REFRESH_INTERVAL_MS)
        }
    }

    /** One tick of [dexcomRefresh]; returns whether a re-read was started. Internal for the device test of ADR 0046. */
    internal fun refreshDexcomIfShown(): Boolean {
        val refreshes = navigation.current == Destination.HOME ||
            (navigation.current == Destination.BASAL && !typingInForm())
        if (refreshes) dexcomReading.refresh()
        return refreshes
    }

    private fun typingInForm(): Boolean = currentFocus is android.widget.EditText

    /** Between onResume and onPause; Bolo's tick runs only then (ADR 0084). */
    private var resumed = false

    /**
     * ADR 0084: while Bolo is in view and the activity is resumed, Bolo repaints by itself, so the age of the glucose
     * moves and a result whose reading or typed glucose expired stops being shown as current. Started by [render] on
     * Bolo, stopped by [render] anywhere else, by onPause and by onDestroy; at most one tick is ever pending.
     */
    private val bolusTicker = org.bolusai.next.ui.ScreenTicker(
        org.bolusai.next.ui.HandlerTickScheduler(dexcomRefreshHandler), org.bolusai.next.ui.BolusRefresh.INTERVAL_MS,
    ) { tickBolus() }

    private val bolusRefresh by lazy {
        org.bolusai.next.ui.BolusRefresh(testCalculation, { clock() }, ::bolusDependencies, ::typingInForm,
            reread = { dexcomReading.refresh() },
            recalculate = { calculateBolus(recalculated = true) },
            repaint = { rememberScroll(); render() })
    }

    /** One tick of Bolo; null when Bolo is no longer in view. Internal so a device test can fire it (ADR 0084). */
    internal fun tickBolus(): org.bolusai.next.ui.BolusRefresh.Tick? {
        if (navigation.current != Destination.BOLUS || !resumed) {
            bolusTicker.stop()
            return null
        }
        return bolusRefresh.tick()
    }
    private lateinit var testCalculation: TestCalculationModel
    private lateinit var emergency: org.bolusai.next.ui.EmergencyModel
    /** ADR 0068: the amounts typed in «¿Y si…?» of Predicción; in memory only and reset on leaving the screen. */
    private lateinit var foods: FoodCatalogModel
    private var foodsScreen: FoodCatalogScreen? = null
    private lateinit var plate: org.bolusai.next.ui.PlateModel
    private lateinit var doseHistory: DoseHistoryModel
    private lateinit var mealLog: MealLogModel
    /** ADR 0115: the local exercise log and its form; typing is reset on leaving the screen. */
    private lateinit var exercise: org.bolusai.next.ui.ExerciseModel
    /** ADR 0046: the local basal log, its forms and page; forms reset on leaving Basal. */
    private lateinit var basal: BasalModel
    private lateinit var alerts: org.bolusai.next.ui.GlucoseAlertModel
    private var alertNoticesAsked = false
    private lateinit var dualPlans: DualPlanModel
    /** ADR 0050: the injection sites, the choice of each dose form and of the body map. */
    private lateinit var sites: InjectionSiteModel
    /** Folded rows of the site pickers; not saved. */
    private val siteFolds = mutableMapOf<String, Boolean>()
    /** ADR 0108: where the form of Bolo was when its result opened over it. */
    private var bolusFormScroll = 0
    /** ADR 0052: the stock of supplies and its form. */
    private lateinit var supplies: SupplyModel
    /** ADR 0060: «Estadísticas»: the period, the readings read for it and the form of the limits; reset on leaving. */
    private lateinit var glucoseStats: org.bolusai.next.ui.GlucoseStatsModel
    /** ADR 0128: the limits of «Cómo fue» and their form. */
    private lateinit var reviewLimits: org.bolusai.next.ui.ReviewLimitsModel
    private lateinit var insulinInUse: org.bolusai.next.ui.InsulinInUseModel
    /** ADR 0051: the basal reminder and its form. */
    private lateinit var reminder: ReminderModel
    /** ADR 0124: the trip of «Voy a viajar» and its form. */
    private lateinit var trip: org.bolusai.next.ui.BasalTripModel
    /** ADR 0079: the sick and alcohol modes, switched in Bolo and shown in Inicio. */
    private lateinit var modes: org.bolusai.next.ui.TemporaryModeModel
    /** ADR 0061: the summary of the night and the form of its notice. */
    private lateinit var morning: MorningSummaryModel
    private lateinit var mfp: MfpLinkModel
    /** Internal so a device test can hand it a synthetic photo; the system picker and the camera cannot be driven. */
    internal lateinit var photo: org.bolusai.next.ui.PhotoEstimateModel
    /** ADR 0117: «Código de barras». Internal so a device test can hand it a frame. */
    internal lateinit var products: org.bolusai.next.ui.ProductScanModel
    /** ADR 0092: the switches, the outbox and the forms of the external writes. */
    private lateinit var externalSync: org.bolusai.next.ui.ExternalSyncModel
    private lateinit var scale: org.bolusai.next.ui.ScaleModel
    /** The scale screen on display, repainted in place as weights arrive (ADR 0075); null on any other screen. */
    private var scaleScreen: org.bolusai.next.ui.ScaleScreen? = null

    /** ADR 0062: the system photo picker; it needs no permission and no content provider of the app (ADR 0017). */
    private val pickPhoto = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri -> if (uri != null) photo.prepare { org.bolusai.next.mealphoto.PlatePhotos.prepare(contentResolver, uri) } }

    /** ADR 0094: the camera of Escanear; the photo is taken into memory and never written to storage. */
    private val plateCameraLazy = lazy { org.bolusai.next.mealphoto.PlateCamera(this) }
    private val plateCamera by plateCameraLazy
    /** Historial (ADR 0036, 0045): page, unfolded calculations, period and edit form; reset on leaving the screen. */
    private lateinit var history: HistoryModel
    /**
     * ADR 0032: the MyFitnessPal session exists only while the link is on and its screen is open. It is built by an
     * explicit action of the user and destroyed on leaving the screen, on switching the link off and with the activity.
     */
    private var mfpSession: MfpWebSession? = null
    private var mfpSignedOut = false
    /** ADR 0035: Android shows its permission dialog once; after that the button opens the notification settings. */
    private var mfpNoticesAsked = false
    /** ADR 0065: «Estado», its export and the clearing of the technical log. */
    private lateinit var status: LocalStatusModel
    /** ADR 0065: the system's document picker; Next writes only the document the user creates there. */
    private val exportDocument = registerForActivityResult(ActivityResultContracts.CreateDocument(DiagnosticExportFile.MIME)) { uri ->
        if (uri != null) status.export { text -> DiagnosticExportFile.write(applicationContext, uri, text) }
    }
    private val overview = ReadOverview(ReadLocalGlucoseStatus(PendingDexcomSource))
    /** ADR 0070: the local backup of Ajustes → Datos. The files are chosen by the user through the system picker. */
    private lateinit var backup: LocalBackupModel
    private val backupExport = registerForActivityResult(ActivityResultContracts.CreateDocument(BACKUP_MIME)) { uri ->
        if (uri != null) {
            backup.export({ contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("backup.no_stream") }, clock())
        }
    }
    private val backupChoose = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) backup.choose { contentResolver.openInputStream(uri) ?: throw java.io.IOException("backup.no_stream") }
    }
    /** ADR 0116: the document of the automatic copy, created once in the same picker. */
    private val autoBackupChoose = registerForActivityResult(ActivityResultContracts.CreateDocument(BACKUP_MIME)) { uri ->
        if (uri != null) AutoBackups.choose(applicationContext, uri.toString())
    }
    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = goBack()
    }

    /** ADR 0058: «Claro» or «Oscuro» chosen in Ajustes replaces the night bits of the system configuration. */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        ThemePreference.override(newBase.resources.configuration, ThemePreference.read(newBase))
            ?.let(::applyOverrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // ADR 0070: a restore a dead process left halfway is finished or undone before any store is opened.
        LocalBackups.recoverApp(applicationContext)
        navigation = AppNavigation(savedInstanceState?.getStringArrayList("routes").orEmpty())
        settingsSection = SettingsSection.entries.find { it.name == savedInstanceState?.getString("settings") }
        savedInstanceState?.getBundle("scrolls")?.let { bundle ->
            bundle.keySet().forEach { scrollPositions[it] = bundle.getInt(it) }
        }
        setContentView(R.layout.activity_main)
        val restoredEditor = savedInstanceState?.getBundle("mealEditor")
        meals = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val repository = mealRepositoryFactory?.invoke(applicationContext)
                    ?: SqliteMealRepository(applicationContext)
                return MealDraftModel(MealDrafts(repository, MealIds { UUID.randomUUID().toString() }),
                    repository, restoredEditor, ReviewMealSelection(repository)) as T
            }
        })[MealDraftModel::class.java]
        val restoredProfile = savedInstanceState?.getBundle("clinicalProfile")
        profile = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val repository = profileRepository(applicationContext)
                val clock = profileClock ?: ProfileClock { System.currentTimeMillis() }
                val zones = profileTimeZoneRules ?: AndroidTimeZoneRules
                return ClinicalProfileModel(ClinicalProfiles(repository, clock, writer(), zones),
                    repository, restoredProfile, profileOperationIds ?: AndroidOperationIds) as T
            }
        })[ClinicalProfileModel::class.java]
        dexcomLog = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val reader = dexcomLogReader ?: { readDexcomObservationLog(applicationContext) }
                return DexcomLogModel(reader) as T
            }
        })[DexcomLogModel::class.java]
        dexcomLog.changed = { if (navigation.current == Destination.DIAGNOSTICS) { rememberScroll(); render() } }
        dexcomReading = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                // An injected presentation never reads the log: its chart is the injected one or the denial itself.
                val reader: (Long, Long) -> DexcomScreenRead = dexcomPresentationReader?.let { latest ->
                    { now, _ ->
                        DexcomScreenRead(latest(now), dexcomChartReader?.invoke(now) ?: GlucoseChartPresentation.Unavailable(
                            NoReadingCause.LOG_UNREADABLE, DexcomStorageGuard.REAL_DATABASE_DENIED))
                    }
                } ?: { now, window -> readDexcomScreen(applicationContext, now, windowMs = window) }
                return DexcomReadingModel(reader, clock) as T
            }
        })[DexcomReadingModel::class.java]
        // A reading that lands while a Basal field is being typed in waits for the next tick (ADR 0046).
        dexcomReading.changed = {
            if (showsDexcomReading(navigation.current) && !(navigation.current == Destination.BASAL && typingInForm())) {
                rememberScroll(); render()
            }
        }
        outcomes = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                // As above: with an injected presentation the log is never read, and neither is the app's own seed.
                val reader: (Long) -> OutcomeHistoryRead = outcomeHistoryReader ?: if (dexcomPresentationReader != null) {
                    { _ ->
                        OutcomeHistoryRead(GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE,
                            DexcomStorageGuard.REAL_DATABASE_DENIED), SeedIntake(UnavailableOutcomeSeedStore.read()),
                            org.bolusai.next.forecast.MealPathSeedIntake(org.bolusai.next.forecast.UnavailableMealPathSeedStore.read()))
                    }
                } else {
                    // The whole log: a window that starts at the epoch.
                    { now -> OutcomeHistoryRead(readDexcomScreen(applicationContext, now, windowMs = now).chart,
                        OutcomeSeeds.intake(applicationContext, now),
                        org.bolusai.next.forecast.MealPathSeeds.intake(applicationContext, now)) }
                }
                return GlucoseOutcomeModel(reader, clock) as T
            }
        })[GlucoseOutcomeModel::class.java]
        outcomes.changed = { if (showsOutcomes(navigation.current)) { rememberScroll(); render() } }
        testCalculation = ViewModelProvider(this)[TestCalculationModel::class.java]
        emergency = ViewModelProvider(this)[org.bolusai.next.ui.EmergencyModel::class.java]
        history = ViewModelProvider(this)[HistoryModel::class.java]
        foods = ViewModelProvider(this)[FoodCatalogModel::class.java]
        plate = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                org.bolusai.next.ui.PlateModel(plateStore(applicationContext), clock, plateIds) as T
        })[org.bolusai.next.ui.PlateModel::class.java]
        doseHistory = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val ledger = doseLedger(applicationContext)
                return DoseHistoryModel(ledger, DoseHistoryLog(ledger, DoseClock { clock() }, writer())) {
                    org.bolusai.next.missedbolus.MissedBolusNotices.check(applicationContext)
                    // ADR 0092: a pass of the external writes after every read, which follows every append.
                    org.bolusai.next.externalsync.ExternalSync.schedule(applicationContext)
                } as T
            }
        })[DoseHistoryModel::class.java]
        mealLog = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val store = mealLogStore(applicationContext)
                return MealLogModel(store, MealHistoryLog(store, MealClock { clock() }, writer())) {
                    org.bolusai.next.missedbolus.MissedBolusNotices.check(applicationContext)
                    // ADR 0113: a rescue corrected or voided in Historial moves or withdraws its reminder.
                    org.bolusai.next.rescue.HypoRescueNotices.check(applicationContext)
                    org.bolusai.next.externalsync.ExternalSync.schedule(applicationContext)
                } as T
            }
        })[MealLogModel::class.java]
        exercise = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val store = org.bolusai.next.exercise.ExerciseLogs.open(applicationContext)
                return org.bolusai.next.ui.ExerciseModel(store, org.bolusai.exercise.ExerciseHistory(store, { clock() }, writer())) {
                    org.bolusai.next.exercise.ExerciseLogs.eventIds()
                } as T
            }
        })[org.bolusai.next.ui.ExerciseModel::class.java]
        exercise.stored = {
            org.bolusai.next.alerts.GlucoseAlerts.check(applicationContext) {
                runOnUiThread {
                    if (!isFinishing && navigation.current == Destination.COMPANION) { alerts.load(); rememberScroll(); render() }
                }
            }
        }
        basal = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                // ADR 0092: every append of the Basal screen asks for a pass of the external writes.
                val store = org.bolusai.next.externalsync.SchedulingBasalLog(basalLog(applicationContext), applicationContext)
                return BasalModel(store, BasalDoseLog(store, BasalClock { clock() }, writer())) as T
            }
        })[BasalModel::class.java]
        sites = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val store = siteLog(applicationContext)
                return InjectionSiteModel(store, InjectionSiteLog(store, SiteClock { clock() }, writer())) as T
            }
        })[InjectionSiteModel::class.java]
        supplies = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val store = supplyStore(applicationContext)
                return SupplyModel(store, SupplyLog(store, SupplyClock { clock() }, writer())) as T
            }
        })[SupplyModel::class.java]
        reminder = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ReminderModel(reminderStore(applicationContext)) as T
        })[ReminderModel::class.java]
        trip = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                org.bolusai.next.ui.BasalTripModel(org.bolusai.next.basal.BasalTrips.store(applicationContext)) as T
        })[org.bolusai.next.ui.BasalTripModel::class.java]
        modes = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                org.bolusai.next.ui.TemporaryModeModel(temporaryModeStore(applicationContext)) as T
        })[org.bolusai.next.ui.TemporaryModeModel::class.java]
        morning = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                MorningSummaryModel(morningStore(applicationContext)) as T
        })[MorningSummaryModel::class.java]
        alerts =ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                org.bolusai.next.ui.GlucoseAlertModel(org.bolusai.next.alerts.GlucoseAlerts.service(applicationContext),
                    org.bolusai.next.alerts.GlucoseAlerts.fullScreenSwitch(applicationContext),
                    org.bolusai.next.exercise.ExerciseLowAlert.switch(applicationContext)) as T
        })[org.bolusai.next.ui.GlucoseAlertModel::class.java]
        dualPlans = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                DualPlanModel(dualPlanStore(applicationContext)) as T
        })[DualPlanModel::class.java]
        mfp = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                MfpLinkModel(mfpSwitch(applicationContext), clock,
                    java.time.Instant.ofEpochMilli(clock()).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString(),
                    noteRead = { ok, code, at ->
                        TechnicalLog.record(applicationContext, org.bolusai.status.DiagnosticSources.MFP_LINK,
                            if (ok) org.bolusai.status.DiagnosticOutcome.OK else org.bolusai.status.DiagnosticOutcome.FAILED, code, at)
                    }) as T
        })[MfpLinkModel::class.java]
        mfp.changed = { if (navigation.current == Destination.MOBILE_SETTINGS) { rememberScroll(); render() } }
        status =ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val app = applicationContext
                val providers = statusProvidersFactory?.invoke(app) ?: AndroidStatusProviders.all(app, AndroidClockText,
                    DexcomStatusSource.of(app, dexcomLogReader, AndroidClockText))
                return LocalStatusModel({ ReadLocalStatus(providers, clock).read() },
                    { TechnicalLog.open(app).use { it.read() } },
                    { TechnicalLog.open(app).use { ClearTechnicalLog(it, clock).run() } }, AndroidClockText) as T
            }
        })[LocalStatusModel::class.java]
        status.changed = { if (navigation.current == Destination.STATUS) { rememberScroll(); render() } }
        backup = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                LocalBackupModel(localBackupFactory?.invoke(applicationContext) ?: LocalBackups.forApp(applicationContext)) as T
        })[LocalBackupModel::class.java]
        backup.changed = {
            runOnUiThread {
                if (!isFinishing && navigation.current == Destination.SETTINGS && settingsSection == SettingsSection.DATA) {
                    rememberScroll(); render()
                }
            }
        }
        backup.restored = { runOnUiThread(::restartAfterRestore) }
        AutoBackups.changed = backup.changed
        glucoseStats = org.bolusai.next.ui.GlucoseStatsModel(statsRangeStore(applicationContext))
        reviewLimits = org.bolusai.next.ui.ReviewLimitsModel(reviewLimitsStore(applicationContext))
        insulinInUse = org.bolusai.next.ui.InsulinInUseModel(rapidInsulinStore(applicationContext))
        photo = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                org.bolusai.next.ui.PhotoEstimateModel(photoSettingsStore(applicationContext), photoTransport(), clock,
                    { UUID.randomUUID().toString() }) as T
        })[org.bolusai.next.ui.PhotoEstimateModel::class.java]
        products = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                org.bolusai.next.ui.ProductScanModel(productStore(applicationContext), productTransport(applicationContext), clock,
                    { UUID.randomUUID().toString() }) as T
        })[org.bolusai.next.ui.ProductScanModel::class.java]
        products.changed = { if (navigation.current == Destination.SCAN) { rememberScroll(); render() } }
        photo.changed = { if (navigation.current == Destination.SCAN) { rememberScroll(); render() } }
        externalSync = ViewModelProvider(this)[org.bolusai.next.ui.ExternalSyncModel::class.java]
        externalSync.changed = {
            runOnUiThread {
                if (!isFinishing && showsExternalSync()) { rememberScroll(); render() }
            }
        }
        org.bolusai.next.externalsync.ExternalSync.afterPass = { externalSync.load(applicationContext) }
        scale = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                org.bolusai.next.ui.ScaleModel(scaleRadioFactory?.invoke(applicationContext)
                    ?: org.bolusai.next.scale.AndroidProzisRadio(applicationContext),
                    android.os.SystemClock::elapsedRealtime) as T
        })[org.bolusai.next.ui.ScaleModel::class.java]
        var scalePhase = scale.state.phase
        scale.changed = {
            val phase = scale.state.phase
            // Escanear shows whether the weight will go with the photo, so it is rebuilt when the scale comes or goes;
            // a weight alone only repaints the scale's own lines.
            if (phase != scalePhase && navigation.current in listOf(Destination.SCAN, Destination.FOODS)) { rememberScroll(); render() }
            else { scaleScreen?.refresh(); foodsScreen?.followScale() }
            scalePhase = phase
        }
        renderer = ScreenRenderer(this, findViewById(R.id.screen_content), ::open,
            { settingsSection = it; profileDetailsOpen = false; themeDraft = null; lockScreenDraft = null; photo.closeForm(); render() }, ::renderMeals, ::renderSelection, ::renderProfile,
            ::renderTestCalculation, ::renderMfp, ::renderHistory, { renderModesStatus(); renderSecondDose() }, ::renderFoods, ::renderBasal,
            ::renderCalculationDiagnostics, ::renderBodyMap, ::renderSupplies, { renderAlerts(form = false) }, ::renderAppearance, renderLockScreen = ::renderLockScreen,
            renderStatistics = ::renderStatistics, renderMorning = ::renderMorning, renderAlertSettings = { renderAlerts(form = true) },
            renderPhoto = ::renderPhoto, renderPhotoSettings = ::renderPhotoSettings,
            renderProfileModes = ::renderProfileModes, renderStatus = ::renderStatus, renderIsfCheck = ::renderIsfCheck, renderData = ::renderData,
            renderScale = ::renderScale, renderNightscout = ::renderNightscout, renderDexcomWrites = ::renderDexcomWrites,
            renderExternalDiagnostics = ::renderExternalDiagnostics, renderPlate = ::renderScanPlate, renderManual = ::renderManual,
            mealChosen = { meals.selection is org.bolusai.meals.MealSelection.Reviewed },
            typeGlucose = {
                if (testCalculation.form.glucoseChoice == org.bolusai.next.application.GlucoseChoice.MANUAL) null else {
                    {
                        testCalculation.update(testCalculation.form.copy(
                            glucoseChoice = org.bolusai.next.application.GlucoseChoice.MANUAL))
                        testCalculation.folds[org.bolusai.next.ui.BolusLayout.GLUCOSE] = true
                        rememberScroll()
                        render()
                    }
                }
            })
        meals.changed = { keepPlateInStep(); render() }
        // Keep the reading position while the profile section rebuilds after a model change.
        // Bolo and Diagnóstico repaint too, so a finished read replaces the pending one in their details (B7).
        // Inicio repaints as well: its IOB needs the insulin action of the settings (ADR 0036), and so does Predicción,
        // whose lane is that IOB carried forward (ADR 0040).
        profile.changed = {
            // ADR 0120: settings just read or saved may leave the phone in another zone than theirs, or no longer.
            org.bolusai.next.zone.ZoneNotices.check(applicationContext, profile.gate)
            if (navigation.current == Destination.SETTINGS || navigation.current == Destination.HOME ||
                navigation.current in BlockingDetails.destinations) {
                rememberScroll()
                render()
            }
        }
        meals.selectionChanged = { keepPlateInStep(); if (isReviewDestination(navigation.current)) render() }
        findViewById<Button>(R.id.back_button).setOnClickListener { goBack() }
        onBackPressedDispatcher.addCallback(this, backCallback)
        render()
        if (savedInstanceState == null) openFromNotice(intent)
        // ADR 0070: after a restore the second-dose reminders are set again from the restored plans; the basal
        // reminder and the glucose alerts are set again by onResume, as after every restart of the phone.
        if (LocalBackups.takeRescheduleApp(applicationContext)) loadDualPlans()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFromNotice(intent)
    }

    /**
     * ADR 0035: a notice of the reading on leaving MyFitnessPal opens the draft to review, or the link screen when the
     * reading failed. Navigation only: nothing is read from MyFitnessPal, calculated or selected for Bolo, whoever
     * sends the intent.
     */
    private fun openFromNotice(intent: Intent?) {
        when (intent?.action) {
            // ADR 0038: the reminder of a second dose only opens Inicio, where the plan is shown.
            DualReminder.ACTION_OPEN_HOME -> open(Destination.HOME)
            // ADR 0051 and ADR 0052: the basal reminder opens Basal and the low-stock notice Suministros.
            BasalReminder.ACTION_OPEN_BASAL -> open(Destination.BASAL)
            // ADR 0079: the reminder of sick mode opens Bolo, where the ketones are typed.
            org.bolusai.next.modes.SickReminder.ACTION_OPEN_BOLUS -> open(Destination.BOLUS)
            // ADR 0086: the reminder of a meal without a dose opens Historial, where the meal and the doses are listed.
            org.bolusai.next.missedbolus.MissedBolusNotices.ACTION_OPEN -> open(Destination.HISTORY)
            // ADR 0113: the reminder to look at the glucose again opens Inicio, where the reading and its trend are.
            org.bolusai.next.rescue.HypoRescueNotices.ACTION_OPEN -> open(Destination.HOME)
            SupplyNotifier.ACTION_OPEN_SUPPLIES -> open(Destination.SUPPLIES)
            // ADR 0053: a notice of the glucose alerts opens Compañero, where its episode is listed.
            org.bolusai.next.alerts.GlucoseAlerts.ACTION_OPEN -> open(Destination.COMPANION)
            // ADR 0061: the notice of the morning summary opens «Resumen de la noche».
            MorningSummaryNotices.ACTION_OPEN -> open(Destination.MORNING)
            // ADR 0073: a suggestion notice opens Ajustes → Análisis, where its card is listed.
            org.bolusai.next.suggestions.IsfSuggestionNotices.ACTION_OPEN_ANALYSIS -> {
                settingsSection = SettingsSection.ANALYSIS
                open(Destination.SETTINGS)
            }
            // ADR 0120: the notice of another time zone opens Ajustes → Cálculo at the zone.
            org.bolusai.next.zone.ZoneNotices.ACTION_OPEN -> openZoneSetting()
            // ADR 0116: the notice of days without a good automatic copy opens Ajustes → Datos, where its cause is.
            AutoBackups.ACTION_OPEN -> {
                settingsSection = SettingsSection.DATA
                open(Destination.SETTINGS)
            }
            MfpReviewNotifier.ACTION_OPEN_LINK -> open(Destination.MOBILE_SETTINGS)
            MfpReviewNotifier.ACTION_REVIEW -> {
                open(Destination.MEALS)
                val draft = intent.getStringExtra(MfpReviewNotifier.EXTRA_DRAFT)
                    ?.takeIf { it.startsWith("mfp:") && it.length <= MAX_DRAFT_ID }
                if (draft != null) meals.openDraft(draft) { if (navigation.current == Destination.MEALS) render() }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_BARCODE_CAMERA_PERMISSION) {
            // ADR 0117: a denial is shown as the cause; the number can still be typed.
            if (cameraPermitted()) products.openCamera() else products.cameraFailed(org.bolusai.next.ui.ProductScanText.CAMERA_DENIED)
            if (navigation.current == Destination.SCAN) { rememberScroll(); render() }
            return
        }
        if (requestCode == REQUEST_CAMERA_PERMISSION) {
            // ADR 0094: the answer to «Hacer foto». A denial is shown as the cause; the gallery keeps working.
            if (cameraPermitted()) photo.openCamera() else photo.cameraFailed(org.bolusai.next.ui.PhotoEstimateModel.CAMERA_PERMISSION_DENIED)
            if (navigation.current == Destination.SCAN) { rememberScroll(); render() }
            return
        }
        if (requestCode == REQUEST_SCALE_PERMISSIONS) {
            // ADR 0075: the answer to «Conectar». A denial is shown as the cause; nothing is retried by itself.
            if (scalePermitted()) scale.connect() else scale.refuse(org.bolusai.scale.ScaleCodes.PERMISSION_MISSING)
            return
        }
        if (navigation.current in listOf(Destination.MOBILE_SETTINGS, Destination.BASAL, Destination.SUPPLIES,
                Destination.MORNING)) {
            rememberScroll()
            render()
        }
    }

    /** Opens a screen of the system settings. Nothing is changed there by Next; the user decides. */
    private fun openSystemSettings(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            // This phone has no such screen; the state shown in Next stays as it is.
        }
    }

    private fun rememberScroll() {
        scrollPositions[navigation.current.route] = findViewById<ScrollView>(R.id.screen_scroll).scrollY
    }

    private fun open(destination: Destination) {
        rememberScroll()
        // ADR 0062: a photo or an answer never outlives the Escanear screen.
        if (navigation.current == Destination.SCAN && destination != Destination.SCAN) {
            photo.discard()
            products.clear()
            if (plateCameraLazy.isInitialized()) plateCamera.stop()
        }
        if (navigation.current == Destination.SETTINGS && destination != Destination.SETTINGS) photo.closeForm()
        // ADR 0108: a link to Bolo (a meal to use, the ketones to type) leads to its form, never to an earlier result.
        if (destination == Destination.BOLUS) testCalculation.discard()
        navigation.open(destination)
        refreshReview(destination)
        render()
    }

    /** ADR 0108: whether what is on screen is the result of Bolo, with the form behind it. */
    private fun showsBolusResult() = navigation.current == Destination.BOLUS && testCalculation.result != null

    /** From the result to the form, with everything typed as it was. The result is dropped: it can only be noted from its screen. */
    private fun backToBolusForm() {
        testCalculation.discard()
        scrollPositions[Destination.BOLUS.route] = bolusFormScroll
        render()
    }

    private fun goBack() {
        if (showsBolusResult()) return backToBolusForm()
        rememberScroll()
        if (navigation.back()) { refreshReview(navigation.current); render() } else finish()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // ADR 0084: the reading is loaded again below and repaints Bolo when it lands; from then on Bolo ticks.
        if (navigation.current == Destination.BOLUS) bolusTicker.start()
        // ADR 0125: a typed glucose may have expired while the app was away.
        if (navigation.current == Destination.MANUAL && emergency.dropExpired(clock())) { rememberScroll(); render() }
        refreshReview(navigation.current)
        MfpExitWatchService.draftsSaved = {
            // A field being typed in keeps its keyboard; Bolo's next tick or touch paints the new meal.
            meals.refreshImported { if (navigation.current == Destination.BOLUS && !typingInForm()) { rememberScroll(); render() } }
        }
        // ADR 0036: Inicio and Historial show the ledger as it is stored now.
        if (showsDoseSummary(navigation.current)) {
            doseHistory.load()
            mealLog.load()
            loadDualPlans()
            exercise.load()
            if (navigation.current == Destination.HISTORY) render()
        }
        // ADR 0113: a rescue noted in its own form: the meal log is read again and the screen shows it.
        if (org.bolusai.next.rescue.HypoRescueNotices.takeSaved() && !showsDoseSummary(navigation.current)) {
            mealLog.load()
            rememberScroll()
            render()
        }
        if (navigation.current == Destination.HOME) sites.load()
        if (navigation.current == Destination.BASAL) { basal.load(); reminder.load(); trip.load(); sites.load(); render() }
        if (navigation.current == Destination.BODY_MAP) { sites.load(); render() }
        if (navigation.current == Destination.SUPPLIES) { supplies.load(); render() }
        // ADR 0065: permissions and system settings may have changed while Next was away.
        if (navigation.current == Destination.STATUS) status.load()
        // ADR 0132: back from the system's own screen, the wallpaper may be on or off now.
        if (navigation.current == Destination.SETTINGS && settingsSection == SettingsSection.LOCK_SCREEN) { rememberScroll(); render() }
        if (navigation.current == Destination.MORNING) { morning.load(); morning.view = null; render() }
        // ADR 0098: the full-screen permission and the channel may have changed in the system settings.
        if (navigation.current == Destination.SETTINGS && settingsSection == SettingsSection.ALERTS) { rememberScroll(); render() }
        // ADR 0051: an alarm does not survive a restart; opening Next sets it again from what is stored.
        syncReminder()
        // ADR 0091: the second-dose reminder too, whatever screen opens: a due plan not yet reminded is shown now.
        DualReminder.check(this)
        // ADR 0079: the reminder of sick mode is set again (it is lost when the phone restarts).
        modes.load()
        org.bolusai.next.modes.SickReminder.sync(this, clock(), modes.state ?: org.bolusai.next.application.TemporaryModeRead.Failed(
            org.bolusai.next.application.TemporaryModeStoreCodes.READ_PENDING))
        // ADR 0061: the same for the morning summary; a notice of today not shown yet is shown now.
        syncMorning()
        // ADR 0086: the reminder of a meal without a dose looks again and sets its alarm (lost when the phone restarts).
        org.bolusai.next.missedbolus.MissedBolusNotices.check(applicationContext)
        // ADR 0118: the expiry of the supplies: a notice not given yet is given now and its alarm is set again.
        org.bolusai.next.supplies.SupplyExpiryNotices.check(applicationContext)
        // ADR 0113: so does the reminder to look at the glucose again after a rescue.
        org.bolusai.next.rescue.HypoRescueNotices.check(applicationContext)
        // ADR 0096: the notice of «Estado basal» looks again.
        org.bolusai.next.basal.BasalStatusNotices.check(applicationContext)
        checkZone()
        // ADR 0116: opening Next is a chance for the daily copy, and sets its alarm again.
        AutoBackups.check(applicationContext)
        // ADR 0092: opening Next runs a pass of the external writes (a retry that waits comes back here too).
        org.bolusai.next.externalsync.ExternalSync.schedule(applicationContext)
        if (showsExternalSync()) externalSync.load(applicationContext)
        // ADR 0053: opening Next evaluates the alerts and sets their alarm again (it is lost when the phone restarts).
        org.bolusai.next.alerts.GlucoseAlerts.check(applicationContext) {
            runOnUiThread {
                if (!isFinishing && navigation.current == Destination.COMPANION) { alerts.load(); rememberScroll(); render() }
            }
        }
        if (showsDexcomReading(navigation.current)) dexcomReading.load()
        if (showsOutcomes(navigation.current)) {
            if (navigation.current == Destination.DIAGNOSTICS) { doseHistory.load(); mealLog.load() }
            outcomes.load()
        }
        dexcomRefreshHandler.removeCallbacks(dexcomRefresh)
        dexcomRefreshHandler.postDelayed(dexcomRefresh, DexcomReadingModel.REFRESH_INTERVAL_MS)
        mfpSession?.resume()
        // ADR 0035: the service and the notices are switched in the system settings; show what they are now.
        if (navigation.current == Destination.MOBILE_SETTINGS && mfp.readOnExit) render()
        val position = pausedPosition
        pausedPosition = null
        if (!isReviewDestination(navigation.current) && position != null) {
            val scroll = findViewById<ScrollView>(R.id.screen_scroll)
            // Restore after native focus/layout traversal without rebuilding the editor or its fields.
            scroll.doOnPreDraw {
                scroll.post {
                    if (navigation.current == position.first) scroll.scrollTo(0, position.second)
                }
            }
        }
    }

    override fun onPause() {
        resumed = false
        MfpExitWatchService.draftsSaved = null
        bolusTicker.stop()
        dexcomRefreshHandler.removeCallbacks(dexcomRefresh)
        rememberScroll()
        pausedPosition = navigation.current to findViewById<ScrollView>(R.id.screen_scroll).scrollY
        mfpSession?.pause()
        super.onPause()
    }

    /** ADR 0075: the scale is used with Next in front only; leaving the app ends its connection. */
    override fun onStop() {
        if (!isChangingConfigurations) scale.disconnect()
        super.onStop()
    }

    private fun isReviewDestination(destination: Destination): Boolean =
        destination == Destination.BOLUS

    private fun refreshReview(destination: Destination) {
        if (isReviewDestination(destination)) meals.refreshSelection()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        rememberScroll()
        outState.putStringArrayList("routes", ArrayList(navigation.save()))
        outState.putString("settings", settingsSection?.name)
        outState.putBundle("scrolls", Bundle().apply {
            scrollPositions.forEach { (route, position) -> putInt(route, position) }
        })
        meals.snapshot()?.let { outState.putBundle("mealEditor", it) }
        outState.putBundle("clinicalProfile", profile.snapshot())
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        bolusTicker.stop()
        meals.changed = null
        meals.selectionChanged = null
        profile.changed = null
        dexcomLog.changed = null
        dexcomReading.changed = null
        outcomes.changed = null
        mfp.changed = null
        photo.changed = null
        if (plateCameraLazy.isInitialized()) plateCamera.close()
        scale.changed = null
        scaleScreen = null
        foodsScreen = null
        status.changed = null
        if (AutoBackups.changed === backup.changed) AutoBackups.changed = null
        closeMfpSession()
        super.onDestroy()
    }

    /** A meal has just been chosen: it is what Bolo calculates from, and Bolo shows it with its button. */
    private fun mealUsedInBolus() {
        testCalculation.mealPicked()
        focusCalculationUntil = android.os.SystemClock.uptimeMillis() + FOCUS_CALCULATION_MS
    }

    private fun renderMeals(kind: MealKind) {
        if (doseHistory.state == null) doseHistory.load()
        MealDraftScreen(this, findViewById(R.id.screen_content), meals, {
            // «Usar en el bolo»: the meal is what Bolo calculates from, and Bolo opens at its button.
            // ADR 0121: a meal made from a plate and chosen again here is the person's choice; Bolo keeps it.
            plate.reusedPlateId = org.bolusai.plate.PlateRules.plateOf(meals.chosenId)
            mealUsedInBolus()
            open(Destination.BOLUS)
        }, coverage = { MealCoverageText.lines(MealCoverage.of(it, doseHistory.state)) }) {
            if (navigation.current != Destination.MEALS) open(Destination.MEALS) else render()
        }.render(kind)
    }

    /** ADR 0121: «Base de alimentos» adds to «Mi plato»; a weighed food leaves the scale tared for the next one. */
    private fun renderFoods() {
        val weigh = if (scale.state.phase == org.bolusai.scale.ScalePhase.CONNECTED) ({ scale.use() }) else null
        loadPlate()
        foodsScreen = FoodCatalogScreen(this, findViewById(R.id.screen_content), foods, weigh,
            renderPlate = { box -> plateScreen("foods:plate", "foods:to_bolus").render(box, whenEmpty = false) },
            add = { food, grams, weighed ->
                val entry = org.bolusai.next.application.PlateFoods.catalog(plate.newId(), clock(), food, grams)
                val stored = entry != null && plate.add(listOf(entry))
                if (stored) {
                    keepPlateInStep()
                    if (weighed) scale.foodAdded()
                    // The plate and the empty search are at the top, ready for the next ingredient.
                    scrollPositions[Destination.FOODS.route] = 0
                    findViewById<ScrollView>(R.id.screen_scroll).scrollTo(0, 0)
                }
                stored
            },
            repaint = { rememberScroll(); render(); foodsScreen?.focusSearch() }).also { it.render() }
    }

    private fun manualCarbsToBolus(carbs: String) {
        testCalculation.update(testCalculation.form.copy(carbsChoice = org.bolusai.next.application.CarbsChoice.MANUAL,
            carbs = carbs, fat = "", protein = "", fiber = ""))
        if (navigation.current == Destination.BOLUS) { rememberScroll(); render() } else open(Destination.BOLUS)
    }

    /** The plate as it is stored now, with the doses noted read from the ledger. */
    private fun loadPlate() {
        if (doseHistory.state == null) doseHistory.load()
        plate.load {
            (doseHistory.state as? org.bolusai.insulin.LedgerRead.Available)?.state
                ?.let { ledger -> (ledger.doses + ledger.voided + ledger.replaced).map { it.eventId }.toSet() }
        }
    }

    /** ADR 0121: a dose noted after the first food of the open plate, without being the plate's. */
    private fun doseSincePlate(): Long? {
        val since = plate.open?.startedAtEpochMs ?: return null
        return (doseHistory.state as? org.bolusai.insulin.LedgerRead.Available)?.state?.doses
            ?.map { it.atEpochMs }?.filter { it >= since }?.maxOrNull()
    }

    private fun plateScreen(tag: String, useTag: String) = org.bolusai.next.ui.PlateScreen(this, plate, tag, useTag,
        java.time.ZoneId.systemDefault(), doseSincePlate(), use = { usePlate() },
        changed = { keepPlateInStep(); rememberScroll(); render() }, repaint = { rememberScroll(); render() },
        picture = tag == "plate")

    private fun renderScanPlate(top: Boolean) {
        if (top) loadPlate()
        if (top == (plate.open != null)) {
            plateScreen("plate", "plate:use").render(findViewById(R.id.screen_content), whenEmpty = true)
        }
    }

    private fun selectedMealId(): String? =
        (meals.selection as? org.bolusai.meals.MealSelection.Reviewed)?.snapshot?.id

    /**
     * ADR 0121: Bolo never calculates with a plate that is no longer the one on screen. When the plate changes, or its
     * dose is noted, its meal or its carbohydrates leave Bolo with any result; «Usar en el bolo» brings the new total.
     */
    private fun keepPlateInStep() {
        if (plate.state == null) loadPlate()
        plate.handed?.takeIf { it.entries != plate.open?.entries }?.let { handed ->
            plate.handed = null
            testCalculation.discard()
            val form = testCalculation.form
            if (form.carbsChoice == org.bolusai.next.application.CarbsChoice.MANUAL && form.carbs == handed.carbs) {
                testCalculation.update(form.copy(carbs = ""))
            }
        }
        val selected = selectedMealId()
        if (plate.outOfStep(selected)) {
            testCalculation.discard()
            if (!meals.busy && plate.clearedFor != selected) {
                plate.clearedFor = selected
                meals.clearSelection()
            }
        } else plate.clearedFor = null
    }

    /** «Usar en el bolo» of «Mi plato»: the whole plate as one meal with its foods, chosen for Bolo (ADR 0121). */
    private fun usePlate(replaceChanged: Boolean = false) {
        val current = plate.open ?: return
        if (plate.using) return
        plate.notice = null
        plate.rejection = null
        testCalculation.discard()
        if (org.bolusai.next.application.PlateMeal.fillsManual(current)) {
            val carbs = checkNotNull(org.bolusai.plate.PlateTotals.of(current.entries).carbs.total)
            plate.handed = org.bolusai.next.ui.PlateModel.Handed(current.id, current.entries, carbs)
            return manualCarbsToBolus(carbs)
        }
        val from = navigation.current
        fun repaint() { if (navigation.current == from) { rememberScroll(); render() } }
        plate.using = true
        meals.importDraft({ drafts, save ->
            org.bolusai.next.application.SavePlateMeal(drafts, save).save(current, java.time.ZoneId.systemDefault(), replaceChanged)
        }) { outcome ->
            plate.using = false
            when (outcome) {
                is org.bolusai.next.application.PlateMealOutcome.Failed ->
                    plate.notice = "No se ha podido pasar al bolo (${outcome.code})."
                org.bolusai.next.application.PlateMealOutcome.ChangedInMeals -> if (!isFinishing && navigation.current == from) {
                    android.app.AlertDialog.Builder(this).setMessage(org.bolusai.next.ui.PlateText.CHANGED_IN_MEALS)
                        .setNegativeButton(org.bolusai.next.ui.PlateText.CANCEL, null)
                        .setPositiveButton(org.bolusai.next.ui.PlateText.REPLACE) { _, _ -> usePlate(replaceChanged = true) }.show()
                }
                is org.bolusai.next.application.PlateMealOutcome.Ready -> when {
                    plate.open?.entries != current.entries -> plate.notice = org.bolusai.next.ui.PlateText.CHANGED_MEANWHILE
                    !plate.used(current.id, outcome.record.revision) -> Unit // its cause is on the card
                    navigation.current != from -> Unit
                    meals.select(outcome.record) -> {
                        plate.reusedPlateId = null
                        mealUsedInBolus()
                        if (from != Destination.BOLUS) return@importDraft open(Destination.BOLUS)
                    }
                    else -> plate.notice = org.bolusai.next.ui.PlateText.NOT_USED_BUSY
                }
            }
            repaint()
        }
        repaint()
    }

    private fun cameraPermitted(): Boolean =
        checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun scalePermitted(): Boolean =
        scaleRadioFactory != null || org.bolusai.next.scale.AndroidProzisRadio.permitted(this)

    /**
     * ADR 0075: bolus_ai's «Báscula». «Conectar» asks for the nearby devices permission the first time; «Usar peso»
     * takes the weight to Alimentos as the grams of the food weighed.
     */
    private fun renderScale() {
        scaleScreen = org.bolusai.next.ui.ScaleScreen(this, findViewById(R.id.screen_content), scale,
            connect = {
                val permissions = org.bolusai.next.scale.AndroidProzisRadio.PERMISSIONS
                if (!scalePermitted() && permissions.isNotEmpty()) requestPermissions(permissions, REQUEST_SCALE_PERMISSIONS)
                else scale.connect()
            },
            openPermissions = {
                openSystemSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", packageName, null)))
            },
            useWeight = { grams ->
                foods.scaleGrams = grams.toString()
                foods.openFood = null
                foods.grams = ""
                open(Destination.FOODS)
            }).also { it.render() }
    }

    /** ADR 0120: the zone of the phone the form of Ajustes → Cálculo was built with; null while it has not been. */
    private var shownPhoneZone: String? = null
    /** ADR 0120: the form of Ajustes → Cálculo has to appear with the zone field in view, once it is read. */
    private var zoneFieldWanted = false

    private fun renderProfile() {
        val zone = java.util.TimeZone.getDefault().id.takeIf { AndroidTimeZoneRules.exists(it) }
        shownPhoneZone = org.bolusai.next.zone.PhoneZone.id()
        // ADR 0129: first and folded; it only says which insulin the new doses are noted with.
        org.bolusai.next.ui.InsulinInUseScreen(this, findViewById(R.id.screen_content), insulinInUse) {
            val before = insulinInUse.inUse()
            insulinInUse.save()
            // The wait shown with a result belongs to the insulin it was worked out for.
            if (insulinInUse.inUse() != before) testCalculation.discard()
            rememberScroll()
            render()
        }.render()
        ClinicalProfileScreen(this, findViewById(R.id.screen_content), profile, zone, profileDetailsOpen,
            onDetailsToggled = { profileDetailsOpen = it },
            zoneLine = { org.bolusai.next.zone.ZoneText.line(org.bolusai.next.zone.PhoneZone.compare(profile.gate, clock())) },
            clock = clock,
            actionCurve = TestCalculation.actionCurve(profile.gate).map { (at, left) -> org.bolusai.next.ui.ChartDot(at, left) },
        ).render()
        if (zoneFieldWanted) scrollToZoneField()
    }

    /**
     * ADR 0120: Ajustes → Cálculo with the zone field in view, from Bolo's line or the notice. Navigation and scrolling
     * only: the zone changes when the person fills the field in and saves the form.
     */
    private fun openZoneSetting() {
        settingsSection = SettingsSection.CALCULATION
        zoneFieldWanted = true
        // Coming from the notice, the place Ajustes had when Next was left is not the one to return to.
        pausedPosition = null
        open(Destination.SETTINGS)
    }

    private fun scrollToZoneField() {
        val scroll = findViewById<ScrollView>(R.id.screen_scroll)
        scroll.doOnPreDraw {
            // Absent while the settings are being read: the repaint that brings the form scrolls then.
            val field = scroll.findViewWithTag<View>("profile:time_zone")
            if (navigation.current == Destination.SETTINGS && field != null) {
                zoneFieldWanted = false
                val top = (topIn(scroll, field) - (48 * resources.displayMetrics.density).toInt()).coerceAtLeast(0)
                scrollPositions[Destination.SETTINGS.route] = top
                scroll.scrollTo(0, top)
            }
        }
    }

    /**
     * ADR 0120: on opening Next the notice of another time zone looks again, with the settings already in memory if
     * there are any. The form of Ajustes → Cálculo is built again only if the zone changed while Next was away.
     */
    private fun checkZone() {
        org.bolusai.next.zone.ZoneNotices.check(applicationContext, profile.gate)
        if (navigation.current == Destination.SETTINGS && settingsSection == SettingsSection.CALCULATION &&
            shownPhoneZone?.equals(org.bolusai.next.zone.PhoneZone.id()) == false) { rememberScroll(); render() }
    }

    /**
     * Only the destinations that show the profile report may start a profile read (ADR 0017, section 14). The read, or
     * the read-only resolution of a kept pending operation, goes through `ensureLoaded`; nothing here retries,
     * saves, confirms or revokes.
     */
    private fun blockingView(destination: Destination, state: UnavailableOverview): BlockingView? {
        if (destination !in BlockingDetails.destinations) return null
        profile.ensureLoaded()
        return BlockingView(BlockingDetails.lines(state, profile.unavailability), blockingDetailsOpen) {
            blockingDetailsOpen = it
        }
    }

    private fun dexcomLogView(destination: Destination): DexcomLogView? {
        if (destination != Destination.DIAGNOSTICS) return null
        // ADR 0022, R9: the receiver component and policy are read on every paint, read-only.
        val lines = DexcomLogBlock.lines(checkNotNull(dexcomLog.state), DexcomReceiverStatus.read(this))
        return DexcomLogView(lines, dexcomLogOpen) { dexcomLogOpen = it }
    }

    /** Audit metadata only: application build, no device identifier or personal data. */
    private fun writer(): String {
        val info = packageManager.getPackageInfo(packageName, 0)
        val code = androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)
        return "android/${info.versionName ?: "unknown"}($code)".filter { it.code in 0x20..0x7e }.take(128)
    }

    /**
     * ADR 0023, C1: Inicio and Bolo show the latest reading as "Glucosa actual" and Diagnóstico its technical state.
     * All of it read-only, on every entry and resume. ADR 0077: «¿Y si…?» no longer draws the readings.
     */
    private fun showsDexcomReading(destination: Destination): Boolean =
        destination == Destination.HOME || destination == Destination.BOLUS || destination == Destination.DIAGNOSTICS ||
            destination == Destination.BASAL

    /**
     * ADR 0036: Inicio and Historial read the local dose ledger, read-only, on every entry and resume; Predicción too
     * for its marks and lane (ADR 0040).
     */
    private fun showsDoseSummary(destination: Destination): Boolean =
        destination == Destination.HOME || destination == Destination.HISTORY

    /**
     * ADR 0036: IOB, last bolus and latest doses of Inicio. The IOB is the candidate IOB of the single engine at this
     * instant, from the insulin action of the settings and the ledger; the last bolus is the one the stacking warning
     * reads (ADR 0033). The profile read is the read-only `ensureLoaded` of Bolo. Nothing is stored or sent.
     */
    private fun homeSummary(): HomeSummary {
        val gate = insulinProfile()
        val now = clock()
        val doses = doseHistory.state
        // ADR 0037: the COB is the candidate COB of the single engine from the local meal log; ADR 0095: with the model
        // the settings choose.
        return HomeSummaryText.compose(now, TestCalculation.iob(now, gate, doses),
            TestCalculation.lastBolus(now, doses), doses, MealActivity.cob(now, mealLog.state, gate), mealLog.state,
            java.time.ZoneId.systemDefault(), sites.state)
    }

    /**
     * ADR 0040: the lane «Lo que queda por actuar», the candidate IOB and COB of Inicio carried forward by the single
     * engine from the same profile, ledger and meal log, at the same instant. Nothing is stored or sent.
     */
    private fun activityLane(): ActivityLaneData {
        val gate = insulinProfile()
        val now = clock()
        val doses = doseHistory.state
        val meals = mealLog.state
        return ActivityLaneBlock.view(CandidateActivityLane.calculate(TestCalculation.iobRequest(now, gate, doses),
            MealActivity.cobRequest(now, meals, gate)), doses, meals, java.time.ZoneId.systemDefault())
    }

    /**
     * ADR 0068: the lane of ADR 0040 as it would be with [added] given and eaten at this instant, by the single engine
     * from the same ledger and meal log. A question only: nothing is stored, noted or sent, and it enters no dose.
     */
    private fun hypotheticalLane(added: HypotheticalActivity, gate: org.bolusai.profile.ProfileGateState?) = clock().let { now ->
        CandidateActivityLane.calculate(TestCalculation.iobRequest(now, gate, doseHistory.state),
            MealActivity.cobRequest(now, mealLog.state, gate), added)
    }

    /**
     * ADR 0068: «Con este bolo» under a calculation of Bolo with a total: what would be left to act if its dose were
     * given and its meal eaten now. Of a dual delivery only the part given now counts (ADR 0038).
     */
    private fun renderWithBolus(parent: LinearLayout) {
        val request = testCalculation.request ?: return
        val delivery = delivery() ?: return
        renderer.activityLane(WhatIfText.withBolus(hypotheticalLane(WhatIfText.fromBolus(request, delivery,
            TestCalculation.ownPeak(insulinInUse.inUse(), TestCalculation.novoRapidPeak(profile.gate))), profile.gate),
            delivery, doseHistory.state, mealLog.state, java.time.ZoneId.systemDefault()), "with_bolus", parent)
    }

    /**
     * ADR 0080: «Mi perfil» switches the sick and alcohol modes (ADR 0079): the same stored state that Bolo calculates
     * with and Inicio shows. The ketones are typed in Bolo, with the calculation that uses them.
     */
    private fun renderProfileModes() {
        modes.load()
        org.bolusai.next.ui.ProfileModesScreen(this, findViewById(R.id.screen_content),
            org.bolusai.next.ui.ModesSection(modes.state, modes.rejection, java.time.ZoneId.systemDefault(),
                setSick = { on -> switchMode { modes.setSick(on, it) } },
                setAlcohol = { on -> switchMode { modes.setAlcohol(on, it) } }), clock()).render()
    }

    /** ADR 0057: Inicio draws the band and Diagnóstico shows its bench; all read-only. */
    private fun showsOutcomes(destination: Destination): Boolean =
        destination == Destination.HOME || destination == Destination.DIAGNOSTICS

    /**
     * ADR 0057 and 0076: the trend line from the current glucose, or the band «lo que suele pasar» when there is none, by
     * the single engine, from the stored readings, the two local logs and the seed. Informative: it enters no dose and
     * nothing is stored or sent.
     */
    private fun forecastBand(reading: org.bolusai.next.ui.DexcomReadingView?): ForecastBandData {
        val now = clock()
        val doses = doseHistory.state
        val meals = mealLog.state
        val band = GlucoseOutcomes.band(outcomes.statistics(doses, meals),
            OutcomeInputs.bandRequest(dexcomReading.state, now, doses, meals))
        // What «Glucosa actual» says when it has no value: the same real cause, with the age of the last reading.
        val glucoseCause = reading?.current?.takeIf { it.value == null }?.let { current ->
            listOfNotNull(current.status, current.detail).joinToString(", ") { getString(it.id, *it.args.toTypedArray()) }
        }
        // ADR 0076: the trend line fitted to the stored readings, when there is one; otherwise the band and why not.
        // ADR 0093: with the path of the last meal added when there is one; the card says the same, only the line moves.
        val profile = insulinProfile()
        val trend = GlucoseTrend.line(outcomes.trend(doses, meals),
            OutcomeInputs.trendRequest(dexcomReading.state, outcomes.state, now, doses, meals),
            OutcomeInputs.mealPathInput(outcomes.mealPath(doses, meals, profile), meals, profile))
        return ForecastBandBlock.view(trend, band, glucoseCause, doses, meals, java.time.ZoneId.systemDefault())
    }

    /** ADR 0057, phase 2, and ADR 0063: the bench with its formula candidates and the state of the seed, for Diagnóstico only. */
    private fun forecastBench(): List<String> {
        val doses = doseHistory.state
        val meals = mealLog.state
        val zone = java.time.ZoneId.systemDefault()
        // ADR 0063: the formula candidates are measured off the main thread; until they land the card says so.
        val profile = insulinProfile()
        val set = outcomes.benches(doses, meals, profile) ?: return ForecastBenchBlock.measuring(outcomes.state, zone)
        // ADR 0093: the line of now, with or without the path of the last meal, as the card draws it.
        val line = GlucoseTrend.line(outcomes.trend(doses, meals),
            OutcomeInputs.trendRequest(dexcomReading.state, outcomes.state, clock(), doses, meals),
            OutcomeInputs.mealPathInput(outcomes.mealPath(doses, meals, profile), meals, profile))
        return ForecastBenchBlock.lines(outcomes.state, outcomes.statistics(doses, meals), set.persistence, set.median, doses, meals,
            zone, set.formulas, set.trend, set.mealPath, line, outcomes.state?.mealPathSeed)
    }

    /**
     * The insulin action Inicio (ADR 0036), the lane (ADR 0040) and «Comprobar ISF» (ADR 0059) read: the read-only `ensureLoaded` of Bolo, the
     * second and last place that starts a profile read (ADR 0017, section 14).
     */
    private fun insulinProfile(): org.bolusai.profile.ProfileGateState? {
        profile.ensureLoaded()
        return profile.gate
    }

    /**
     * ADR 0036: Historial lists the local dose ledger and meal log by day. ADR 0045: a chosen period; an entry is
     * corrected from its form with one «Guardar» (a new event that replaces it; the replaced one stays stored), voided
     * after an explicit confirmation, and a meal can become a new dish of Mis platos. Nothing is sent anywhere.
     */
    /** ADR 0126: the readings since midnight for the curve of Historial, read once per entry into the screen. */
    private var todayReadings: org.bolusai.dexcomg7.GlucoseChartPresentation? = null

    private fun todayChart(zone: java.time.ZoneId): org.bolusai.next.ui.GlucoseChartData? {
        val now = clock()
        val midnight = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        // Just after midnight there is no day to draw yet.
        if (now - midnight < 60 * 60_000L) return null
        val read = todayReadings ?: (glucoseStatsReader?.invoke(now, now - midnight)
            ?: readDexcomScreen(applicationContext, now, windowMs = now - midnight).chart).also { todayReadings = it }
        return GlucoseChartBlock.view(read, zone, doseHistory.state, mealLog.state, windowMs = now - midnight,
            exercise = exercise.state)
    }

    /** ADR 0128: the readings of each review opened in Historial, read once per entry into the screen. */
    private val reviewReadings = mutableMapOf<String, org.bolusai.dexcomg7.GlucoseChartPresentation>()

    /** ADR 0128: «Cómo fue» of a meal with its bolus: the readings are read when it is opened, never before. */
    private fun mealReview(eventId: String, zone: java.time.ZoneId): (() -> org.bolusai.next.ui.MealReviewView)? {
        val meal = (mealLog.state as? org.bolusai.meallog.MealLogRead.Available)?.state?.meals
            ?.firstOrNull { it.eventId == eventId } ?: return null
        org.bolusai.next.application.MealReviewInputs.bolus(meal, doseHistory.state) ?: return null
        return {
            val inputs = org.bolusai.next.application.MealReviewInputs
            val now = clock()
            val closes = inputs.closesAt(meal, mealLog.state)
            val end = minOf(now, closes)
            val window = inputs.windowMs(meal, end)
            // Readings of a meal still under way are read again, and so are those of one whose end moved.
            val key = "$eventId:$end"
            val chart = reviewReadings[key] ?: (mealReviewReader?.invoke(end, window)
                ?: readDexcomScreen(applicationContext, end, windowMs = window).chart)
                .also { if (end < now) reviewReadings[key] = it }
            val run = inputs.run(meal, now, doseHistory.state, mealLog.state,
                org.bolusai.next.exercise.ExerciseDuringMeal.of(exercise.state, meal.takenAtEpochMs, closes),
                dualPlans.state, reviewLimits.store.read(), chart) { doseHistory.calculation(it)?.requestText }
            org.bolusai.next.ui.MealReviewText.view(run, zone,
                GlucoseChartBlock.view(chart, zone, doseHistory.state, mealLog.state, windowMs = window,
                    exercise = exercise.state))
        }
    }

    private fun renderHistory() {
        val zone = java.time.ZoneId.systemDefault()
        val doses = (doseHistory.state as? org.bolusai.insulin.LedgerRead.Available)?.state
        val mealState = (mealLog.state as? org.bolusai.meallog.MealLogRead.Available)?.state
        fun repaint() { rememberScroll(); render() }
        fun dose(id: String) = doses?.doses?.firstOrNull { it.eventId == id }
        fun meal(id: String) = mealState?.meals?.firstOrNull { it.eventId == id }
        fun session(id: String) = exercise.session(id)
        /** Re-reads both logs after an append, so every screen shows what is stored now. */
        fun stored(rejection: String?) {
            history.rejection = rejection
            if (rejection == null) history.edit = null
            doseHistory.load()
            mealLog.load()
            repaint()
        }
        renderLogNotes()
        HistoryScreen(this, findViewById(R.id.screen_content),
            HistoryText.view(doseHistory.state, mealLog.state, zone, clock(), history.shown, history.period, exercise.state),
            history, zone, today = todayChart(zone),
            calculation = { doseHistory.calculation(it)?.resultText },
            more = { history.shown += HistoryText.PAGE; repaint() },
            lastWeek = {
                history.period = HistoryPeriod.LastWeek
                history.choosingDates = false
                history.rejection = null
                history.shown = HistoryText.PAGE
                repaint()
            },
            chooseDates = {
                if (!history.choosingDates) {
                    val today = java.time.Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()
                    val current = history.period as? HistoryPeriod.Dates
                    history.fromText = HistoryEditing.dayText(current?.from ?: today.minusDays(6))
                    history.toText = HistoryEditing.dayText(current?.to ?: today)
                    history.choosingDates = true
                }
                repaint()
            },
            search = {
                val (period, code) = HistoryEditing.dates(history.fromText, history.toText)
                history.rejection = code
                if (period != null) {
                    history.period = period
                    history.shown = HistoryText.PAGE
                }
                repaint()
            },
            edit = { entry ->
                history.rejection = null
                history.edit = when (entry.kind) {
                    HistoryKind.DOSE -> dose(entry.eventId)?.let { HistoryEditing.dose(it, doseEventIds(), zone) }
                    HistoryKind.MEAL -> meal(entry.eventId)?.let { HistoryEditing.meal(it, mealEventIds(), zone) }
                    HistoryKind.EXERCISE -> session(entry.eventId)?.let {
                        org.bolusai.next.ui.ExerciseEditing.edit(it, org.bolusai.next.exercise.ExerciseLogs.eventIds(), zone)
                    }
                }
                repaint()
            },
            save = save@{
                val edit = history.edit ?: return@save
                val change = when (edit.kind) {
                    HistoryKind.DOSE -> dose(edit.targetId)?.let { HistoryEditing.dose(edit, it, zone) }
                    HistoryKind.MEAL -> meal(edit.targetId)?.let { HistoryEditing.meal(edit, it, zone) }
                    HistoryKind.EXERCISE -> session(edit.targetId)?.let { org.bolusai.next.ui.ExerciseEditing.read(edit, it, zone) }
                }
                when (change) {
                    // The entry is no longer in force (voided or corrected elsewhere): the form closes on the new state.
                    null -> stored(null)
                    HistoryChange.Unchanged -> { history.edit = null; history.rejection = null; repaint() }
                    is HistoryChange.Invalid -> { history.rejection = change.code; repaint() }
                    is HistoryChange.Dose -> checkNotNull(dose(edit.targetId)).let { original ->
                        stored((doseHistory.log.correctDose(edit.eventId, original, change.unitsText, change.takenAtEpochMs,
                            change.note, change.insulin ?: original.insulin) as? AppendOutcome.Rejected)?.code)
                    }
                    is HistoryChange.Meal -> stored((mealLog.log.correctMeal(edit.eventId, checkNotNull(meal(edit.targetId)),
                        change.meal, change.takenAtEpochMs, change.note) as? MealAppendOutcome.Rejected)?.code)
                    is HistoryChange.Exercise -> stored(exercise.corrected(edit.eventId, checkNotNull(session(edit.targetId)), change))
                }
            },
            cancel = { history.edit = null; history.rejection = null; repaint() },
            void = void@{
                val edit = history.edit ?: return@void
                val (question, append) = when (edit.kind) {
                    HistoryKind.DOSE -> {
                        val target = dose(edit.targetId) ?: return@void stored(null)
                        DoseHistoryText.voidQuestion(target, zone) to {
                            (doseHistory.log.voidDose(doseEventIds(), target.eventId) as? AppendOutcome.Rejected)?.code
                        }
                    }
                    HistoryKind.MEAL -> {
                        val target = meal(edit.targetId) ?: return@void stored(null)
                        MealLogText.voidQuestion(target, zone) to {
                            (mealLog.log.voidMeal(mealEventIds(), target.eventId) as? MealAppendOutcome.Rejected)?.code
                        }
                    }
                    HistoryKind.EXERCISE -> {
                        val target = session(edit.targetId) ?: return@void stored(null)
                        org.bolusai.next.ui.ExerciseText.voidQuestion(target, zone) to { exercise.voided(target) }
                    }
                }
                android.app.AlertDialog.Builder(this).setMessage(question)
                    .setNegativeButton(DoseHistoryText.CANCEL, null)
                    .setPositiveButton(DoseHistoryText.CONFIRM) { _, _ -> stored(append()) }.show()
            },
            toDish = {
                val edit = history.edit
                if (edit != null) {
                    val go = {
                        meals.newWith(MealKind.DISH, HistoryEditing.dish(edit))
                        open(Destination.FAVORITES)
                    }
                    if (meals.dirty) android.app.AlertDialog.Builder(this).setMessage(R.string.draft_discard_question)
                        .setNegativeButton(R.string.draft_keep, null)
                        .setPositiveButton(R.string.draft_discard) { _, _ -> go() }.show()
                    else go()
                }
            },
            refresh = ::repaint,
            sync = sync@{ entry, parent ->
                // ADR 0115: the exercise is never sent anywhere.
                if (entry.kind == HistoryKind.EXERCISE) return@sync
                renderEntrySync(entry.eventId, if (entry.kind == HistoryKind.DOSE) org.bolusai.next.ui.ExternalSyncTargets.dose(entry.eventId)
                    else org.bolusai.next.ui.ExternalSyncTargets.meal(entry.eventId, mealLog.state), !entry.voided, parent)
            },
            review = { entry -> if (entry.kind == HistoryKind.MEAL && !entry.voided) mealReview(entry.eventId, zone) else null },
        ).render()
    }

    /**
     * ADR 0053: the glucose alerts. Compañero shows their state and the active episodes with the buttons of the notice;
     * Ajustes → Avisos ([form]) the preferences with one «Guardar» (owner decision 2026-12-05). Nothing is sent; the
     * evaluation runs in the background.
     */
    private fun renderAlerts(form: Boolean) {
        if (alerts.read == null) alerts.load()
        fun repaint() { rememberScroll(); render() }
        val manager = getSystemService(android.app.NotificationManager::class.java)
        val screen = org.bolusai.next.ui.GlucoseAlertScreen(this, findViewById(R.id.screen_content), alerts, clock(),
            java.time.ZoneId.systemDefault(), manager.areNotificationsEnabled(),
            allowNotices = {
                if (Build.VERSION.SDK_INT >= 33 && !alertNoticesAsked &&
                    checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    alertNoticesAsked = true
                    requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0)
                } else {
                    openSystemSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                }
            },
            act = { episode, action ->
                alerts.applied(alerts.service.act(episode.id, action, clock()))
                repaint()
            },
            open = ::open,
            // ADR 0113
            rescue = { episode -> startActivity(org.bolusai.next.rescue.RescueActivity.intent(this, episode.id)) },
            // ADR 0126, owner decision 2026-12-25: few needles or sensors are said here too, as Suministros says them.
            lowSupplies = if (form) emptyList() else {
                if (supplies.state == null) supplies.load()
                (supplies.state as? org.bolusai.supplies.SupplyRead.Available)?.state?.let { stock ->
                    SupplyItem.entries.filter { stock.stock(it).low }.mapNotNull { item ->
                        stock.stock(item).quantity?.let { item.key to org.bolusai.next.ui.SupplyText.notice(item, it) }
                    }
                }.orEmpty()
            },
            curve = if (form) null else GlucoseChartBlock.view(dexcomReading.chart, java.time.ZoneId.systemDefault())?.plot,
            latest = if (form) null else DexcomReadingBlock.view(dexcomReading.state, java.time.ZoneId.systemDefault(), clock())
                .current.let { now ->
                    fun words(text: org.bolusai.next.ui.UiText) = getString(text.id, *text.args.toTypedArray())
                    listOfNotNull(now.value?.let { org.bolusai.next.ui.TrendArrows.withValue(words(it), now.trend) },
                        now.detail?.let(::words) ?: words(now.status)).joinToString("\n")
                },
            openSettings = { settingsSection = SettingsSection.ALERTS; open(Destination.SETTINGS) },
            save = save@{
                val form = alerts.form ?: return@save
                when (val change = org.bolusai.next.ui.GlucoseAlertEditing.read(form)) {
                    is org.bolusai.next.ui.GlucoseAlertChange.Invalid -> { alerts.saved = false; alerts.rejection = change.code }
                    is org.bolusai.next.ui.GlucoseAlertChange.Valid -> {
                        val read = alerts.service.save(change.preferences)
                        alerts.applied(read)
                        if (read is org.bolusai.next.alerts.GlucoseAlertRead.Failed) {
                            alerts.saved = false
                            alerts.rejection = read.code
                        } else {
                            // ADR 0098: the full-screen switch goes with the same «Guardar», once the alerts are saved.
                            val switched = alerts.fullScreen.save(form.fullScreen, form.insistent)
                            // ADR 0115: and so does the earlier low warning with exercise.
                            val early = alerts.exerciseLow.set(form.exerciseLow)
                            alerts.rejection = when {
                                !switched -> org.bolusai.next.ui.GlucoseAlertEditing.FULL_SCREEN_NOT_SAVED
                                !early -> org.bolusai.next.ui.GlucoseAlertEditing.EXERCISE_NOT_SAVED
                                else -> null
                            }
                            alerts.saved = switched && early
                            org.bolusai.next.alerts.GlucoseAlerts.schedule(applicationContext, change.preferences.enabled)
                            org.bolusai.next.alerts.GlucoseAlerts.check(applicationContext) {
                                runOnUiThread {
                                    if (!isFinishing && (navigation.current == Destination.COMPANION ||
                                            navigation.current == Destination.SETTINGS)) {
                                        alerts.applied(alerts.service.read()); repaint()
                                    }
                                }
                            }
                        }
                    }
                }
                repaint()
            },
            refresh = ::repaint,
            fullScreenAccess = { org.bolusai.next.alerts.HypoFullScreen.access(this, alerts.form?.insistent == true) },
            allowFullScreen = {
                if (Build.VERSION.SDK_INT >= 34) {
                    openSystemSettings(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                        android.net.Uri.fromParts("package", packageName, null)))
                }
            },
            openGeneralChannel = {
                openSystemSettings(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, org.bolusai.next.alerts.GlucoseAlerts.CHANNEL))
            },
            openFullScreenChannel = {
                openSystemSettings(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, org.bolusai.next.alerts.HypoFullScreen.channelId(alerts.form?.insistent == true)))
            },
        )
        if (form) screen.renderForm() else {
            screen.render()
            // ADR 0115: an exercise without an end is asked for here; it counts for the low warning until it is ended.
            if (exercise.state == null) exercise.load()
            exerciseScreen(::repaint).renderRunning()
        }
    }

    /** ADR 0115: the exercise log in Historial and in Compañero. Nothing is calculated with it or sent. */
    private fun exerciseScreen(repaint: () -> Unit) = org.bolusai.next.ui.ExerciseScreen(this,
        findViewById(R.id.screen_content), exercise, java.time.ZoneId.systemDefault(), clock(), repaint)

    /**
     * ADR 0046: Basal notes long-acting doses in the local basal log with one «Guardar», lists them by day and corrects
     * or voids one from its form (a new event; the old one stays stored). Nothing is calculated, synchronised or sent.
     */
    private fun renderBasal(part: BasalPart) {
        // ADR 0124: a saved trip goes before «Anotar basal»; without one, its way in follows the late-dose calculation.
        val leads = trip.leads(clock())
        if (part == BasalPart.FORM && leads) renderTrip()
        renderBasalPart(part)
        // ADR 0126: the reminder goes under the form it is about.
        if (part == BasalPart.FORM) renderReminder()
        if (part == BasalPart.LATE && !leads) renderTrip()
    }

    /** ADR 0124: «Voy a viajar» works out the basal of a trip and shows it; it notes nothing and fills in no form. */
    private fun renderTrip() {
        if (basal.state == null) basal.load()
        if (reminder.state == null) reminder.load()
        org.bolusai.next.ui.BasalTripCard(this, findViewById(R.id.screen_content), trip, java.time.ZoneId.systemDefault().id,
            clock(), basal.state, (reminder.state as? org.bolusai.next.basal.ReminderRead.Available)?.time,
            refresh = { rememberScroll(); render() }, saved = { showSaved("basal:trip") }).render()
    }

    private fun renderBasalPart(part: BasalPart) {
        val zone = java.time.ZoneId.systemDefault()
        if (basal.state == null) basal.load()
        // ADR 0077: entering Basal, the form starts with the units of the latest dose in force, when the log has one.
        // ADR 0104: the box «Anotar también la glucosa al levantarme» starts as it was left; never ticked by default.
        val wakeChoice = basalWakeChoice(applicationContext)
        val basalReadings = basalNightsReader
            ?: { now: Long, window: Long -> readDexcomScreen(applicationContext, now, windowMs = window).chart }
        if (basal.form == null) basal.form = BasalEditing.new(basalEventIds(), clock(), zone,
            (basal.state as? org.bolusai.basal.BasalLogRead.Available)?.state?.latest, wakeChoice.read())
        // ADR 0049: the check-in starts from the latest reading; an untouched blank form takes it once it is read.
        val wake = basal.checkIn
        if (wake == null || (wake.prefill == null && wake.value.isBlank() && wake.lookup == null &&
                org.bolusai.next.ui.BasalCheckIns.prefill(dexcomReading.state) != null)) {
            basal.checkIn = org.bolusai.next.ui.BasalCheckIns.new(wake?.eventId ?: basalEventIds(), dexcomReading.state,
                clock(), zone)
        }
        if (part == BasalPart.LATE || part == BasalPart.STATUS || part == BasalPart.TIMELINE) {
            // ADR 0054: «Estado basal», the 14-day history and the late-dose calculation; nights from the Dexcom log.
            org.bolusai.next.ui.BasalStatusScreen(this, findViewById(R.id.screen_content), basal, zone, clock(),
                basalNightsReader ?: { now, window -> readDexcomScreen(applicationContext, now, windowMs = window).chart },
                { rememberScroll(); render() },
                // ADR 0123: the zone of now is noted before the nights are evaluated.
                { org.bolusai.next.zone.PhoneZones.observe(applicationContext, clock(), zone.id) },
                // ADR 0096: the suggestion of a basal change follows the switch of Ajustes → Cálculo.
                org.bolusai.next.basal.BasalAdjustmentInputs.settings(insulinProfile())).render(part)
            return
        }
        val state = (basal.state as? org.bolusai.basal.BasalLogRead.Available)?.state
        fun dose(id: String) = state?.doses?.firstOrNull { it.eventId == id }
        fun repaint() { rememberScroll(); render() }
        fun stored(outcome: BasalAppendOutcome?, targetId: String? = null, replacementId: String? = null) {
            if (outcome == null) { basal.edit = null; basal.rejection = null; basal.load() }
            else if (basal.applied(outcome)) {
                basal.edit = null
                // ADR 0110: the confirmation follows a correction of its dose and goes away when that dose is voided.
                if (targetId != null && basal.savedDoseId == targetId) basal.savedDoseId = replacementId
            }
            // A corrected or voided dose can change whether today's basal is noted (ADR 0051).
            syncReminder()
            repaint()
        }
        BasalScreen(this, findViewById(R.id.screen_content),
            BasalText.view(basal.state, zone, clock(), basal.shown, basal.dates), basal, zone,
            save = save@{
                val form = basal.form ?: return@save
                basal.edit = null
                when (val change = BasalEditing.read(form, null, zone)) {
                    is BasalChange.Invalid -> { basal.rejection = change.code; repaint() }
                    BasalChange.Unchanged -> repaint()
                    is BasalChange.Dose -> {
                        // The site is the one shown when «Guardar» is pressed (ADR 0050).
                        val site = SiteText.formChoice(InsulinKind.BASAL, sites.formChoice, sites.state)
                        // ADR 0104: the waking glucose of the same «Guardar» is the reading of the time of the dose.
                        val wake = if (form.withWake) org.bolusai.next.ui.BasalCheckIns.withDose(form.whenText, zone,
                            basal.state, basalReadings) else null
                        val outcome = basal.log.noteDose(form.eventId, change.unitsText, change.takenAtEpochMs,
                            change.effectiveDate, change.note)
                        if (basal.applied(outcome)) {
                            // The dose is stored; its site and its needle are separate notes, as in bolus_ai.
                            noteSite(InsulinKind.BASAL, site, form.eventId, change.takenAtEpochMs)
                            useNeedle(form.eventId)
                            sites.formChoice.remove(InsulinKind.BASAL)
                            syncReminder()
                            // The next dose is a new intent: a new id and the instant of now. Its units start blank
                            // (ADR 0077), so a second touch of «Guardar» cannot note the dose twice.
                            basal.form = BasalEditing.new(basalEventIds(), clock(), zone, withWake = form.withWake)
                            basal.savedDoseId = form.eventId
                            // The dose is stored first; a waking glucose that is not noted never undoes it.
                            basal.wakeNote = wake?.let {
                                val refused = (it as? org.bolusai.next.ui.WakeWithDose.Reading)?.prefill?.let { reading ->
                                    val noted = basal.log.noteCheckIn(basalEventIds(), reading.mgDlText,
                                        reading.measuredAtEpochMs, java.time.Instant.ofEpochMilli(reading.measuredAtEpochMs)
                                            .atZone(zone).toLocalDate().toString(), org.bolusai.basal.BasalEvent.CheckIn.SOURCE_DEXCOM)
                                    basal.load()
                                    // A stored waking glucose restarts the check-in form and may change «Estado basal».
                                    if (noted !is BasalAppendOutcome.Rejected) {
                                        basal.checkIn = null
                                        org.bolusai.next.basal.BasalStatusNotices.check(applicationContext)
                                    }
                                    (noted as? BasalAppendOutcome.Rejected)?.code
                                }
                                BasalText.withDoseSaved(it, refused, zone)
                            }
                            showSaved("basal:form")
                        } else repaint()
                    }
                }
            },
            edit = { entry ->
                basal.rejection = null
                basal.edit = dose(entry.eventId)?.let { BasalEditing.edit(it, basalEventIds(), zone) }
                repaint()
            },
            saveEdit = saveEdit@{
                val edit = basal.edit ?: return@saveEdit
                val original = edit.targetId?.let(::dose) ?: return@saveEdit stored(null)
                when (val change = BasalEditing.read(edit, original, zone)) {
                    is BasalChange.Invalid -> { basal.rejection = change.code; repaint() }
                    BasalChange.Unchanged -> { basal.edit = null; basal.rejection = null; repaint() }
                    is BasalChange.Dose -> stored(basal.log.correctDose(edit.eventId, original, change.unitsText,
                        change.takenAtEpochMs, change.effectiveDate, change.note), original.eventId, edit.eventId)
                }
            },
            cancel = { basal.edit = null; basal.rejection = null; repaint() },
            void = void@{
                val edit = basal.edit ?: return@void
                val target = edit.targetId?.let(::dose) ?: return@void stored(null)
                android.app.AlertDialog.Builder(this).setMessage(BasalText.voidQuestion(target, zone))
                    .setNegativeButton(BasalText.CANCEL, null)
                    .setPositiveButton(BasalText.CONFIRM) { _, _ ->
                        stored(basal.log.voidDose(basalEventIds(), target.eventId), target.eventId)
                    }
                    .show()
            },
            more = { basal.shown += BasalText.PAGE; repaint() },
            refresh = ::repaint,
            saveCheckIn = saveCheckIn@{
                val form = basal.checkIn ?: return@saveCheckIn
                when (val change = org.bolusai.next.ui.BasalCheckIns.read(form, zone)) {
                    is org.bolusai.next.ui.CheckInChange.Invalid -> {
                        basal.checkInRejection = change.code
                    }
                    is org.bolusai.next.ui.CheckInChange.CheckIn -> {
                        fun note() {
                            val outcome = basal.log.noteCheckIn(form.eventId, change.mgDlText, change.measuredAtEpochMs,
                                change.checkInDate, change.source)
                            basal.checkInRejection = (outcome as? BasalAppendOutcome.Rejected)?.code
                            basal.load()
                            if (outcome is BasalAppendOutcome.Rejected) return repaint()
                            basal.savedCheckInId = form.eventId
                            // The next check-in is a new intent: a new id, from the reading of then.
                            basal.checkIn = null
                            // ADR 0096: a noted waking glucose may change «Estado basal».
                            org.bolusai.next.basal.BasalStatusNotices.check(applicationContext)
                            showSaved("basal:wake")
                        }
                        // ADR 0109: a day that already has its waking glucose is never replaced without asking.
                        basal.load()
                        val noted = (basal.state as? org.bolusai.basal.BasalLogRead.Available)?.state
                            ?.wakeByDate?.get(change.checkInDate)
                        if (noted == null) return@saveCheckIn note()
                        android.app.AlertDialog.Builder(this)
                            .setMessage(BasalText.replaceWakeQuestion(noted, change, zone))
                            .setNegativeButton(BasalText.KEEP_WAKE, null)
                            .setPositiveButton(BasalText.REPLACE_WAKE) { _, _ -> note() }
                            .show()
                        return@saveCheckIn
                    }
                }
                repaint()
            },
            evaluate = { days ->
                basal.impact = org.bolusai.next.ui.BasalImpactReader.evaluate(basal.state, days, clock(), zone,
                    org.bolusai.next.zone.PhoneZones.observe(applicationContext, clock(), zone.id),
                    basalNightsReader ?: { now, window -> readDexcomScreen(applicationContext, now, windowMs = window).chart })
                repaint()
            },
            nowEpochMs = clock(),
            beforeSave = { box -> SitePicker.formRow(this, box, InsulinKind.BASAL, sites, "basal:site", siteFolds, ::repaint) },
            readings = basalReadings,
            rememberWake = { wakeChoice.save(it) },
            another = {
                basal.savedDoseId = null
                basal.wakeNote = null
                // The time of the form is the one of this touch, not the one of the dose before.
                basal.form = basal.form?.copy(whenText = HistoryEditing.whenText(clock(), zone))
                repaint()
            },
            anotherCheckIn = { basal.savedCheckInId = null; basal.checkIn = null; repaint() },
            // ADR 0081: the history lists the newest entries; older ones are searched by dates, as in Historial.
            recent = {
                basal.dates = null
                basal.choosingDates = false
                basal.searchRejection = null
                basal.shown = BasalText.PAGE
                repaint()
            },
            chooseDates = {
                if (!basal.choosingDates) {
                    val today = java.time.Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()
                    basal.fromText = HistoryEditing.dayText(basal.dates?.from ?: today.minusDays(6))
                    basal.toText = HistoryEditing.dayText(basal.dates?.to ?: today)
                    basal.choosingDates = true
                }
                repaint()
            },
            search = {
                val (dates, code) = HistoryEditing.dates(basal.fromText, basal.toText)
                basal.searchRejection = code
                if (dates != null) {
                    basal.dates = dates
                    basal.shown = BasalText.PAGE
                }
                repaint()
            },
            sync = { entry, parent ->
                renderEntrySync(entry.eventId, org.bolusai.next.ui.ExternalSyncTargets.basal(entry.eventId), !entry.voided, parent)
            },
        ).render(part)
    }

    /**
     * ADR 0051: the basal reminder of Basal, a form with one «Guardar». Saving sets or cancels the local alarm; the
     * notice itself is shown by the receiver, never here.
     */
    private fun renderReminder() {
        fun repaint() { rememberScroll(); render() }
        ReminderCard(this, findViewById(R.id.screen_content), reminder, noticesAllowed(),
            save = {
                when (val change = ReminderText.read(reminder.typed.orEmpty())) {
                    is ReminderChange.Invalid -> { reminder.saved = false; reminder.rejection = change.code }
                    is ReminderChange.Time -> {
                        reminder.rejection = reminder.store.save(change.time)
                        reminder.saved = reminder.rejection == null
                        reminder.load()
                        if (reminder.saved) reminder.typed = null
                        syncReminder()
                    }
                }
                repaint()
            },
            allowNotices = ::allowNotices,
        ).render()
    }

    /** ADR 0051: sets the next alarm of the basal reminder from what is stored, or cancels it. */
    private fun syncReminder() {
        BasalReminder.sync(this, clock(), reminder.store, basal.log.read())
    }

    /**
     * ADR 0061: «Resumen de la noche», the last ended night from the local Dexcom readings and the form of its daily
     * notice, with one «Guardar». The summary is read on entering the screen and again when another night has ended.
     * Nothing is sent and no action of treatment is offered.
     */
    /** ADR 0126: the curve of the night the summary is about, read once per night shown. */
    private var nightReadings: Pair<String, org.bolusai.next.ui.GlucoseChartPlot?>? = null

    private fun nightChart(night: org.bolusai.basal.MorningNight, now: Long, zone: java.time.ZoneId): org.bolusai.next.ui.GlucoseChartPlot? {
        if (night !is org.bolusai.basal.MorningNight.Summarized) return null
        nightReadings?.takeIf { it.first == night.date }?.let { return it.second }
        val window = now - night.fromEpochMs
        val series = (morningReadingsReader?.invoke(now, window) ?: readDexcomScreen(applicationContext, now, windowMs = window).chart)
            as? org.bolusai.dexcomg7.GlucoseChartPresentation.Series
        val plot = series?.copy(toEpochMs = night.toEpochMs, points = series.points.filter { it.measuredAtEpochMs < night.toEpochMs },
            gaps = series.gaps.filter { it.toEpochMs <= night.toEpochMs })
            ?.let { GlucoseChartBlock.view(it, zone, windowMs = night.toEpochMs - night.fromEpochMs)?.plot }
        nightReadings = night.date to plot
        return plot
    }

    private fun renderMorning() {
        if (morning.state == null) morning.load()
        fun repaint() { rememberScroll(); render() }
        val zone = java.time.ZoneId.systemDefault()
        val now = clock()
        val view = morning.view?.takeIf { it.night.date == MorningNightWindow.lastEnded(now, zone).date }
            ?: MorningSummaryReader.view(now, zone,
                morningReadingsReader ?: { at, window -> readDexcomScreen(applicationContext, at, windowMs = window).chart },
                basal.log.read(),
                (morning.state as? MorningSummaryRead.Available)?.thresholds ?: MorningThresholds.NONE)
                .also { morning.view = it }
        MorningSummaryScreen(this, findViewById(R.id.screen_content), morning, view, zone, noticesAllowed(),
            curve = nightChart(view.night, now, zone),
            save = {
                when (val change = MorningSummaryText.read(morning.typed ?: MorningSummaryForm())) {
                    is MorningSummaryChange.Invalid -> { morning.saved = false; morning.rejection = change.code }
                    is MorningSummaryChange.Settings -> {
                        morning.rejection = morning.store.save(change.time, change.thresholds)
                        morning.saved = morning.rejection == null
                        morning.load()
                        // The summary is built again with the rules just saved.
                        if (morning.saved) { morning.typed = null; morning.view = null }
                        syncMorning()
                    }
                }
                repaint()
            },
            allowNotices = ::allowNotices,
        ).render()
    }

    /** ADR 0061: sets the next alarm of the morning summary from what is stored, or cancels it. */
    private fun syncMorning() {
        MorningSummaryNotices.sync(this, clock(), morning.store)
    }

    private fun noticesAllowed(): Boolean =
        getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED)

    /** Android shows its permission dialog once; after that the button opens the notification settings. */
    private fun allowNotices() {
        if (Build.VERSION.SDK_INT >= 33 && !mfpNoticesAsked &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            mfpNoticesAsked = true
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0)
        } else {
            openSystemSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
    }

    /**
     * ADR 0050: notes [site] (an id of [kind], or null for none) as the site of the dose [doseEventId], once the dose is
     * stored. Its id derives from the dose, so a retry replays. A rejection is shown; the dose stays stored.
     */
    private fun noteSite(kind: InsulinKind, site: String?, doseEventId: String, usedAtEpochMs: Long) {
        val parsed = site?.let { InjectionSites.parse(kind, it) } ?: return
        sites.applied(sites.log.noteWithDose("s-$doseEventId", kind, parsed, usedAtEpochMs, doseEventId))
    }

    /**
     * ADR 0052: one needle less for the dose [doseEventId], as bolus_ai after a bolus or a basal, and the local notice
     * when fewer remain than the user's threshold. The dose stays stored whatever happens here.
     */
    private fun useNeedle(doseEventId: String) {
        val outcome = supplies.log.use(SupplyItem.NEEDLES, doseEventId)
        if (outcome is SupplyAppendOutcome.Rejected &&
            outcome.code != org.bolusai.supplies.SupplyCodes.UNAVAILABLE_IN_INSTRUMENTATION) {
            supplies.rejection = outcome.code
        }
        supplies.load()
        val day = java.time.Instant.ofEpochMilli(clock()).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
        SupplyNotifier.notifyIfLow(this, supplies.log, SupplyItem.NEEDLES, day)
    }

    /** ADR 0050: «Mapa corporal», the last and next sites of each kind; a point marked is saved with one «Guardar». */
    private fun renderBodyMap() {
        if (sites.state == null) sites.load()
        fun repaint() { rememberScroll(); render() }
        BodyMapScreen(this, findViewById(R.id.screen_content), sites, java.time.ZoneId.systemDefault(),
            save = save@{ kind ->
                val site = sites.mapChoice[kind]?.let { InjectionSites.parse(kind, it) } ?: return@save
                if (sites.applied(sites.log.markLast(siteEventIds(), kind, site))) {
                    sites.mapChoice.remove(kind)
                    sites.saved = kind
                } else sites.saved = null
                repaint()
            },
            repaint = ::repaint,
        ).render()
    }

    /** ADR 0058: Ajustes → Apariencia; «Guardar» stores the theme and recreates the activity in it, on Ajustes. */
    private fun renderAppearance() {
        val saved = ThemePreference.read(this)
        AppearanceScreen(this, findViewById(R.id.screen_content), saved, themeDraft ?: saved,
            choose = { themeDraft = it; rememberScroll(); render() },
            save = { choice ->
                if (ThemePreference.save(this, choice)) {
                    themeDraft = null
                    recreate()
                }
            },
        ).render()
    }

    /** ADR 0132: Ajustes → Bloqueo; the wallpaper itself is put, and taken away, in the system's own screen. */
    private fun renderLockScreen() {
        val saved = org.bolusai.next.lockscreen.StoredLockScreenChoice.read(this)
        org.bolusai.next.ui.LockScreenScreen(this, findViewById(R.id.screen_content), saved, lockScreenDraft ?: saved,
            on = org.bolusai.next.lockscreen.LockScreenWallpaper.isOn(this),
            edit = { lockScreenDraft = it; rememberScroll(); render() },
            save = { choice ->
                if (org.bolusai.next.lockscreen.StoredLockScreenChoice.save(this, choice)) {
                    lockScreenDraft = null
                    org.bolusai.next.lockscreen.LockScreenGlucose.refresh()
                }
                rememberScroll()
                render()
            },
            openChooser = {
                try {
                    startActivity(org.bolusai.next.lockscreen.LockScreenWallpaper.chooser(this))
                } catch (_: android.content.ActivityNotFoundException) {
                    android.widget.Toast.makeText(this, R.string.lock_screen_no_chooser, android.widget.Toast.LENGTH_LONG).show()
                }
            },
        ).render()
    }

    /** ADR 0131: what the data take, measured once per visit and outside the screen's thread. Null: not measured yet. */
    private var storage: java.util.Optional<org.bolusai.next.status.StorageUse>? = null
    private var storageAsked = false

    private fun renderStorage() {
        storageReader?.let { storage = java.util.Optional.ofNullable(it()) }
        if (storage == null && !storageAsked) {
            storageAsked = true
            Thread {
                val read = java.util.Optional.ofNullable(org.bolusai.next.status.StorageUse.read(applicationContext))
                runOnUiThread {
                    storage = read
                    if (!isDestroyed && navigation.current == Destination.SETTINGS) { rememberScroll(); render() }
                }
            }.start()
        }
        org.bolusai.next.ui.StorageCard(this, findViewById(R.id.screen_content), storage != null, storage?.orElse(null)).render()
    }

    /** ADR 0070: Ajustes → Datos; the copy and the file to restore are chosen in the system picker, never uploaded. */
    private fun renderData() {
        // Once: every finished read repaints this screen, so asking again here would repaint without end.
        if (!backup.loadRequested) backup.load()
        LocalBackupScreen(this, findViewById(R.id.screen_content), backup.view, java.time.ZoneId.systemDefault(),
            export = {
                val day = java.time.Instant.ofEpochMilli(clock()).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                backupExport.launch("bolus-ai-next-copia-$day.json")
            },
            choose = { backupChoose.launch(arrayOf("*/*")) },
            restore = backup::restore,
            cancel = backup::cancel,
        ).render()
        // ADR 0116: once too; later looks (a reading, a copy that ends) repaint through AutoBackups.changed.
        if (AutoBackups.view.read == null) AutoBackups.load(this)
        org.bolusai.next.ui.AutoBackupCard(this, findViewById(R.id.screen_content), AutoBackups.view, java.time.ZoneId.systemDefault(),
            choose = { autoBackupChoose.launch(org.bolusai.next.ui.AutoBackupText.FILE_NAME) },
            retry = { AutoBackups.retry(applicationContext) },
            turnOff = { AutoBackups.turnOff(applicationContext) },
        ).render()
        renderStorage()
    }

    /**
     * ADR 0070: the restored files are in place but the open stores of this process still point at the ones moved
     * aside, so Next starts again in a new process before anything else is read or written.
     */
    private fun restartAfterRestore() {
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Runtime.getRuntime().exit(0)
    }

    /**
     * ADR 0059: bolus_ai's «Comprobar ISF». «Ejecutar análisis» reads the dose ledger, the meal log, the readings of the
     * Dexcom log and the calculation settings again, runs the candidate rule of the single engine and keeps the run in
     * «Últimos análisis». It shows a check: nothing here writes a setting, a dose or anything outside this phone.
     * ADR 0073: the run also stores the suggestions it gives, listed below in «Sugerencias de ISF»; only «Aceptar» of
     * one of them writes the calculation settings, through the settings' own save and use.
     * ADR 0074: the «Autosens» card at the end computes the Autosens of this instant on «Calcular ahora» and only shows it.
     */
    private fun renderIsfCheck() {
        fun repaint() { rememberScroll(); render() }
        // The read-only profile read of Inicio (ADR 0036): by the time «Ejecutar análisis» is pressed it has answered.
        insulinProfile()
        // ADR 0128: first and folded, so the lists of the analysis below never bury it.
        org.bolusai.next.ui.ReviewLimitsScreen(this, findViewById(R.id.screen_content), reviewLimits) {
            reviewLimits.save()
            repaint()
        }.render()
        val runs = isfRunStore(applicationContext)
        // Days and hours are shown where the profile's schedules are written; the phone's zone only without one.
        val zone = (org.bolusai.next.application.IsfCheckInputs.zone(profile.gate)
            as? org.bolusai.engine.candidate.Input.Provided)?.value ?: java.time.ZoneId.systemDefault()
        val suggestionRead = isfSuggestionStore(applicationContext).use { it.read() }
        val suggestedKeys = (suggestionRead as? org.bolusai.next.suggestions.IsfSuggestionRead.Available)?.pending
            ?.map { it.bucketKey }?.toSet().orEmpty()
        fun <T> suggestionActions(block: (org.bolusai.next.suggestions.IsfSuggestionActions) -> T): T =
            isfSuggestionStore(applicationContext).use { store ->
                block(org.bolusai.next.suggestions.IsfSuggestionActions(store, isfSuggestionIds, clock))
            }
        org.bolusai.next.ui.IsfCheckScreen(this, findViewById(R.id.screen_content), isfCheck,
            org.bolusai.next.ui.IsfCheckText.view(isfCheck.result, zone, suggestedKeys),
            runs.read().map { org.bolusai.next.ui.IsfCheckText.run(it, zone) },
            choose = { isfCheck.days = it; repaint() },
            run = {
                val now = clock()
                doseHistory.load()
                mealLog.load()
                val window = org.bolusai.next.application.IsfCheckInputs.glucoseWindowMs(isfCheck.days)
                val chart = isfCheckReader?.invoke(now, window) ?: readDexcomScreen(applicationContext, now, windowMs = window).chart
                val result = org.bolusai.next.application.IsfCheckInputs.run(now, isfCheck.days, profile.gate,
                    doseHistory.state, mealLog.state, chart)
                isfCheck.result = result
                isfCheck.eventsOpen = false
                isfCheck.runStored = org.bolusai.next.ui.IsfRun.of(result)?.let(runs::add) ?: true
                // ADR 0073: run on this screen, so its new suggestions are shown here and never as a notice.
                val generation = suggestionActions { it.generate(result) }
                isfSuggestions.generationFailure = generation.storeFailure
                    ?.let(org.bolusai.next.ui.IsfSuggestionText::generationFailure)
                isfSuggestions.outcome = null
                repaint()
            },
            close = { isfCheck.result = null; isfCheck.runStored = true; repaint() },
            toggledEvents = { isfCheck.eventsOpen = it },
        ).render()
        org.bolusai.next.ui.IsfSuggestionScreen(this, findViewById(R.id.screen_content), isfSuggestions,
            org.bolusai.next.ui.IsfSuggestionText.view(suggestionRead, zone, isfSuggestions),
            accept = { id ->
                val outcome = suggestionActions { it.accept(id, profile.profiles, profileOperationIds ?: AndroidOperationIds) }
                val text = org.bolusai.next.ui.IsfSuggestionText.outcome(outcome)
                if (outcome is org.bolusai.next.suggestions.IsfAcceptOutcome.Refused && outcome.suggestion != null) {
                    isfSuggestions.notices[id] = text
                } else {
                    isfSuggestions.notices.remove(id)
                    isfSuggestions.outcome = text
                    org.bolusai.next.suggestions.IsfSuggestionNotices.cancel(this, id)
                }
                // A new settings version was saved: Ajustes → Cálculo and every calculation read it from now on.
                if (outcome is org.bolusai.next.suggestions.IsfAcceptOutcome.Accepted ||
                    outcome is org.bolusai.next.suggestions.IsfAcceptOutcome.SavedButNotMarked) profile.reloadStored()
                repaint()
            },
            discard = { id ->
                val result = suggestionActions { it.discard(id) }
                isfSuggestions.notices.remove(id)
                isfSuggestions.outcome = org.bolusai.next.ui.IsfSuggestionText.discarded(result)
                if (result !is org.bolusai.next.suggestions.IsfSuggestionResolve.Failed) {
                    org.bolusai.next.suggestions.IsfSuggestionNotices.cancel(this, id)
                }
                repaint()
            },
        ).render()
        // ADR 0074: the Autosens of this instant, as bolus_ai's «Ratio Actual»; it shows, never applies or stores.
        org.bolusai.next.ui.AutosensCheckScreen(this, findViewById(R.id.screen_content), autosensCheck, zone,
            run = {
                val now = clock()
                doseHistory.load()
                mealLog.load()
                basal.load()
                autosensCheck.settings = AutosensInputs.settings(profile.gate)
                autosensCheck.run = AutosensInputs.run(now, profile.gate, doseHistory.state, mealLog.state, basal.state,
                    autosensChart(now))
                repaint()
            },
        ).render()
    }

    /**
     * ADR 0052 and ADR 0118: «Suministros» as a form; «Guardar» stores the counts, thresholds and dates that changed, all
     * together, and the expiry notices look again. Nothing of this reaches Bolo.
     */
    private fun renderSupplies() {
        if (supplies.state == null) supplies.load()
        fun repaint() { rememberScroll(); render() }
        fun today() = java.time.Instant.ofEpochMilli(clock()).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        fun lookAgain() { org.bolusai.next.supplies.SupplyExpiryNotices.check(applicationContext); repaint() }
        SuppliesScreen(this, findViewById(R.id.screen_content), supplies, noticesAllowed(), today(), ::repaint,
            startNew = { item -> supplies.startNew(item, today()) { supplyEventIds() }; lookAgain() },
            save = { supplies.save(today()) { supplyEventIds() }; lookAgain() },
            allowNotices = ::allowNotices,
        ).render()
    }

    /**
     * ADR 0060: «Estadísticas». A period button reads the readings of that period; «Guardar» stores the limits. Nothing
     * here enters a calculation, and nothing is sent anywhere.
     */
    private fun renderStatistics() {
        if (glucoseStats.chart == null) loadGlucoseStats()
        fun repaint() { rememberScroll(); render() }
        org.bolusai.next.ui.GlucoseStatsScreen(this, findViewById(R.id.screen_content), glucoseStats,
            java.time.ZoneId.systemDefault(),
            choose = { window ->
                glucoseStats.window = window
                loadGlucoseStats()
                repaint()
            },
            save = { glucoseStats.save(); repaint() },
        ).render()
    }

    /** The readings of the chosen period from the local Dexcom log, as the charts present them, and the stored limits. */
    private fun loadGlucoseStats() = glucoseStats.load(clock(),
        glucoseStatsReader ?: { now, window -> readDexcomScreen(applicationContext, now, windowMs = window).chart })

    /**
     * ADR 0024: the test calculation reads the profile state already loaded for Bolo, the meal selection and the
     * reading shown on screen, and runs the single engine. Nothing is recorded, confirmed or sent. ADR 0025: the limits
     * shown and used are those of the same profile version.
     */
    private fun renderTestCalculation() {
        if (doseHistory.state == null) doseHistory.load()
        if (mealLog.state == null) mealLog.load()
        if (modes.state == null) modes.load()
        // ADR 0039: Bolo starts from Dexcom when it can answer, until the user chooses. ADR 0088: the IOB is the
        // ledger's whenever it computes; it is never chosen.
        testCalculation.preselect(
            (dexcomReading.state as? LatestReadingPresentation.Reading)?.freshnessAt(clock()) ==
                org.bolusai.dexcomg7.ReadingFreshness.CURRENT,
            when (meals.selection) {
                null -> null
                org.bolusai.meals.MealSelection.Missing -> false
                else -> true
            })
        // Owner decision 2026-12-05: a result whose reading, meal, doses or settings changed is not left discarded for
        // the user to ask again; Bolo calculates again with what is current, and the result says so.
        if (testCalculation.invalidateIfChanged(bolusDependencies(clock()))) calculateBolus(recalculated = true)
        TestCalculationScreen(this, findViewById(R.id.screen_content), testCalculation,
            (dexcomReading.state as? LatestReadingPresentation.Reading)?.freshnessAt(clock()) ==
                org.bolusai.dexcomg7.ReadingFreshness.CURRENT, TestCalculation.profile(profile.gate),
            meals.selection is org.bolusai.meals.MealSelection.Reviewed,
            dual = TestCalculation.dual(profile.gate, testCalculation.form, meals.selection, doseHistory.state),
            delivery = delivery(),
            now = clock,
            calculate = {
                calculateBolus(recalculated = false)
                focusCalculationUntil = 0L
                rememberScroll()
                // ADR 0108: the result is a screen of its own; the form keeps its place for the way back.
                if (testCalculation.result != null) {
                    bolusFormScroll = scrollPositions[Destination.BOLUS.route] ?: 0
                    scrollPositions[Destination.BOLUS.route] = 0
                }
                render()
            },
            changed = { rememberScroll(); render() },
            segmentMinute = TestCalculation.segmentMinute(profile.gate, clock(), testCalculation.form),
            afterResult = ::renderWithBolus,
            coverageLines = MealCoverageText.lines(MealCoverage.state(meals.selection, doseHistory.state)) +
                listOfNotNull(org.bolusai.plate.PlateRules.plateOf(selectedMealId())?.let { plate.state?.closed?.get(it) }
                    ?.let { org.bolusai.next.ui.PlateText.dosedBefore(it, clock(), java.time.ZoneId.systemDefault()) }),
            afterTotal = ::renderDoseRegister,
            modes = org.bolusai.next.ui.ModesSection(modes.state, modes.rejection, java.time.ZoneId.systemDefault(),
                setSick = { on -> switchMode { modes.setSick(on, it) } },
                setAlcohol = { on -> switchMode { modes.setAlcohol(on, it) } }),
            dexcomAge = { TestCalculation.dexcomGlucoseAge(dexcomReading.state, it) },
            iobSource = org.bolusai.next.application.FallbackIob.source(clock(), profile.gate, doseHistory.state),
            // ADR 0087: read again at every repaint, Bolo's tick included, so the warnings are those of the instant.
            insulinLeft = activityLane().plot?.insulin.orEmpty(),
            safety = { at ->
                org.bolusai.next.application.BolusSafetyInputs.evaluate(at, bolusSafetyChart(at), testCalculation.request,
                    testCalculation.result)
            },
            // ADR 0107: a dose noted in the last 90 minutes suggests declaring the addition; nothing is declared here.
            backToForm = ::backToBolusForm,
            // ADR 0113
            rescue = { startActivity(org.bolusai.next.rescue.RescueActivity.intent(this, null)) },
            chosenMeal = (meals.selection as? org.bolusai.meals.MealSelection.Reviewed)?.snapshot,
            additionHintMinute = org.bolusai.next.application.MealAdditionHint
                .doseAt(clock(), doseHistory.state, testCalculation.form)?.let {
                    val local = java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault())
                    local.hour * 60 + local.minute
                },
            // ADR 0120: worked out from the settings already in memory; it never enters the request.
            zoneLine = org.bolusai.next.zone.ZoneText.bolusLine(
                org.bolusai.next.zone.PhoneZone.compare(profile.gate, clock()), testCalculation.form.mealTimeDeclared),
            openZone = ::openZoneSetting,
        ).render()
        // Without a result only the cause of a note that was not stored is left to say.
        if (testCalculation.result == null) renderDoseRegister(findViewById(R.id.screen_content))
    }

    /**
     * ADR 0125: «Calculadora de emergencia». Only the settings in use propose its ratios and limits; without them every
     * field is typed. No register, reading or network takes part.
     */
    private fun renderManual() {
        org.bolusai.next.ui.EmergencyScreen(this, findViewById(R.id.screen_content), emergency,
            org.bolusai.next.application.EmergencyCalculation.proposed(TestCalculation.profile(profile.gate),
                TestCalculation.localMinute(profile.gate, clock())),
            now = clock,
            changed = { rememberScroll(); render() },
            rescue = { startActivity(org.bolusai.next.rescue.RescueActivity.intent(this, null)) },
        ).render()
    }

    /**
     * What a Bolo result depends on at [atEpochMs], built once for the repaint and for Bolo's tick (ADR 0084), so both
     * apply the same [TestCalculationModel.invalidateIfChanged] to the same inputs.
     */
    private fun bolusDependencies(atEpochMs: Long): org.bolusai.next.application.TestCalculationDependencies {
        val modeState = org.bolusai.next.application.TemporaryModeInputs.state(modes.state)
        return TestCalculation.dependencies(profile.gate, meals.selection, dexcomReading.state, testCalculation.form,
            doseHistory.state, AutosensInputs.dependencies(profile.gate, mealLog.state, basal.state),
            modeState?.activeAt(atEpochMs), sickTdd(atEpochMs, modeState), atEpochMs)
    }

    /**
     * Runs the single engine with the inputs of this instant and keeps the result in memory (ADR 0024). Nothing is
     * recorded or sent. [recalculated] marks a result Bolo computed again by itself after an input changed.
     */
    private fun calculateBolus(recalculated: Boolean) {
        val now = clock()
        // ADR 0028: read the ledger at calculation time, so the IOB uses what is stored now.
        doseHistory.load()
        val doses = doseHistory.state
        // ADR 0074: with Autosens on, its registers are read now too and the hybrid ratio enters the request; off or
        // unknown, nothing more is read and the request is exactly the one of before.
        val autosens = if (AutosensInputs.settings(profile.gate) is org.bolusai.profile.AutosensProfile.On) {
            mealLog.load()
            basal.load()
            AutosensInputs.run(now, profile.gate, doses, mealLog.state, basal.state, autosensChart(now))
        } else null
        // ADR 0079: the modes are read now; unknown modes calculate nothing, the cause is shown by the switches.
        modes.load()
        val modeState = org.bolusai.next.application.TemporaryModeInputs.state(modes.state) ?: run {
            modes.rejection = org.bolusai.next.application.TemporaryModeInputs.unknownCause(modes.state)
            testCalculation.discard()
            return
        }
        val sickTdd = sickTdd(now, modeState)
        val temporaryModes = org.bolusai.next.application.TemporaryModeInputs.modes(now, modeState, testCalculation.form,
            { checkNotNull(sickTdd) }, doses)
        val request = TestCalculation.request(now, profile.gate, meals.selection, dexcomReading.state,
            testCalculation.form, doses, AutosensInputs.adjustment(autosens), temporaryModes)
        // ADR 0088: the ledger IOB the request used, kept for its breakdown and audit; a typed fallback has none.
        val iobSource = org.bolusai.next.application.FallbackIob.source(now, profile.gate, doses)
        val typedIob = org.bolusai.next.application.FallbackIob.typed(iobSource, testCalculation.form.iobUnits)
        val iobRequest = if (typedIob == null) iobSource.request else null
        val result = TestCalculation.calculate(request)
        testCalculation.store(result, now, TestCalculation.dependencies(
            profile.gate, meals.selection, dexcomReading.state, testCalculation.form, doses,
            AutosensInputs.dependencies(profile.gate, mealLog.state, basal.state), modeState.activeAt(now), sickTdd, now),
            iobRequest?.let { iobSource.result }, request, iobRequest, recalculated,
            // ADR 0069: the wait is worked out with the same reading, form and result, also when Bolo recalculates.
            TestCalculation.preBolus(profile.gate, dexcomReading.state, testCalculation.form, request, result,
                insulinInUse.inUse()), autosens,
            typedIob)
    }

    /**
     * ADR 0079: the TDD of a sick-day supplement with sick mode on, from the settings or the dose and basal logs read
     * now; null with sick mode off, when nothing more is read.
     */
    private fun sickTdd(now: Long, state: org.bolusai.next.application.TemporaryModeState?):
        org.bolusai.engine.candidate.Input<org.bolusai.engine.candidate.SickDayTdd>? {
        if (state?.sickOn != true) return null
        if (basal.state == null) basal.load()
        return AutosensInputs.sickDayTdd(now, profile.gate, doseHistory.state, basal.state)
    }

    /**
     * ADR 0079: a switch of Bolo is stored at once; then the reminder of sick mode follows it and Bolo calculates again
     * if it had a result. Its cause, if it could not be stored, is shown next to the switches.
     */
    private fun switchMode(change: (Long) -> Boolean) {
        val now = clock()
        val stored = change(now)
        modes.state?.let { org.bolusai.next.modes.SickReminder.sync(this, now, it) }
        if (stored && testCalculation.result != null) calculateBolus(recalculated = true)
        rememberScroll()
        render()
    }

    /** ADR 0079: Inicio says which mode is on and since or until when; a touch opens Bolo, where they are switched. */
    private fun renderModesStatus() {
        modes.load()
        val content = findViewById<LinearLayout>(R.id.screen_content)
        org.bolusai.next.ui.TemporaryModeText.homeLines(modes.state, clock(), java.time.ZoneId.systemDefault())
            .forEach { (tag, line) ->
                org.bolusai.next.ui.FormKit(this).views.secondary(content, line, tag, true) { open(Destination.BOLUS) }
            }
    }

    /**
     * ADR 0087: the readings Bolo's safety warnings read, as the Dexcom chart shows them. A log that cannot be read is
     * a cause of the warning, never an empty list.
     */
    private fun bolusSafetyChart(now: Long): GlucoseChartPresentation = try {
        bolusSafetyReader?.invoke(now, org.bolusai.next.application.BolusSafetyInputs.READINGS_WINDOW_MS)
            ?: readDexcomScreen(applicationContext, now, windowMs = org.bolusai.next.application.BolusSafetyInputs.READINGS_WINDOW_MS).chart
    } catch (_: RuntimeException) {
        GlucoseChartPresentation.Unavailable(org.bolusai.dexcomg7.NoReadingCause.LOG_UNREADABLE, null)
    }

    /** ADR 0074: the readings Autosens reads, as the Dexcom chart shows them: its 24 h and 15 min. */
    private fun autosensChart(now: Long): GlucoseChartPresentation =
        autosensReader?.invoke(now, AutosensInputs.READINGS_WINDOW_MS)
            ?: readDexcomScreen(applicationContext, now, windowMs = AutosensInputs.READINGS_WINDOW_MS).chart

    /**
     * ADR 0074: bolus_ai's Autosens advisor, which Legacy runs after a bolus is saved. With Autosens on, the local
     * Autosens of this instant is computed again from the registers and, out of the noise, one ISF suggestion is stored
     * and notified. It runs after the dose is stored and the screen repainted; whatever it does or fails is written to
     * the technical log only, never shown as a problem of the dose.
     */
    private fun autosensAdvisorAfterDose() {
        findViewById<View>(R.id.screen_content).post {
            val now = clock()
            val outcome = try {
                val settings = AutosensInputs.settings(profile.gate) as? org.bolusai.profile.AutosensProfile.On
                    ?: return@post
                doseHistory.load()
                mealLog.load()
                val local = org.bolusai.engine.autosens.LocalAutosens.calculate(AutosensInputs.local(now, profile.gate,
                    settings, doseHistory.state, mealLog.state, autosensChart(now)))
                isfSuggestionStore(applicationContext).use { store ->
                    org.bolusai.next.suggestions.AutosensAdvisorTrigger.run(
                        org.bolusai.next.suggestions.IsfSuggestionActions(store, isfSuggestionIds, clock), store,
                        profile.gate, local) { org.bolusai.next.suggestions.IsfSuggestionNotices.notifySuggestion(this, it) }
                }
            } catch (_: RuntimeException) {
                org.bolusai.next.suggestions.AutosensAdvisorOutcome.Failed(
                    org.bolusai.next.suggestions.AutosensAdvisorTrigger.RUN_FAILED)
            }
            TechnicalLog.record(applicationContext, org.bolusai.status.DiagnosticSources.AUTOSENS_ADVISOR, when (outcome) {
                is org.bolusai.next.suggestions.AutosensAdvisorOutcome.Inserted -> org.bolusai.status.DiagnosticOutcome.OK
                is org.bolusai.next.suggestions.AutosensAdvisorOutcome.Skipped -> org.bolusai.status.DiagnosticOutcome.SKIPPED
                is org.bolusai.next.suggestions.AutosensAdvisorOutcome.Failed -> org.bolusai.status.DiagnosticOutcome.FAILED
            }, outcome.code, now)
        }
    }

    /**
     * ADR 0047: Historial starts the dose and meal logs and notes a dose or a meal given now; Historial itself lists,
     * edits and voids them (ADR 0045). Every append is confirmed explicitly, uses one event id per intent and is stored
     * durably before the screen repaints. Nothing is synchronised or sent anywhere.
     */
    private fun renderLogNotes() {
        fun repaint() { rememberScroll(); render() }
        fun confirmed(question: String, append: () -> Unit) {
            android.app.AlertDialog.Builder(this).setMessage(question)
                .setNegativeButton(DoseHistoryText.CANCEL, null)
                .setPositiveButton(DoseHistoryText.CONFIRM) { _, _ -> append(); repaint() }.show()
        }
        val content = findViewById<LinearLayout>(R.id.screen_content)
        DoseNotesScreen(this, content, doseHistory,
            start = {
                val eventId = doseEventIds()
                confirmed(DoseHistoryText.START_QUESTION) { doseHistory.applied(doseHistory.log.startTracking(eventId)) }
            },
            note = { typed ->
                when (val parsed = DecimalInputs.parse(typed)) {
                    is DecimalInput.Valid -> {
                        val eventId = doseEventIds()
                        val insulin = insulinInUse.inUse()
                        confirmed(DoseHistoryText.noteQuestion(parsed.value.text, insulin)) {
                            if (doseHistory.applied(doseHistory.log.noteDose(eventId, parsed.value.text, DoseOrigin.USER_NOTE,
                                    null, modes = doseModesNow(), insulin = insulin))) doseHistory.typedUnits = ""
                        }
                    }
                    else -> {
                        doseHistory.applied(AppendOutcome.Rejected("dose_ledger.units_missing_or_invalid"))
                        repaint()
                    }
                }
            },
            folds = history.folds,
        ).render()
        MealNotesScreen(this, content, mealLog,
            start = {
                val eventId = mealEventIds()
                confirmed(MealLogText.START_QUESTION) { mealLog.applied(mealLog.log.startTracking(eventId)) }
            },
            note = {
                val note = MealLogText.note(mealLog.typedCarbs, mealLog.typedFiber, mealLog.typedFat, mealLog.typedProtein)
                if (note == null) {
                    mealLog.applied(MealAppendOutcome.Rejected(MealLogText.INVALID))
                    repaint()
                } else {
                    val eventId = mealEventIds()
                    confirmed(MealLogText.noteQuestion(note)) {
                        if (mealLog.applied(mealLog.log.noteMeal(eventId, note, modes = mealModesNow()))) mealLog.clearTyped()
                    }
                }
            },
            folds = history.folds,
        ).render()
        exerciseScreen(::repaint).renderNotes(history.folds)
    }

    /**
     * ADR 0028: the local dose ledger under the test calculation. Every append is confirmed explicitly, uses one event
     * id per intent and is stored durably before the screen repaints. Nothing is synchronised or sent anywhere.
     */
    /** ADR 0038: how the stored result is delivered, with the dual settings of the profile; null without a total. */
    private fun delivery(): BolusDelivery? {
        val request = testCalculation.request ?: return null
        val result = testCalculation.result ?: return null
        return DualDelivery.resolve(request, result, DualDelivery.settings(profile.gate))
    }

    /** Reads the dual plans; ADR 0091: the reminder checks the record on its own worker and sets its alarm. */
    private fun loadDualPlans() {
        dualPlans.load()
        DualReminder.check(this)
    }

    /**
     * ADR 0038: the pending second dose in Inicio. Giving it notes a dose in the ledger and then closes the plan;
     * cancelling closes it without insulin. Both are confirmed explicitly. Until then the planned dose is in no IOB.
     */
    private fun renderSecondDose() {
        val failed = dualPlans.state as? org.bolusai.insulin.DualPlanRead.Failed
        // In instrumentation without a synthetic record nothing is shown; a real unreadable record says so.
        if (failed != null && failed.code != org.bolusai.insulin.DualPlanCodes.UNAVAILABLE_IN_INSTRUMENTATION) {
            findViewById<LinearLayout>(R.id.screen_content).addView(TextView(this).apply {
                text = DualText.unreadable(failed.code)
                tag = "dual:unreadable"
                setTextColor(getColor(R.color.error_text))
            })
            return
        }
        val plan = DualDelivery.pending(dualPlans.state, clock()) ?: return
        fun confirmed(question: String, run: () -> Unit) {
            android.app.AlertDialog.Builder(this).setMessage(question)
                .setNegativeButton(DoseHistoryText.CANCEL, null)
                .setPositiveButton(DoseHistoryText.CONFIRM) { _, _ ->
                    run()
                    doseHistory.load()
                    loadDualPlans()
                    rememberScroll()
                    render()
                }.show()
        }
        fun close(outcome: DualPlanOutcome, secondDose: String?) {
            val closed = dualPlans.store.append(DualPlanEvent.Closed(doseEventIds(), clock(), writer(), plan.opened.eventId,
                outcome, secondDose))
            dualPlans.rejection = (closed as? AppendOutcome.Rejected)?.code
        }
        val secondKey = "second:${plan.opened.eventId}"
        SecondDoseScreen(this, findViewById(R.id.screen_content), plan, clock(), java.time.ZoneId.systemDefault(),
            dualPlans.rejection,
            give = { typed ->
                // ADR 0064: the amount given is noted and the planned one is kept apart; a dual plan is never edited.
                when (val parsed = GivenDose.parse(typed)) {
                    is GivenDose.Parsed.Invalid -> { dualPlans.rejection = parsed.code; rememberScroll(); render() }
                    is GivenDose.Parsed.Valid -> insulinInUse.inUse().let { insulin ->
                        confirmed(DualText.giveQuestion(parsed.unitsText, insulin)) {
                            val doseId = doseEventIds()
                            val noted = doseHistory.log.noteDose(doseId, parsed.unitsText, DoseOrigin.USER_NOTE, null,
                                calculatedUnitsText = plan.opened.laterUnitsText, modes = doseModesNow(), insulin = insulin)
                            // The plan closes only once its dose is stored; a rejected dose leaves it pending and says why.
                            if (noted is AppendOutcome.Rejected) dualPlans.rejection = noted.code
                            else {
                                close(DualPlanOutcome.GIVEN, doseId)
                                // ADR 0074: bolus_ai also runs its Autosens advisor when the second part is saved.
                                autosensAdvisorAfterDose()
                            }
                        }
                    }
                }
            },
            cancel = { confirmed(DualText.CANCEL_QUESTION) { close(DualPlanOutcome.CANCELLED, null) } },
            typed = doseHistory.given?.takeIf { it.first == secondKey }?.second,
            typedChanged = { doseHistory.given = secondKey to it },
        ).render()
    }

    /** ADR 0079: the modes on now, for a dose or a meal noted outside a calculation; none when they cannot be read. */
    private fun doseModesNow(): Set<org.bolusai.insulin.DoseMode> {
        modes.load()
        return org.bolusai.next.application.TemporaryModeInputs.doseModes(
            org.bolusai.next.application.TemporaryModeInputs.state(modes.state), clock())
    }

    private fun mealModesNow(): Set<org.bolusai.meallog.MealMode> {
        modes.load()
        return org.bolusai.next.application.TemporaryModeInputs.mealModes(
            org.bolusai.next.application.TemporaryModeInputs.state(modes.state), clock())
    }

    private fun renderDoseRegister(parent: LinearLayout) {
        val result = testCalculation.result
        val request = testCalculation.request
        // ADR 0038: with a dual delivery the dose noted now is its first part; the second stays as a pending plan.
        val dual = (delivery() as? BolusDelivery.Dual)?.let { plan ->
            val now = DoseHistoryText.totalUnits(plan.nowUnits)
            val later = DoseHistoryText.totalUnits(plan.laterUnits)
            val whole = DoseHistoryText.totalUnits(plan.totalUnits)
            if (now != null && later != null && whole != null) Triple(Triple(now, later, whole), plan.afterMinutes, plan) else null
        }
        // A total can be noted only with the request it came from, so its audit record is complete.
        val total = dual?.first?.first ?: (result?.total as? StepOutcome.Computed)?.units?.takeIf { request != null }
            ?.let(DoseHistoryText::totalUnits)
        fun repaint() { rememberScroll(); render() }
        /**
         * ADR 0064: a dose for an imported meal is noted only if the meal and its doses are still those of the
         * calculation, read again now; otherwise nothing is noted, the result is dropped and the cause is shown.
         */
        fun stillCurrent(coverage: MealCoverageState, proceed: () -> Unit) {
            if (coverage == MealCoverageState.NotApplicable) return proceed()
            doseHistory.load()
            meals.checkSelection { selection ->
                if (MealCoverage.state(selection, doseHistory.state) == coverage) proceed() else {
                    doseHistory.reject(MealCoverage.CHANGED)
                    testCalculation.discard()
                    repaint()
                }
            }
        }
        fun confirmed(question: String, coverage: MealCoverageState, append: (String) -> AppendOutcome,
                      after: (String) -> Unit = {}) {
            val eventId = doseEventIds()
            android.app.AlertDialog.Builder(this).setMessage(question)
                .setNegativeButton(DoseHistoryText.CANCEL, null)
                .setPositiveButton(DoseHistoryText.CONFIRM) { _, _ ->
                    stillCurrent(coverage) {
                        if (doseHistory.applied(append(eventId))) after(eventId)
                        repaint()
                    }
                }.show()
        }
        // ADR 0037: the meal of the calculation is noted with its dose, when there is one and its log is started.
        val mealName = ((meals.selection as? org.bolusai.meals.MealSelection.Reviewed)?.snapshot?.content?.name
            as? org.bolusai.meals.DraftField.Entered)?.text
            ?.takeIf { testCalculation.form.carbsChoice == org.bolusai.next.application.CarbsChoice.MEAL_SELECTION }
        val mealNote = request?.let { MealActivity.note(it, mealName) }
        val mealsStarted = (mealLog.state as? org.bolusai.meallog.MealLogRead.Available)?.state?.trackingSinceEpochMs != null
        val mealLine = if (total == null || mealNote == null) null
            else if (mealsStarted) MealLogText.WITH_DOSE else MealLogText.WITH_DOSE_NOT_STARTED
        val totalNote = listOfNotNull(dual?.let { DualText.registerNote(it.first.first, it.first.second, it.second) }, mealLine)
            .joinToString("\n").ifEmpty { null }
        val amountKey = "${testCalculation.calculatedAtEpochMs}:$total"
        DoseRegisterScreen(this, parent, doseHistory, total, totalNote,
            amountKey = amountKey, insulin = insulinInUse.inUse(),
            // ADR 0126: − and + move the amount by the rounding step of the settings; without one there are no buttons.
            step = ((TestCalculation.profile(profile.gate) as? org.bolusai.engine.candidate.Input.Provided)?.value?.roundStep
                as? org.bolusai.engine.candidate.Input.Provided)?.value?.text,
            registerTotal = register@{ typed ->
                val calculated = checkNotNull(total)
                // ADR 0064: the amount given is noted; the calculated one is kept apart in the same record.
                val units = when (val parsed = GivenDose.parse(typed)) {
                    is GivenDose.Parsed.Invalid -> { doseHistory.reject(parsed.code); repaint(); return@register }
                    is GivenDose.Parsed.Valid -> parsed.unitsText
                }
                val calculation = checkNotNull(request)
                val outcome = checkNotNull(result)
                val insulin = insulinInUse.inUse()
                // ADR 0088: a question not answered yet is never noted past; the answers go into the audit record.
                if (testCalculation.pendingQuestion() != null) { repaint(); return@register }
                val audit = CalculationAudit.record(calculation, outcome, testCalculation.iob, testCalculation.iobRequest,
                    testCalculation.preBolus, testCalculation.autosens, testCalculation.declared())
                val coverage = testCalculation.coverage
                val link = when (coverage) {
                    MealCoverageState.NotApplicable -> null
                    is MealCoverageState.Unknown -> { doseHistory.reject(coverage.cause); repaint(); return@register }
                    is MealCoverageState.Known -> MealCoverage.link(coverage, calculation, outcome, calculated.toDouble())
                        ?: run { doseHistory.reject(MealCoverage.LINK_UNAVAILABLE); repaint(); return@register }
                }
                // ADR 0079: the dose carries the modes of its calculation and, if it added one, the sick-day supplement.
                val doseModes = buildSet {
                    if (calculation.modes.sick is org.bolusai.engine.candidate.SickDayMode.On) add(org.bolusai.insulin.DoseMode.SICK)
                    if (calculation.modes.alcohol is org.bolusai.engine.candidate.AlcoholMode.On) add(org.bolusai.insulin.DoseMode.ALCOHOL)
                }
                val supplement = org.bolusai.next.application.TemporaryModeInputs.supplementText(outcome.sickDay?.supplementUnits)
                fun note(ofPlate: List<String>?) = confirmed(DoseHistoryText.noteQuestion(units, insulin) +
                    if (ofPlate == null) "" else "\n" + org.bolusai.next.ui.PlateText.CLOSES, coverage,
                    {
                        // ADR 0121: written first, and it counts only if the ledger has the dose: food with its dose noted
                        // never stays on the plate, whatever happens between the two.
                        if (ofPlate != null) plate.open?.let { open -> plate.dosing(it, open.id, ofPlate) }
                        doseHistory.log.noteDose(it, units, DoseOrigin.TEST_CALCULATION, audit, calculated, link, doseModes,
                            supplement, insulin)
                    }) { doseEventId ->
                    loadPlate()
                    plate.handed = null
                    plate.reusedPlateId = null
                    // The meal of a plate leaves Bolo with its dose; to eat it again it is chosen again in Comidas.
                    if (org.bolusai.plate.PlateRules.plateOf(selectedMealId()) != null) meals.clearSelection()
                    // ADR 0050 and ADR 0052: the site shown and one needle, as bolus_ai when a bolus is saved.
                    noteSite(InsulinKind.RAPID, SiteText.formChoice(InsulinKind.RAPID, sites.formChoice, sites.state),
                        doseEventId, clock())
                    sites.formChoice.remove(InsulinKind.RAPID)
                    useNeedle(doseEventId)
                    // The dose is stored. The meal is a second, separate note: if it fails, its code is shown.
                    if (mealNote != null && mealsStarted) {
                        mealLog.applied(mealLog.log.noteMeal("m-$doseEventId", mealNote, doseEventId, buildSet {
                            if (org.bolusai.insulin.DoseMode.SICK in doseModes) add(org.bolusai.meallog.MealMode.SICK)
                            if (org.bolusai.insulin.DoseMode.ALCOHOL in doseModes) add(org.bolusai.meallog.MealMode.ALCOHOL)
                        }))
                    }
                    // The plan of the second dose is a third, separate note, made once the first dose is stored.
                    if (dual != null) {
                        val opened = dualPlans.store.append(DualPlanEvent.Opened("p-$doseEventId", clock(), writer(),
                            doseEventId, dual.first.first, dual.first.second, dual.second, dual.first.third))
                        dualPlans.rejection = (opened as? AppendOutcome.Rejected)?.code
                        if (opened is AppendOutcome.Rejected) doseHistory.applied(opened)
                        loadDualPlans()
                    }
                    // ADR 0082: everything typed for this dose (amounts, glucose, IOB, exercise, ketones and the hour
                    // of the meal, ADR 0066) belonged to it; the next calculation starts from an empty form.
                    testCalculation.startOver()
                    // ADR 0074: as bolus_ai after a bolus is saved; only with Autosens on, only to the technical log.
                    autosensAdvisorAfterDose()
                    // Owner report 2026-12-12: with the dose noted there is nothing left to do in Bolo, so Next goes to
                    // Inicio, where the dose, its site and the plan of a second dose are. A note that was not stored
                    // (site, needle, meal or plan) keeps Bolo open with its cause, which leaving would erase.
                    if (AfterDose.leavesBolus(doseHistory.rejection, sites.rejection, supplies.rejection,
                            mealLog.rejection, dualPlans.rejection, plate.notClosed)) open(Destination.HOME)
                    scrollPositions[Destination.BOLUS.route] = 0
                }
                loadPlate()
                val covering = plate.covering(
                    selectedMealId().takeIf { testCalculation.form.carbsChoice == org.bolusai.next.application.CarbsChoice.MEAL_SELECTION },
                    testCalculation.form.carbsChoice == org.bolusai.next.application.CarbsChoice.MANUAL)
                val open = plate.open
                if (covering != null || open == null || mealNote == null) note(covering) else {
                    android.app.AlertDialog.Builder(this).setMessage(org.bolusai.next.ui.PlateText.isItThisPlate(open, clock(),
                        java.time.ZoneId.systemDefault()))
                        .setNegativeButton(org.bolusai.next.ui.PlateText.NO) { _, _ -> note(null) }
                        .setPositiveButton(org.bolusai.next.ui.PlateText.YES) { _, _ -> note(open.entryIds) }.show()
                }
            },
            openHistory = { open(Destination.HISTORY) },
            afterRegister = { parent ->
                SitePicker.formRow(this, parent, InsulinKind.RAPID, sites, "doses:site", siteFolds) {
                    rememberScroll(); render()
                }
            },
        ).render()
    }

    /**
     * ADR 0047: Diagnóstico shows the profile version and limits Bolo calculates with and the identity of the last
     * calculation (engine, rules, Legacy SHA, input fingerprint, rules not applied). Display only; nothing is read anew.
     */
    private fun renderCalculationDiagnostics() {
        val kit = FormKit(this)
        val card = kit.card(findViewById(R.id.screen_content), getString(R.string.test_calc_diagnostics), "test_calc:diagnostics")
        kit.views.help(card, getString(R.string.test_calc_limits), null)
        kit.views.text(card, TestCalculationText.limits(TestCalculation.profile(profile.gate)), "test_calc:limits", 13f, false,
            R.color.secondary_text).setTextIsSelectable(true)
        val result = testCalculation.result
        val lines = if (result == null) listOf(getString(R.string.test_calc_diagnostics_none)) else listOf(
            getString(R.string.test_calc_identity, result.engineVersion, result.ruleSetId, result.legacySha.take(12)),
            getString(R.string.test_calc_fingerprint, result.inputFingerprintSha256),
            getString(R.string.test_calc_not_applied, result.notApplied.joinToString(", ")))
        kit.views.text(card, lines.joinToString("\n"), "test_calc:identity", 12f, false, R.color.secondary_text)
            .setTextIsSelectable(true)
        // ADR 0095: the model of the COB of Inicio and the charts, and the curve of each meal still being absorbed.
        kit.views.help(card, CobDiagnosticText.TITLE, null)
        kit.views.text(card, CobDiagnosticText.lines(MealActivity.cob(clock(), mealLog.state, profile.gate), mealLog.state,
            java.time.ZoneId.systemDefault()).joinToString("\n"), "test_calc:cob", 12f, false, R.color.secondary_text)
            .setTextIsSelectable(true)
    }

    /** The session of the link, built on first use. Never built while the link is off. */
    private fun mfpSession(): MfpWebSession {
        check(mfp.enabled) { "mfp.link.off" }
        return mfpSession ?: MfpWebSession(this, mfpAnswers).also { session ->
            session.changed = { if (navigation.current == Destination.MOBILE_SETTINGS) { rememberScroll(); render() } }
            mfpSession = session
        }
    }

    private fun closeMfpSession() {
        mfpSession?.destroy()
        mfpSession = null
    }

    /**
     * ADR 0032, second delivery: the MyFitnessPal link. Every connection starts from a button of this screen. A
     * reading goes to a draft only when the user asks, meal by meal, and the draft is reviewed in Comidas like any
     * other. Nothing is calculated, selected for Bolo or sent anywhere.
     */
    private fun renderMfp() {
        MfpLinkScreen(this, findViewById(R.id.screen_content), mfp, mfpSession?.view,
            mfpSession?.blockedHosts.orEmpty(), mfpSession?.lastReadAddress, mfpSignedOut, java.time.ZoneId.systemDefault(),
            toggle = { enabled ->
                if (mfp.setEnabled(enabled) && !enabled) closeMfpSession()
                mfpSignedOut = false
                rememberScroll()
                render()
            },
            open = {
                mfpSignedOut = false
                val date = MfpDate.parse(mfp.dateText.trim())
                // Without a readable day MyFitnessPal shows its own current diary; reading still demands a valid day.
                mfpSession().open(if (date != null) MfpHosts.diaryUrl(date) else MfpHosts.DIARY_PAGE)
                rememberScroll()
                render()
            },
            read = {
                mfpSignedOut = false
                val session = mfpSession()
                mfp.read(MfpDiaryReader { session.read(it) })
            },
            signOut = {
                android.app.AlertDialog.Builder(this).setMessage(MfpLinkText.SIGN_OUT_QUESTION)
                    .setNegativeButton(MfpLinkText.CANCEL, null)
                    .setPositiveButton(MfpLinkText.CONFIRM) { _, _ ->
                        mfp.leave()
                        mfpSession().signOut {
                            mfpSignedOut = true
                            if (navigation.current == Destination.MOBILE_SETTINGS) { rememberScroll(); render() }
                        }
                    }.show()
            },
            import = { meal: MfpMeal, readAt: Long ->
                if (mfp.importing.add(meal.id)) {
                    meals.importDraft({ history, save -> ImportMfpMeal(history, save).import(meal, readAt) }) { outcome ->
                        mfp.importing.remove(meal.id)
                        mfp.imports[meal.id] = outcome
                        if (navigation.current == Destination.MOBILE_SETTINGS) { rememberScroll(); render() }
                    }
                    rememberScroll()
                    render()
                }
            },
            watchEnabled = MfpExitWatchService.enabledBySystem(this),
            watchRunning = MfpExitWatchService.connected,
            noticesAllowed = MfpReviewNotifier(this).allowed,
            toggleExit = { enabled ->
                mfp.setReadOnExit(enabled)
                rememberScroll()
                render()
            },
            openWatchSettings = { openSystemSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            allowNotices = ::allowNotices,
        ).render()
    }

    /**
     * ADR 0065: «Estado». The export goes through the system's document picker; clearing the technical log asks first,
     * because it cannot be undone, and touches no other store.
     */
    private fun renderStatus() {
        LocalStatusScreen(this, findViewById(R.id.screen_content), status,
            export = { exportDocument.launch(LocalStatusText.fileName(AndroidClockText.stamp(clock()))) },
            clear = {
                android.app.AlertDialog.Builder(this).setMessage(LocalStatusText.CLEAR_QUESTION)
                    .setNegativeButton(LocalStatusText.CANCEL, null)
                    .setPositiveButton(LocalStatusText.CLEAR_CONFIRM) { _, _ -> status.clear() }.show()
            }).render()
    }

    /**
     * ADR 0062: the plate photo estimate. The photo leaves the phone only on «Enviar», to the provider of the
     * settings; an accepted answer reaches a meal draft on «Pasar a borrador», for review in Comidas, or on «Usar en el
     * bolo», which also chooses that draft for Bolo and opens Bolo (owner report 2026-12-11).
     */
    private fun renderPhoto() {
        // ADR 0094: the camera is bound only while it is open on this screen.
        if (photo.cameraOpen) plateCamera.start { code -> photo.cameraFailed(code) }
        else if (products.scanning) plateCamera.start(products::frame) { code -> products.cameraFailed(code) }
        else if (plateCameraLazy.isInitialized()) plateCamera.stop()
        org.bolusai.next.ui.PhotoEstimateScreen(this, findViewById(R.id.screen_content), photo,
            pick = {
                photo.closeCamera()
                if (plateCameraLazy.isInitialized()) plateCamera.stop()
                pickPhoto.launch(androidx.activity.result.PickVisualMediaRequest(
                    androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            openCamera = {
                products.closeCamera()
                if (cameraPermitted()) {
                    photo.openCamera()
                    rememberScroll()
                    render()
                } else {
                    requestPermissions(arrayOf(android.Manifest.permission.CAMERA), REQUEST_CAMERA_PERMISSION)
                }
            },
            cameraPreview = if (photo.cameraOpen) plateCamera.preview else null,
            shoot = {
                photo.captureStarted()
                plateCamera.take({ bitmap, rotation ->
                    runOnUiThread {
                        plateCamera.stop()
                        photo.prepare { org.bolusai.next.mealphoto.PlatePhotos.fromCapture(bitmap, rotation) }
                    }
                }) { code -> runOnUiThread { photo.cameraFailed(code) } }
                rememberScroll()
                render()
            },
            import = { answer, estimate ->
                if (!photo.importing) {
                    photo.importing = true
                    photo.notUsedBusy = false
                    meals.importDraft({ history, save ->
                        org.bolusai.next.application.ImportPhotoEstimate(history, save)
                            .import(answer.estimateId, estimate, answer.atEpochMs, java.time.ZoneId.systemDefault(), answer.note)
                    }) { outcome ->
                        photo.importing = false
                        photo.imported = outcome
                        if (navigation.current == Destination.SCAN) { rememberScroll(); render() }
                    }
                    rememberScroll()
                    render()
                }
            },
            addToPlate = { answer, estimate, useInBolus ->
                val entries = org.bolusai.next.application.PlateFoods.photo(answer.estimateId, answer.atEpochMs, estimate,
                    photo.sentWeight, answer.note)
                if (!photo.onPlate && plate.add(entries)) {
                    photo.onPlate = true
                    photo.plateNotice = org.bolusai.next.ui.PlateText.added(plate.open)
                    keepPlateInStep()
                    if (photo.sentWeight != null) scale.foodAdded()
                } else if (!photo.onPlate) {
                    photo.plateNotice = plate.rejection?.let(org.bolusai.next.ui.PlateText::failure)
                }
                if (photo.onPlate && plate.open == null) photo.plateNotice = org.bolusai.next.ui.PlateText.EMPTY
                if (useInBolus && photo.onPlate && plate.open != null) usePlate() else { rememberScroll(); render() }
            },
            openSettings = {
                settingsSection = SettingsSection.VISION
                open(Destination.SETTINGS)
            },
            repaint = { rememberScroll(); render() },
            weigh = if (scale.state.phase == org.bolusai.scale.ScalePhase.CONNECTED) ({ scale.use() }) else null,
            alreadyOnPlate = plate.open?.entries?.map { it.name }.orEmpty(),
        ).render()
        renderProducts()
    }

    /** ADR 0117: the barcode of a packaged food, after the photo: its portion goes to «Mi plato» or to a draft. */
    private fun renderProducts() {
        val weigh = if (scale.state.phase == org.bolusai.scale.ScalePhase.CONNECTED) ({ scale.use() }) else null
        org.bolusai.next.ui.ProductScanScreen(this, findViewById(R.id.screen_content), products,
            openCamera = {
                photo.closeCamera()
                if (cameraPermitted()) { products.openCamera(); rememberScroll(); render() }
                else requestPermissions(arrayOf(android.Manifest.permission.CAMERA), REQUEST_BARCODE_CAMERA_PERMISSION)
            },
            cameraPreview = if (products.scanning) plateCamera.preview else null,
            weigh = weigh,
            add = { portion, useInBolus ->
                val stored = plate.add(listOf(portion.entry))
                if (stored) {
                    keepPlateInStep()
                    products.done(portion, org.bolusai.next.ui.PlateText.added(plate.open))
                    // As in Alimentos: a weight left on the scale would be counted again in the next food.
                    if (portion.entry.amount?.unit == org.bolusai.plate.PlateAmount.GRAMS &&
                        weigh?.invoke() is org.bolusai.scale.ScaleUse.Grams) scale.foodAdded()
                } else products.notice = plate.rejection?.let(org.bolusai.next.ui.PlateText::failure)
                if (stored && useInBolus) usePlate() else { rememberScroll(); render() }
            },
            draft = { portion ->
                products.importing = true
                meals.importDraft({ _, save ->
                    org.bolusai.next.application.ProductDraft.save(portion.entry, java.time.ZoneId.systemDefault(), save) ?: ""
                }) { failure ->
                    products.importing = false
                    if (failure.isEmpty()) products.done(portion, org.bolusai.next.ui.ProductScanText.DRAFTED)
                    else products.notice = "No se ha podido guardar el borrador ($failure)."
                    if (navigation.current == Destination.SCAN) { rememberScroll(); render() }
                }
                rememberScroll()
                render()
            },
            repaint = { rememberScroll(); render() }, zone = java.time.ZoneId.systemDefault()).render()
    }

    /** ADR 0092: the screens that show the external writes repaint when a pass or a tap changes them. */
    private fun showsExternalSync(): Boolean = navigation.current == Destination.HISTORY ||
        navigation.current == Destination.BASAL || navigation.current == Destination.DIAGNOSTICS ||
        (navigation.current == Destination.SETTINGS &&
            (settingsSection == SettingsSection.NIGHTSCOUT || settingsSection == SettingsSection.DEXCOM))

    /** ADR 0092: where one entry went, with «Enviar a …» or «Reintentar» when there is something to do. */
    private fun renderEntrySync(eventId: String, targets: List<Pair<org.bolusai.externalsync.DeliveryKind, List<String>>>,
                                inForce: Boolean, parent: android.widget.LinearLayout) {
        if (!externalSync.loaded) { externalSync.load(applicationContext); return }
        val lines = org.bolusai.next.ui.ExternalSyncText.entry(eventId, targets, externalSync.settings(), externalSync.snapshot,
            inForce, java.time.ZoneId.systemDefault(), externalSync.results)
        org.bolusai.next.ui.ExternalSyncEntryViews.render(this, parent, lines) { line ->
            val action = line.action ?: return@render
            val kind = when (action) {
                is org.bolusai.next.ui.EntryAction.Send -> action.kind
                is org.bolusai.next.ui.EntryAction.Retry -> targets.firstOrNull { action.key in it.second }?.first ?: return@render
            }
            externalSync.act(applicationContext, eventId, kind, action)
        }
    }

    private fun renderNightscout() {
        if (!externalSync.loaded) externalSync.load(applicationContext)
        org.bolusai.next.ui.NightscoutSettingsScreen(this, findViewById(R.id.screen_content), externalSync,
            java.time.ZoneId.systemDefault(),
            save = { externalSync.saveNightscout(applicationContext, clock()); rememberScroll(); render() },
            test = { externalSync.test(applicationContext); rememberScroll(); render() },
            repaint = { rememberScroll(); render() }).render()
    }

    private fun renderDexcomWrites() {
        if (!externalSync.loaded) externalSync.load(applicationContext)
        org.bolusai.next.ui.DexcomWritesScreen(this, findViewById(R.id.screen_content), externalSync,
            java.time.ZoneId.systemDefault(),
            save = { externalSync.saveDexcom(applicationContext, clock()); rememberScroll(); render() },
            repaint = { rememberScroll(); render() }).render()
    }

    private fun renderExternalDiagnostics() {
        if (!externalSync.loaded) externalSync.load(applicationContext)
        org.bolusai.next.ui.ExternalSyncDiagnostics.render(this, findViewById(R.id.screen_content), externalSync,
            java.time.ZoneId.systemDefault())
    }

    private fun renderPhotoSettings() {
        org.bolusai.next.ui.PhotoSettingsScreen(this, findViewById(R.id.screen_content), photo) {
            rememberScroll()
            render()
        }.render()
    }

    private fun renderSelection() {
        // ADR 0108: a meal read from MyFitnessPal today and still without a dose is always here, notice or not.
        if (navigation.current == Destination.BOLUS) {
            val today = java.time.Instant.ofEpochMilli(clock()).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
            org.bolusai.next.ui.PendingMealsBlock(this, findViewById(R.id.screen_content)).render(
                org.bolusai.next.application.PendingImportedMeals.of(meals.imported, today, meals.selection, doseHistory.state),
                enabled = !meals.busy) { record -> if (meals.select(record)) mealUsedInBolus() }
            loadPlate()
            val inBolus = plate.covering(selectedMealId(),
                testCalculation.form.carbsChoice == org.bolusai.next.application.CarbsChoice.MANUAL) != null
            org.bolusai.next.ui.PlateOffer(this, plate, java.time.ZoneId.systemDefault())
                .render(findViewById(R.id.screen_content), inBolus, doseSincePlate()) { usePlate() }
        }
        MealSelectionScreen(this, findViewById(R.id.screen_content), meals, testCalculation.folds) { record ->
            val edit = {
                meals.edit(record)
                open(if (record.kind == MealKind.DISH) Destination.FAVORITES else Destination.MEALS)
            }
            if (meals.dirty) android.app.AlertDialog.Builder(this).setMessage(R.string.draft_discard_question)
                .setNegativeButton(R.string.draft_keep, null)
                .setPositiveButton(R.string.draft_discard) { _, _ -> edit() }.show()
            else edit()
        }.render()
    }

    private fun render() {
        val destination = navigation.current
        // ADR 0084: Bolo repaints by itself only while it is in view.
        if (destination == Destination.BOLUS && resumed) bolusTicker.start() else bolusTicker.stop()
        scaleScreen = null
        foodsScreen = null
        if (destination != Destination.SETTINGS) profileDetailsOpen = false
        // ADR 0126: out of Ajustes the next visit starts at its grid; a screen opened from a section comes back to it.
        if (Destination.SETTINGS.route !in navigation.save()) settingsSection = null
        val canGoBack = navigation.canGoBack || showsBolusResult()
        backCallback.isEnabled = canGoBack
        findViewById<TextView>(R.id.screen_title).apply {
            setText(when {
                showsBolusResult() -> R.string.test_calc_result_title
                destination == Destination.SETTINGS -> settingsSection?.title ?: destination.title
                else -> destination.title
            })
            tag = destination.route
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        // ADR 0126: Inicio starts with the glucose itself; its name is in the bar.
        findViewById<View>(R.id.screen_header).visibility = if (destination == Destination.HOME) View.GONE else View.VISIBLE
        findViewById<Button>(R.id.back_button).visibility = if (canGoBack) View.VISIBLE else View.GONE
        if (destination != Destination.MOBILE_SETTINGS && (mfpSession != null || mfp.result != null || mfp.reading)) {
            // ADR 0032: leaving the screen ends the session view and forgets what was read; the cookies stay.
            closeMfpSession()
            mfp.leave()
            mfpSignedOut = false
        }
        if (destination != blockingDetailsDestination) {
            blockingDetailsOpen = false
            dexcomLogOpen = false
            blockingDetailsDestination = destination
            // ADR 0021, F2: each entry into Diagnóstico reads the log afresh; no other screen reads it.
            if (destination == Destination.DIAGNOSTICS) dexcomLog.load()
            // ADR 0046: Basal draws the last 24 h; every other chart the last 3 h.
            dexcomReading.windowMs = if (destination == Destination.BASAL) PresentGlucoseChart.BASAL_WINDOW_MS
            else PresentGlucoseChart.WINDOW_MS
            // ADR 0106: Inicio also reads the last 24 h, for the time in range of its ring.
            dexcomReading.dayWindowMs = if (destination == Destination.HOME) {
                org.bolusai.dexcomg7.GlucoseStatsWindow.DAY.windowMs
            } else null
            if (showsDexcomReading(destination)) dexcomReading.load()
            if (showsOutcomes(destination)) outcomes.load()
            // ADR 0028: each entry into Bolo reads the local dose ledger afresh. ADR 0057: Diagnóstico reads both logs
            // for the bench.
            if (destination == Destination.BOLUS || destination == Destination.DIAGNOSTICS || showsDoseSummary(destination)) {
                doseHistory.load()
                mealLog.load()
                loadDualPlans()
            }
            history.reset()
            storage = null
            storageAsked = false
            todayReadings = null
            reviewReadings.clear()
            reviewLimits.reset()
            insulinInUse.reset()
            meals.resetSearch()
            basal.reset()
            sites.reset()
            supplies.reset()
            reminder.reset()
            trip.reset()
            morning.reset()
            if (destination == Destination.BASAL) { basal.load(); reminder.load() }
            if (destination == Destination.MORNING) morning.load()
            // Inicio says the site of the last bolus (owner report 2026-12-12).
            if (destination == Destination.BASAL || destination == Destination.BOLUS || destination == Destination.BODY_MAP ||
                destination == Destination.HOME) {
                sites.load()
            }
            if (destination == Destination.SUPPLIES || destination == Destination.COMPANION) supplies.load()
            // ADR 0065: each entry into Estado looks again, read-only.
            if (destination == Destination.STATUS) status.load()
            // ADR 0060: each entry into «Estadísticas» reads the readings and the limits afresh, for 24 h.
            glucoseStats.reset()
            if (destination == Destination.STATISTICS) loadGlucoseStats()
            alerts.reset()
            exercise.reset()
            if (showsDoseSummary(destination) || destination == Destination.COMPANION) exercise.load()
        }
        if (destination == Destination.DIAGNOSTICS && dexcomLog.state == null) dexcomLog.load()
        val state = overview.execute()
        val reading = if (showsDexcomReading(destination)) {
            DexcomReadingBlock.view(dexcomReading.state, java.time.ZoneId.systemDefault(), clock())
        } else null
        // ADR 0077: the chart, «Glucosa futura» and the lane of what is logged are on Inicio only.
        val charted = destination == Destination.HOME
        val laned = charted
        val chart = if (charted) {
            GlucoseChartBlock.view(dexcomReading.chart, java.time.ZoneId.systemDefault(), doseHistory.state, mealLog.state,
                exercise = exercise.state)
        } else if (destination == Destination.BASAL) {
            // bolus_ai's basal chart has the readings only: no doses, meals or target lines (ADR 0046).
            GlucoseChartBlock.view(dexcomReading.chart, java.time.ZoneId.systemDefault(),
                windowMs = PresentGlucoseChart.BASAL_WINDOW_MS)
        } else null
        renderer.render(destination, state, settingsSection, blockingView(destination, state), dexcomLogView(destination),
            reading, chart, if (destination == Destination.HOME) homeSummary() else null,
            if (laned) activityLane() else null, if (charted) forecastBand(reading) else null,
            if (destination == Destination.DIAGNOSTICS) forecastBench() else null,
            // ADR 0106: the same figure as «Estadísticas» for 24 h, with the limits declared there.
            if (destination == Destination.HOME) {
                org.bolusai.next.ui.RangeRingText.of(dexcomReading.day, glucoseStats.store.read())
            } else null)
        val bar = findViewById<LinearLayout>(R.id.bottom_navigation)
        bar.removeAllViews()
        Destination.primary.forEach { tab ->
            renderer.addTab(bar, tab, destination.tab == tab) {
                // ADR 0108: the Bolo tab touched on the result goes back to the form.
                if (tab == Destination.BOLUS && showsBolusResult()) return@addTab backToBolusForm()
                rememberScroll()
                navigation.selectTab(tab)
                refreshReview(tab)
                render()
            }
        }
        if (destination != Destination.BOLUS) focusCalculationUntil = 0L
        val focus = android.os.SystemClock.uptimeMillis() < focusCalculationUntil &&
            meals.selection is org.bolusai.meals.MealSelection.Reviewed
        findViewById<ScrollView>(R.id.screen_scroll).apply {
            if (focus) doOnPreDraw { if (navigation.current == Destination.BOLUS) scrollToCalculation(this) }
            else post { scrollTo(0, scrollPositions[destination.route] ?: 0) }
        }
        // ADR 0077: every button answers a touch, also the ones this repaint has just built again.
        PressFeedback.install(findViewById(R.id.app_shell))
    }

    /** The distance from the top of the content of [scroll] to [view]. */
    private fun topIn(scroll: ScrollView, view: View): Int {
        var y = 0
        var current: View? = view
        while (current != null && current !== scroll) {
            y += current.top
            current = current.parent as? View
        }
        return y
    }

    /**
     * ADR 0110: repaints after a «Guardar» that stored something, closes the keyboard and brings the confirmation
     * tagged [tag] to the top of the screen. Scrolling only.
     */
    private fun showSaved(tag: String) {
        val route = navigation.current.route
        val scroll = findViewById<ScrollView>(R.id.screen_scroll)
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(scroll.windowToken, 0)
        rememberScroll()
        render()
        scroll.doOnPreDraw {
            val card = scroll.findViewWithTag<View>(tag)
            if (navigation.current.route == route && card != null) {
                val margin = (16 * resources.displayMetrics.density).toInt()
                val top = (topIn(scroll, card) - margin).coerceAtLeast(0)
                scrollPositions[route] = top
                scroll.scrollTo(0, top)
            }
        }
    }

    /**
     * After «Usar en el bolo»: shows the chosen meal and «Calcular bolo» together when they fit, otherwise the button.
     * Scrolling only; nothing is calculated.
     */
    private fun scrollToCalculation(scroll: ScrollView) {
        val content = findViewById<LinearLayout>(R.id.screen_content)
        val button = content.findViewWithTag<View>("test_calc:run") ?: return
        val meal = content.findViewWithTag<View>("selection:card") ?: button
        fun top(view: View) = topIn(scroll, view)
        val margin = (16 * resources.displayMetrics.density).toInt()
        val buttonBottom = top(button) + button.height + margin
        val mealTop = (top(meal) - margin).coerceAtLeast(0)
        scroll.scrollTo(0, if (buttonBottom - mealTop <= scroll.height) mealTop else buttonBottom - scroll.height)
        scrollPositions[Destination.BOLUS.route] = scroll.scrollY
    }

    internal companion object {
        private const val BACKUP_MIME = "application/json"
        /** Process-local test seam for Ajustes → Datos (ADR 0070); production uses the backup of the app's own files. */
        var localBackupFactory: ((Context) -> LocalBackupOperations)? = null
        /** Process-local test seam. No Intent or external caller can select volatile storage. */
        var mealRepositoryFactory: ((Context) -> SqliteMealRepository)? = null
        /** Process-local test seams for the clinical profile; production always uses the app database and clock. */
        var profileRepositoryFactory: ((Context) -> ClosableProfileRepository)? = null

        /**
         * The repository the activity uses. During instrumentation a missing synthetic factory fails explicitly, and a
         * factory that targets the app's own database fails when the repository is built, before the file is opened.
         */
        internal fun profileRepository(context: Context): ClosableProfileRepository {
            val factory = profileRepositoryFactory
            ProfileStorageGuard.checkFactory(factory)
            return factory?.invoke(context) ?: SqliteClinicalProfileRepository(context)
        }
        var profileClock: ProfileClock? = null
        var profileTimeZoneRules: TimeZoneRules? = null
        var profileOperationIds: OperationIds? = null
        /** Process-local test seam for the Dexcom log of Diagnóstico (ADR 0021); production reads the app database. */
        var dexcomLogReader: (() -> ObservationSummaryRead)? = null
        /** Process-local test seam for the latest reading of Inicio and Bolo (ADR 0023); production reads the app log. */
        var dexcomPresentationReader: ((Long) -> LatestReadingPresentation)? = null
        /** Process-local test seam for the history of the band (ADR 0057); production reads the app log and seed. */
        var outcomeHistoryReader: ((Long) -> OutcomeHistoryRead)? = null
        /** Process-local test seam for the chart of Inicio; used only together with [dexcomPresentationReader]. */
        var dexcomChartReader: ((Long) -> GlucoseChartPresentation)? = null
        /** Process-local test seam for the dose ledger (ADR 0028); production uses the app database. */
        var doseLedgerFactory: ((Context) -> ClosableDoseLedger)? = null
        var doseEventIds: () -> String = { UUID.randomUUID().toString() }

        /**
         * The ledger the activity uses. During instrumentation a missing synthetic factory gives an unavailable
         * ledger, so the app's own file is never opened and the history is unknown, not empty.
         */
        internal fun doseLedger(context: Context): ClosableDoseLedger =
            doseLedgerFactory?.invoke(context) ?: if (DoseStorageGuard.active) UnavailableDoseLedger
            else SqliteDoseLedger(context)

        /** Process-local test seam for the basal log (ADR 0046); production uses the app database. */
        var basalLogFactory: ((Context) -> ClosableBasalLog)? = null
        var basalEventIds: () -> String = { UUID.randomUUID().toString() }
        /** Process-local test seam for the readings of the nights of «Impacto cambios» (ADR 0049): (now, window). */
        var basalNightsReader: ((Long, Long) -> GlucoseChartPresentation)? = null
        /** Process-local test seam for the box of «Anotar basal» (ADR 0104). */
        var basalWakeChoiceFactory: ((Context) -> org.bolusai.next.basal.BasalWakeChoice)? = null
        private val volatileBasalWakeChoice = org.bolusai.next.basal.VolatileBasalWakeChoice()

        /** The stored choice; during instrumentation a missing synthetic one forgets, so no test reads the app's own. */
        internal fun basalWakeChoice(context: Context): org.bolusai.next.basal.BasalWakeChoice =
            basalWakeChoiceFactory?.invoke(context) ?: if (org.bolusai.next.basal.BasalStorageGuard.active) {
                volatileBasalWakeChoice
            } else org.bolusai.next.basal.StoredBasalWakeChoice(context)

        /**
         * The basal log the activity uses. During instrumentation a missing synthetic factory gives an unavailable
         * log, so the app's own file is never opened and the log is unknown, not empty.
         */
        internal fun basalLog(context: Context): ClosableBasalLog =
            basalLogFactory?.invoke(context) ?: if (BasalStorageGuard.active) UnavailableBasalLog
            else SqliteBasalLog(context)

        /** Process-local test seams of «Sugerencias de ISF» (ADR 0073): the store and the identities of new ones. */
        var isfSuggestionStoreFactory: ((Context) -> org.bolusai.next.suggestions.IsfSuggestionStore)? = null
        var isfSuggestionIds: () -> String = { UUID.randomUUID().toString() }

        /** The suggestions the activity lists; during instrumentation a missing synthetic store is unavailable. */
        internal fun isfSuggestionStore(context: Context): org.bolusai.next.suggestions.IsfSuggestionStore =
            isfSuggestionStoreFactory?.invoke(context) ?: if (org.bolusai.next.suggestions.IsfSuggestionGuard.active)
                org.bolusai.next.suggestions.UnavailableIsfSuggestionStore
            else org.bolusai.next.suggestions.SqliteIsfSuggestionStore(context)

        /** Process-local test seams of «Comprobar ISF» (ADR 0059): the readings (now, window) and the last runs. */
        var isfCheckReader: ((Long, Long) -> GlucoseChartPresentation)? = null

        /** Process-local test seam of Autosens (ADR 0074): the readings (now, window) of Bolo, Análisis and the advisor. */
        var autosensReader: ((Long, Long) -> GlucoseChartPresentation)? = null

        /** Process-local test seam of Bolo's safety warnings (ADR 0087): the readings (now, window) they read. */
        var bolusSafetyReader: ((Long, Long) -> GlucoseChartPresentation)? = null
        var isfRunStoreFactory: ((Context) -> org.bolusai.next.ui.IsfRunStore)? = null
        private val volatileIsfRuns = org.bolusai.next.ui.VolatileIsfRuns()

        /** The runs the activity lists; during instrumentation a missing synthetic store keeps them in memory only. */
        internal fun isfRunStore(context: Context): org.bolusai.next.ui.IsfRunStore =
            isfRunStoreFactory?.invoke(context) ?: if (org.bolusai.next.ui.IsfRunGuard.active) volatileIsfRuns
            else org.bolusai.next.ui.StoredIsfRuns(context)

        /** Process-local test seams for the injection sites (ADR 0050); production uses the app database. */
        var siteLogFactory: ((Context) -> ClosableSiteLog)? = null
        var siteEventIds: () -> String = { UUID.randomUUID().toString() }

        /** The site log the activity uses; during instrumentation a missing synthetic one is unavailable, never empty. */
        internal fun siteLog(context: Context): ClosableSiteLog =
            siteLogFactory?.invoke(context) ?: if (InjectionSiteStorageGuard.active) UnavailableSiteLog
            else SqliteInjectionSiteLog(context)

        /** ADR 0117: test seams of the barcode. During instrumentation, without them, nothing is asked and nothing is kept. */
        var productStoreFactory: ((Context) -> org.bolusai.next.products.ProductStore)? = null
        var productTransportFactory: (() -> org.bolusai.products.ProductTransport)? = null
        internal fun productStore(context: Context): org.bolusai.next.products.ProductStore =
            productStoreFactory?.invoke(context) ?: org.bolusai.next.products.SqliteProductStore(context,
                if (org.bolusai.next.products.ProductGuard.active) null else org.bolusai.next.products.SqliteProductStore.DATABASE_NAME)
        internal fun productTransport(context: Context): org.bolusai.products.ProductTransport =
            productTransportFactory?.invoke() ?: org.bolusai.next.products.ProductHttpTransport(
                context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty())

        /** ADR 0121: test seams of «Mi plato». During instrumentation, without one, the plate lives in memory only. */
        var plateStoreFactory: ((Context) -> org.bolusai.next.plate.ClosablePlateStore)? = null
        var plateIds: () -> String = { UUID.randomUUID().toString() }
        internal fun plateStore(context: Context): org.bolusai.next.plate.ClosablePlateStore =
            plateStoreFactory?.invoke(context) ?: org.bolusai.next.plate.SqlitePlateStore(context,
                if (org.bolusai.next.plate.PlateStorageGuard.active) null else org.bolusai.next.plate.SqlitePlateStore.DATABASE_NAME)

        /** Process-local test seams for the supplies (ADR 0052); production uses the app database. */
        var supplyStoreFactory: ((Context) -> ClosableSupplyStore)? = null
        var supplyEventIds: () -> String = { UUID.randomUUID().toString() }

        /** The supply store the activity uses; during instrumentation a missing synthetic one is unavailable. */
        internal fun supplyStore(context: Context): ClosableSupplyStore =
            supplyStoreFactory?.invoke(context) ?: if (SupplyStorageGuard.active) UnavailableSupplyStore
            else SqliteSupplyStore(context)

        /** Process-local test seams of «Estadísticas» (ADR 0060): the readings of a period (now, window) and the limits. */
        var glucoseStatsReader: ((Long, Long) -> GlucoseChartPresentation)? = null
        var statsRangeFactory: ((Context) -> org.bolusai.next.stats.StatsRangeStore)? = null

        /** The stored limits; during instrumentation a missing synthetic store forgets, so no test reads the app's own. */
        internal fun statsRangeStore(context: Context): org.bolusai.next.stats.StatsRangeStore =
            statsRangeFactory?.invoke(context) ?: if (org.bolusai.next.stats.StatsRangeGuard.active) {
                org.bolusai.next.stats.VolatileStatsRange()
            } else org.bolusai.next.stats.StoredStatsRange(context)

        /** Process-local test seams of «Cómo fue» (ADR 0128): the readings (end, window) and the limits. */
        /** Process-local test seam of «Espacio en el teléfono» (ADR 0131). */
        var storageReader: (() -> org.bolusai.next.status.StorageUse?)? = null
        var mealReviewReader: ((Long, Long) -> GlucoseChartPresentation)? = null
        var reviewLimitsFactory: ((Context) -> org.bolusai.next.mealreview.ReviewLimitsStore)? = null

        /** The stored limits; during instrumentation a missing synthetic store forgets, so no test reads the app's own. */
        internal fun reviewLimitsStore(context: Context): org.bolusai.next.mealreview.ReviewLimitsStore =
            reviewLimitsFactory?.invoke(context) ?: if (org.bolusai.next.mealreview.ReviewLimitsGuard.active) {
                org.bolusai.next.mealreview.VolatileReviewLimits()
            } else org.bolusai.next.mealreview.StoredReviewLimits(context)

        /** ADR 0129: the rapid insulin in use; during instrumentation it forgets, so no test reads the app's own. */
        var rapidInsulinFactory: ((Context) -> org.bolusai.next.doses.RapidInsulinStore)? = null

        internal fun rapidInsulinStore(context: Context): org.bolusai.next.doses.RapidInsulinStore =
            rapidInsulinFactory?.invoke(context) ?: if (org.bolusai.next.doses.DoseStorageGuard.active) {
                org.bolusai.next.doses.VolatileRapidInsulin()
            } else org.bolusai.next.doses.StoredRapidInsulin(context)

        /** Process-local test seam for the basal reminder settings (ADR 0051); production uses the app database. */
        var reminderStoreFactory: ((Context) -> BasalReminderStore)? = null

        /** The reminder store the activity uses; during instrumentation a missing synthetic one is unavailable. */
        internal fun reminderStore(context: Context): BasalReminderStore =
            reminderStoreFactory?.invoke(context) ?: if (BasalReminderGuard.active) UnavailableBasalReminderStore
            else SqliteBasalReminderStore(context)

        /** Process-local test seams for the morning summary (ADR 0061); production uses the app database and log. */
        var morningStoreFactory: ((Context) -> MorningSummaryStore)? = null
        /** The readings of the night: (now, window), as [basalNightsReader]. */
        var morningReadingsReader: ((Long, Long) -> GlucoseChartPresentation)? = null

        /** The summary store the activity and the alarm use; during instrumentation a missing synthetic one is unavailable. */
        internal fun morningStore(context: Context): MorningSummaryStore =
            morningStoreFactory?.invoke(context) ?: if (MorningSummaryGuard.active) UnavailableMorningSummaryStore
            else SqliteMorningSummaryStore(context)

        /** Process-local test seam for the dual plan record (ADR 0038); production uses the app database. */
        var dualPlanFactory: ((Context) -> ClosableDualPlans)? = null

        /** The record the activity uses; during instrumentation a missing synthetic one is unavailable, never empty. */
        /** Process-local test seam for the temporary modes (ADR 0079); production uses the app database. */
        var temporaryModeStoreFactory: ((Context) -> org.bolusai.next.application.TemporaryModeStore)? = null

        internal fun temporaryModeStore(context: Context): org.bolusai.next.application.TemporaryModeStore =
            temporaryModeStoreFactory?.invoke(context) ?: if (org.bolusai.next.modes.TemporaryModeGuard.active) {
                org.bolusai.next.modes.UnavailableTemporaryModeStore
            } else org.bolusai.next.modes.SqliteTemporaryModeStore(context)

        internal fun dualPlanStore(context: Context): ClosableDualPlans =
            dualPlanFactory?.invoke(context) ?: if (DualPlanStorageGuard.active) UnavailableDualPlans
            else SqliteDualPlans(context)

        /** Process-local test seam for the meal log (ADR 0037); production uses the app database. */
        var mealLogFactory: ((Context) -> ClosableMealLog)? = null
        var mealEventIds: () -> String = { UUID.randomUUID().toString() }

        /**
         * The meal log the activity uses. During instrumentation a missing synthetic factory gives an unavailable
         * log, so the app's own file is never opened and the history is unknown, not empty.
         */
        internal fun mealLogStore(context: Context): ClosableMealLog =
            mealLogFactory?.invoke(context) ?: if (MealLogStorageGuard.active) UnavailableMealLog
            else SqliteMealLog(context)

        /** Process-local test seams of the MyFitnessPal link (ADR 0032); production uses the stored switch and the network. */
        var mfpSwitchFactory: ((Context) -> MfpLinkSwitch)? = null
        var mfpAnswers: ((String) -> android.webkit.WebResourceResponse?)? = null

        /**
         * The switch the activity uses. During instrumentation a missing synthetic switch gives one that is off and
         * forgets, so no test reads or changes the switch of the installed app.
         */
        internal fun mfpSwitch(context: Context): MfpLinkSwitch =
            mfpSwitchFactory?.invoke(context) ?: if (MfpLinkGuard.active) VolatileMfpLinkSwitch()
            else StoredMfpLinkSwitch(context)

        /**
         * Process-local test seam of «Estado» (ADR 0065). Without it, during instrumentation every store is reported as
         * not checked and the guarded factories give unavailable stores, so no test looks at the app's own files.
         */
        var statusProvidersFactory: ((Context) -> List<StatusProvider>)? = null

        /** ADR 0062: synthetic photo settings and transport for device tests. */
        var photoSettingsStoreFactory: ((Context) -> org.bolusai.mealphoto.PhotoSettingsStore)? = null
        var photoTransportFactory: (() -> org.bolusai.mealphoto.PhotoTransport)? = null
        /** ADR 0075: a test gives a scale without Bluetooth; with it no permission is asked. */
        var scaleRadioFactory: ((Context) -> org.bolusai.next.scale.ScaleRadio)? = null
        private const val REQUEST_SCALE_PERMISSIONS = 71
        private const val REQUEST_CAMERA_PERMISSION = 72
        private const val REQUEST_BARCODE_CAMERA_PERMISSION = 117

        /**
         * During instrumentation a missing synthetic store gives an empty one that forgets, so no test reads or
         * changes the installed app's settings or keys; the transport refuses by its own guard.
         */
        internal fun photoSettingsStore(context: Context): org.bolusai.mealphoto.PhotoSettingsStore =
            photoSettingsStoreFactory?.invoke(context)
                ?: if (org.bolusai.next.mealphoto.MealPhotoGuard.active) org.bolusai.mealphoto.VolatilePhotoSettingsStore()
                else org.bolusai.next.mealphoto.KeystorePhotoSettingsStore(context)

        internal fun photoTransport(): org.bolusai.mealphoto.PhotoTransport =
            photoTransportFactory?.invoke() ?: org.bolusai.next.mealphoto.AndroidPhotoTransport()

        /** Longest draft identity a notice may ask to open; a technical bound, far above any real one. */
        private const val MAX_DRAFT_ID = 200

        /** How long a meal just used in Bolo keeps «Calcular bolo» in view; technical, not clinical. */
        private const val FOCUS_CALCULATION_MS = 2_000L

        /** Wall clock of the presentation and the test calculation; injectable for deterministic tests. */
        var clock: () -> Long = { System.currentTimeMillis() }
    }
}
