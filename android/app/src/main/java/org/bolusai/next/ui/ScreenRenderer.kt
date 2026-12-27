package org.bolusai.next.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.withTranslation
import androidx.core.view.isVisible
import org.bolusai.next.GlucoseStatusMessageKey
import org.bolusai.next.GlucoseStatusPresenter
import org.bolusai.next.R
import org.bolusai.next.application.UnavailableOverview
import org.bolusai.next.navigation.Destination
import org.bolusai.meals.MealKind

/**
 * «Detalles del bloqueo» as the renderer receives it: lines already composed elsewhere (ADR 0017) and whether the
 * block is open. The renderer never reads the profile and never builds contract reports.
 */
internal class BlockingView(val lines: List<String>, val open: Boolean, val toggled: (Boolean) -> Unit)

/** Diagnóstico view of the Dexcom observation log (ADR 0021): technical lines composed by [DexcomLogBlock]. */
internal class DexcomLogView(val lines: List<String>, val open: Boolean, val toggled: (Boolean) -> Unit)

/** Renders status and navigation only; has no calculation, persistence or integration port. */
internal class ScreenRenderer(
    private val context: Context,
    private val content: LinearLayout,
    private val open: (Destination) -> Unit,
    private val selectSettings: (SettingsSection) -> Unit,
    private val renderMeals: ((MealKind) -> Unit)? = null,
    private val renderSelection: (() -> Unit)? = null,
    private val renderProfile: (() -> Unit)? = null,
    private val renderTestCalculation: (() -> Unit)? = null,
    private val renderMfp: (() -> Unit)? = null,
    private val renderHistory: (() -> Unit)? = null,
    /** ADR 0038: the pending second dose of a dual plan in Inicio, composed elsewhere; draws nothing without one. */
    private val renderSecondDose: (() -> Unit)? = null,
    /** ADR 0044: «Base de alimentos», composed elsewhere. */
    private val renderFoods: (() -> Unit)? = null,
    /** ADR 0046: the form and the history of Basal, composed elsewhere; the 24 h chart is drawn between them. */
    private val renderBasal: ((BasalPart) -> Unit)? = null,
    /** ADR 0047: the settings Bolo uses and the identity of its last calculation, in Diagnóstico. */
    private val renderCalculationDiagnostics: (() -> Unit)? = null,
    /** ADR 0050: «Mapa corporal», composed elsewhere. */
    private val renderBodyMap: (() -> Unit)? = null,
    /** ADR 0052: «Suministros», composed elsewhere. */
    private val renderSupplies: (() -> Unit)? = null,
    /** ADR 0053: the glucose alerts of Compañero, composed elsewhere. */
    private val renderAlerts: (() -> Unit)? = null,
    /** ADR 0058: the theme form of Ajustes → Apariencia, composed elsewhere. */
    private val renderAppearance: (() -> Unit)? = null,
    /** ADR 0132: the form of Ajustes → Bloqueo, composed elsewhere. */
    private val renderLockScreen: (() -> Unit)? = null,
    /** ADR 0065: the local status of «Estado» with its export, composed elsewhere. */
    private val renderStatus: (() -> Unit)? = null,

    /** ADR 0060: «Estadísticas», composed elsewhere. */
    private val renderStatistics: (() -> Unit)? = null,
    /** ADR 0059: «Comprobar ISF» of Ajustes → Análisis, composed elsewhere. */
    private val renderIsfCheck: (() -> Unit)? = null,
    /** ADR 0061: «Resumen de la noche», composed elsewhere. */
    private val renderMorning: (() -> Unit)? = null,
    /** Owner decision 2026-12-05: the preferences of the glucose alerts in Ajustes → Avisos, composed elsewhere. */
    private val renderAlertSettings: (() -> Unit)? = null,
    /** ADR 0062: the plate photo estimate of Escanear and its form in Ajustes → IA / Visión, composed elsewhere. */
    private val renderPhoto: (() -> Unit)? = null,
    private val renderPhotoSettings: (() -> Unit)? = null,
    /** ADR 0080: the sick and alcohol mode switches of «Mi perfil», composed elsewhere. */
    private val renderProfileModes: (() -> Unit)? = null,
    /** ADR 0075: bolus_ai's scale screen, composed elsewhere. */
    private val renderScale: (() -> Unit)? = null,
    /** ADR 0070: the local backup of Ajustes → Datos, composed elsewhere. */
    private val renderData: (() -> Unit)? = null,
    /** ADR 0092: the Nightscout form of Ajustes → Nightscout and the Dexcom notes of Ajustes → Dexcom, composed elsewhere. */
    private val renderNightscout: (() -> Unit)? = null,
    private val renderDexcomWrites: (() -> Unit)? = null,
    /** ADR 0092: the outbox of the external writes in Diagnóstico, composed elsewhere. */
    private val renderExternalDiagnostics: (() -> Unit)? = null,
    /** ADR 0121: «Mi plato» of Escanear, composed elsewhere: called for its place on top and for the one below. */
    private val renderPlate: ((top: Boolean) -> Unit)? = null,
    /** ADR 0125: «Calculadora de emergencia», composed elsewhere. */
    private val renderManual: (() -> Unit)? = null,
    /** ADR 0126: whether Bolo has a chosen meal, which then opens the screen with its plate. */
    private val mealChosen: () -> Boolean = { false },
    /** ADR 0126: turns Bolo to a typed glucose; null when it already is one. */
    private val typeGlucose: () -> (() -> Unit)? = { null },
) {
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    private fun color(id: Int) = context.getColor(id)
    private val pieces = Pieces(context)

    private fun text(parent: LinearLayout, label: Int, size: Float = 15f, bold: Boolean = false,
                     ink: Int = R.color.primary_text): TextView = text(parent, context.getString(label), size, bold, ink)

    private fun text(parent: LinearLayout, label: String, size: Float = 15f, bold: Boolean = false,
                     ink: Int = R.color.primary_text): TextView = TextView(context).apply {
        text = label
        textSize = size
        setTextColor(color(ink))
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setLineSpacing(dp(3).toFloat(), 1f)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        parent.addView(this)
    }

    /** The title of one part of a screen (ADR 0126). */
    private fun heading(label: Int) {
        text(content, label, 18f, true).apply {
            setPadding(0, dp(8), 0, dp(4))
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
    }

    /**
     * One entry of «Más» or of Ajustes as a tile (ADR 0126): its icon, its name and one line of what is there. The tag is
     * the one the entry always had, so it is reached and opened as before.
     */
    private fun tile(row: LinearLayout, first: Boolean, icon: Int, tone: DuoTone, title: Int, detail: Int, tagValue: String,
                     action: () -> Unit) {
        val tile = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = tagValue
            isClickable = true
            isFocusable = true
            setPadding(dp(18), dp(18), dp(12), dp(16))
            background = Surfaces.ripple(context, Surfaces.card(context), radius = Surfaces.CARD)
            contentDescription = context.getString(title) + ". " + context.getString(detail)
            setOnClickListener { action() }
            row.addView(this, pieces.cell(row, first))
        }
        tile.addView(DuoIcon.tile(context, icon, tone, 56), LinearLayout.LayoutParams(dp(56), dp(56)))
        // The names of one row line up at the foot of their tiles, whatever they need above.
        tile.addView(android.widget.Space(context), LinearLayout.LayoutParams(1, dp(14), 1f))
        listOf(text(tile, title, 16f, true), text(tile, detail, 13f, ink = R.color.secondary_text)).forEach {
            it.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            (it.layoutParams as LinearLayout.LayoutParams).bottomMargin = 0
        }
    }

    private fun card(parent: LinearLayout = content, fill: Int = R.color.status_background): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(12))
            background = Surfaces.box(context, fill, R.color.status_border, Surfaces.CARD)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
            parent.addView(this)
        }

    private fun info(title: Int, detail: Int, fill: Int = R.color.status_background) {
        card(fill = fill).also {
            text(it, title, 17f, true)
            text(it, detail, ink = R.color.secondary_text)
        }
    }

    private fun button(parent: LinearLayout, label: Int, tagValue: String, action: (() -> Unit)?): Button =
        Button(context).apply {
            setText(label)
            tag = tagValue
            isAllCaps = false
            isEnabled = action != null
            Surfaces.button(this)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(18), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            if (action != null) setOnClickListener { action() }
            parent.addView(this)
        }

    private fun link(destination: Destination, label: Int = destination.title, parent: LinearLayout = content) {
        button(parent, label, "link:${destination.route}") { open(destination) }.apply {
            // ADR 0101: a drawn chevron instead of a «›» typed after the name; the name is all the reader says.
            setCompoundDrawablesRelative(null, null, tinted(R.drawable.ic_chevron, R.color.secondary_text, 18), null)
            compoundDrawablePadding = dp(12)
        }
    }

    /** ADR 0126: where a meal of Bolo comes from: a button with the icon of its screen before the name. */
    private fun source(row: LinearLayout, destination: Destination, label: Int, icon: Int, tone: DuoTone) {
        button(row, label, "link:${destination.route}") { open(destination) }.apply {
            gravity = Gravity.CENTER
            textSize = 13f
            setPadding(dp(8), dp(8), dp(4), dp(8))
            setCompoundDrawablesRelative(DuoIcon.drawable(context, icon, tone, 22), null, null, null)
            compoundDrawablePadding = dp(4)
        }
    }

    /** ADR 0126: a short way to a screen: its icon on a tile over its name. */
    private fun shortcut(row: LinearLayout, destination: Destination, label: Int, icon: Int, tone: DuoTone) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            tag = "link:${destination.route}"
            isClickable = true
            isFocusable = true
            setPadding(dp(2), dp(4), dp(2), dp(4))
            background = Surfaces.ripple(context, null, radius = 18f)
            contentDescription = context.getString(label)
            setOnClickListener { open(destination) }
            row.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        box.addView(DuoIcon.tile(context, icon, tone, 64), LinearLayout.LayoutParams(dp(64), dp(64)))
        text(box, label, 13f, true).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        }
    }

    /** A 24 dp line icon at [sizeDp], tinted with [ink]; decorative, so the reader never says it. */
    private fun tinted(icon: Int, ink: Int, sizeDp: Int) = requireNotNull(context.getDrawable(icon)).mutate().apply {
        setTint(color(ink))
        setBounds(0, 0, dp(sizeDp), dp(sizeDp))
    }

    private fun disabled(label: Int, tag: String) { button(content, label, "blocked:$tag", null) }

    fun addTab(parent: LinearLayout, destination: Destination, selected: Boolean, action: () -> Unit) {
        val (icon, label) = when (destination) {
            Destination.HOME -> R.drawable.ic_tab_home to R.string.home
            Destination.COMPANION -> R.drawable.ic_tab_companion to R.string.companion
            Destination.SCAN -> R.drawable.ic_tab_scan to R.string.scan
            Destination.BOLUS -> R.drawable.ic_tab_bolus to R.string.bolus
            Destination.MORE -> R.drawable.ic_tab_more to R.string.more
            else -> error("navigation.not_primary")
        }
        button(parent, label, "tab:${destination.route}", action).apply {
            val expandedLabels = context.resources.configuration.fontScale > 1.3f
            layoutParams = if (parent.orientation == LinearLayout.VERTICAL) LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
                else if (expandedLabels) LinearLayout.LayoutParams(-2, -1)
                // «Notificaciones» is the longest label: a wider tab keeps it on one line.
                else LinearLayout.LayoutParams(0, -1, if (destination == Destination.COMPANION) 1.4f else 1f)
            text = context.getString(label)
            contentDescription = context.getString(label)
            gravity = Gravity.CENTER
            textSize = 11f
            val horizontalPadding = if (expandedLabels && parent.orientation == LinearLayout.HORIZONTAL) dp(16) else 0
            setPadding(horizontalPadding, dp(8), horizontalPadding, dp(8))
            minWidth = 0
            minimumWidth = 0
            isSelected = selected
            // ADR 0103 (owner's choice): the icons in green and the open tab, icon and label, in orange, so the colour
            // says where you are; the other labels stay quiet.
            setTextColor(color(if (selected) R.color.tab_selected else R.color.secondary_text))
            setTypeface(Typeface.create(typeface, Typeface.NORMAL))
            // ADR 0126: the two-ink icon over the label, with a pill behind the icon of the open tab only.
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, tabIcon(icon, selected), null, null)
            compoundDrawablePadding = dp(4)
            minHeight = dp(68)
            minimumHeight = dp(68)
            alpha = 1f
            background = Surfaces.ripple(context, null, radius = 18f)
            if (selected) {
                setTypeface(typeface, Typeface.BOLD)
                if (expandedLabels) post {
                    requestRectangleOnScreen(android.graphics.Rect(0, 0, width, height), true)
                }
            }
        }
    }

    private fun tabIcon(icon: Int, selected: Boolean): LayerDrawable {
        val glyph = DuoIcon.drawable(context, icon, if (selected) DuoTone.ORANGE else DuoTone.GREEN)
        val pill = GradientDrawable().apply {
            setColor(if (selected) color(R.color.tab_pill) else Color.TRANSPARENT)
            cornerRadius = dp(16).toFloat()
        }
        return LayerDrawable(arrayOf(pill, glyph)).apply {
            setLayerSize(0, dp(58), dp(32))
            setLayerSize(1, dp(28), dp(28))
            setLayerGravity(0, Gravity.CENTER)
            setLayerGravity(1, Gravity.CENTER)
        }
    }

    fun render(destination: Destination, state: UnavailableOverview, settings: SettingsSection?,
               blocking: BlockingView? = null, dexcomLog: DexcomLogView? = null, dexcomReading: DexcomReadingView? = null,
               glucoseChart: GlucoseChartData? = null, homeSummary: HomeSummary? = null,
               activityLane: ActivityLaneData? = null, forecastBand: ForecastBandData? = null,
               forecastBench: List<String>? = null, rangeRing: RangeRing? = null) {
        check(!state.allowsCalculation && !state.allowsTreatment)
        content.removeAllViews()
        (content as? ScreenColumns)?.twoColumns = WideScreen.of(context) && destination != Destination.MORE
        when (destination) {
            Destination.HOME -> home(state, dexcomReading, glucoseChart, homeSummary, activityLane, forecastBand, rangeRing)
            Destination.MORE -> menu()
            Destination.BOLUS -> bolus(state, dexcomReading)
            // ADR 0125: «Calculadora de emergencia», composed elsewhere.
            Destination.MANUAL -> renderManual?.invoke() ?: info(R.string.manual, R.string.manual_detail)
            // Owner decision 2026-12-05: Compañero is the pending alerts and nothing else. Their preferences are in
            // Ajustes → Avisos and the screens it used to link are in «Más».
            Destination.COMPANION -> renderAlerts?.invoke() ?: info(R.string.alerts_title, R.string.alerts_detail)
            Destination.SCAN -> {
                // ADR 0121: a plate in progress is on top with its total; an empty one waits below, where it is started.
                renderPlate?.invoke(true)
                // ADR 0103: no card repeating the screen's title; the photo starts the screen.
                renderPhoto?.invoke()
                // bolus_ai's ScanPage carries the scale itself, between the photo and the plate.
                content.startRight()
                renderScale?.invoke() ?: link(Destination.SCALE)
                renderPlate?.invoke(false) ?: info(R.string.plate_title, R.string.plate_detail)
                link(Destination.BOLUS)
            }
            // ADR 0075: bolus_ai's Prozis scale over Bluetooth, composed elsewhere.
            Destination.SCALE -> renderScale?.invoke() ?: info(R.string.scale, R.string.scale_detail)
            // ADR 0036: the local dose ledger by day, composed elsewhere; the renderer never reads the ledger.
            Destination.HISTORY -> renderHistory?.invoke() ?: info(R.string.history_pending, R.string.history_detail)
            Destination.FAVORITES -> renderMeals?.invoke(MealKind.DISH)
                ?: info(R.string.favorites, R.string.favorites_detail)
            // ADR 0044: bolus_ai's food catalog, composed elsewhere.
            Destination.FOODS -> renderFoods?.invoke() ?: info(R.string.foods, R.string.foods_detail)
            // ADR 0046: the local basal log and bolus_ai's chart of the last 24 h of readings, without target lines.
            Destination.BASAL -> if (renderBasal != null) {
                renderBasal.invoke(BasalPart.FORM)
                // ADR 0054: bolus_ai's late-dose calculation, «Estado basal» and 14-day history.
                renderBasal.invoke(BasalPart.LATE)
                // ADR 0049: bolus_ai's «Al Levantarme» and «Impacto cambios».
                content.startRight()
                renderBasal.invoke(BasalPart.WAKE)
                renderBasal.invoke(BasalPart.STATUS)
                glucose(state, current = dexcomReading?.current)
                glucoseChart(glucoseChart)
                renderBasal.invoke(BasalPart.IMPACT)
                renderBasal.invoke(BasalPart.TIMELINE)
                renderBasal.invoke(BasalPart.HISTORY)
            } else info(R.string.basal, R.string.basal_detail)
            // ADR 0050: bolus_ai's body map of the last and next injection sites, composed elsewhere.
            Destination.BODY_MAP -> renderBodyMap?.invoke() ?: info(R.string.body_map, R.string.body_map_detail)
            // ADR 0080: the sick and alcohol modes (ADR 0079), the same stored switches Bolo and Inicio read. No
            // account card: Next has no account.
            Destination.PROFILE -> renderProfileModes?.invoke()
            // ADR 0052: the local stock of needles and sensors, composed elsewhere.
            Destination.SUPPLIES -> renderSupplies?.invoke() ?: info(R.string.supplies, R.string.supplies_detail)
            // ADR 0060: bolus_ai's `/stats` over the local Dexcom readings, composed elsewhere.
            Destination.STATISTICS -> renderStatistics?.invoke() ?: info(R.string.statistics, R.string.screen_pending)
            // ADR 0061: the last ended night from the local Dexcom readings, and the time of its notice.
            Destination.MORNING -> renderMorning?.invoke() ?: info(R.string.morning_summary, R.string.morning_summary_detail)
            // ADR 0065: one line per element of this phone with its real state, then the technical detail.
            Destination.STATUS -> {
                if (renderStatus != null) renderStatus.invoke() else {
                    info(R.string.local_operation, R.string.local_detail)
                    info(R.string.authority_title, R.string.authority_detail)
                }
                link(Destination.DIAGNOSTICS)
            }
            Destination.SETTINGS -> settings(state, settings)
            Destination.MEALS -> renderMeals?.invoke(MealKind.DRAFT)
                ?: info(R.string.meals, R.string.meals_detail)
            Destination.DIAGNOSTICS -> {
                // Owner decision 2026-12-04: no «Glucosa actual» card here. It only carried the standing policy line,
                // in error ink, above a reading that is current; the state of the reading is the card below.
                dexcomReadingState(dexcomReading)
                info(R.string.diagnostics, R.string.sync_detail)
                details(blocking)
                renderCalculationDiagnostics?.invoke()
                renderExternalDiagnostics?.invoke()
                forecastBench(forecastBench)
                dexcomLog(requireNotNull(dexcomLog) { "dexcom_log.missing" })
            }
            Destination.MOBILE_SETTINGS -> {
                // ADR 0032: the link screen is composed elsewhere; the renderer knows nothing of the session.
                renderMfp?.invoke() ?: info(R.string.mfp, R.string.meals_detail)
                // Where the meals read from MyFitnessPal land. ADR 0077: no shortcuts to Diagnóstico or Ajustes.
                link(Destination.MEALS)
            }
        }
        if (destination !in listOf(Destination.HOME, Destination.MORE, Destination.STATUS,
                Destination.FAVORITES, Destination.MEALS, Destination.HISTORY, Destination.BOLUS, Destination.PROFILE) &&
            !(destination == Destination.FOODS && renderFoods != null) &&
            !(destination == Destination.BASAL && renderBasal != null) &&
            !(destination == Destination.BODY_MAP && renderBodyMap != null) &&
            !(destination == Destination.SUPPLIES && renderSupplies != null) &&
            !(destination == Destination.STATISTICS && renderStatistics != null) &&
            !(destination == Destination.COMPANION && renderAlerts != null) && destination != Destination.MANUAL &&
            !(destination == Destination.MORNING && renderMorning != null) &&
            !(destination == Destination.SCAN && renderPhoto != null) &&
            !(destination == Destination.SCALE && renderScale != null) &&
            // ADR 0077: the MyFitnessPal link works; it is not a pending screen.
            !(destination == Destination.MOBILE_SETTINGS && renderMfp != null) &&
            // Ajustes → Cálculo is a working form (ADR 0034); the line belongs to the sections still without one.
            !(destination == Destination.SETTINGS && settings == null) &&
            !(destination == Destination.SETTINGS && settings == SettingsSection.CALCULATION && renderProfile != null) &&
            !(destination == Destination.SETTINGS && settings == SettingsSection.APPEARANCE && renderAppearance != null) &&
            !(destination == Destination.SETTINGS && settings == SettingsSection.LOCK_SCREEN && renderLockScreen != null) &&
            !(destination == Destination.SETTINGS && settings == SettingsSection.ANALYSIS && renderIsfCheck != null) &&
            !(destination == Destination.SETTINGS && settings == SettingsSection.ALERTS && renderAlertSettings != null) &&
            !(destination == Destination.SETTINGS && settings == SettingsSection.VISION && renderPhotoSettings != null) &&
            !(destination == Destination.SETTINGS && settings == SettingsSection.DATA && renderData != null) &&
            !(destination == Destination.SETTINGS && settings == SettingsSection.NIGHTSCOUT && renderNightscout != null) &&
            !(destination == Destination.SETTINGS && settings == SettingsSection.DEXCOM && renderDexcomWrites != null)) {
            text(content, R.string.screen_pending, 13f, ink = R.color.secondary_text)
        }
    }

    /**
     * Owner decisions 2026-11-28 and 2026-12-04: the pending validation policy is not a notice of any screen. Every
     * other glucose state is a real cause and is always shown. The policy code stays in «Detalles del bloqueo».
     */
    private fun showsStatus(key: GlucoseStatusMessageKey) = key != GlucoseStatusMessageKey.POLICY_NOT_APPROVED

    /**
     * "Glucosa actual". With [current] (Inicio and Bolo) it shows the Dexcom reading while it is current, or why there
     * is none. Without it (Ajustes) it shows the overview status, which never carries a value.
     */
    private fun glucose(state: UnavailableOverview, current: CurrentGlucoseView? = null) {
        card().also { currentGlucose(it, state, current, 15f, 40f) }
    }

    private fun currentGlucose(box: LinearLayout, state: UnavailableOverview, current: CurrentGlucoseView?,
                               titleSize: Float, figureSize: Float, arrowInRing: Boolean = false) {
        fun line(value: String, size: Float, bold: Boolean = false, ink: Int = R.color.primary_text) =
            text(box, value, size, bold, ink).apply { (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(4) }
        line(context.getString(R.string.glucose_current), titleSize, ink = R.color.secondary_text)
        fun resolve(line: UiText) = context.getString(line.id, *line.args.toTypedArray())
        when {
            current == null -> {
                val key = GlucoseStatusPresenter.present(state.glucose).messageKey
                if (showsStatus(key)) line(context.getString(glucoseTitle(key)), 15f, ink = R.color.error_text).tag = "glucose_status"
            }
            current.value != null -> {
                // ADR 0080: the value in red out of range and in orange near the limits. ADR 0090: with the sensor
                // arrow after it, said in words to a screen reader.
                val value = resolve(current.value)
                // ADR 0103: on Inicio the arrow sits inside the ring instead (ADR 0106: the ring of the time in range).
                val shown = if (arrowInRing) value else TrendArrows.withValue(value, current.trend)
                line(shown, 22f, true, current.heading.ink ?: R.color.primary_text).apply {
                    tag = "glucose_value"
                    contentDescription = TrendArrows.described(value, current.trend)
                    Pieces.figure(this, figureSize, if (figureSize > 60f) 17f else 16f)
                }
                line(resolve(current.status), 14f, ink = R.color.secondary_text).tag = "glucose_status"
            }
            else -> {
                // No number without a current reading: the words and the real cause.
                line(context.getString(R.string.glucose_absent), 28f, true)
                line(resolve(current.status), 14f, ink = R.color.error_text).tag = "glucose_status"
            }
        }
        if (current?.detail != null) line(resolve(current.detail), 13f, ink = R.color.secondary_text).tag = "glucose_detail"
        else line(context.getString(R.string.glucose_metadata), 13f, ink = R.color.secondary_text)
    }

    /**
     * State of the latest Dexcom reading, for Diagnóstico only (owner decision of 2026-11-28: Inicio and Bolo show the
     * reading once, in "Glucosa actual"). Technical lines without the number, the measurement time, the trend or the
     * transmitter (ADR 0021, F1).
     */
    private fun dexcomReadingState(view: DexcomReadingView?) {
        if (view == null) return
        card().also { box ->
            text(box, R.string.dexcom_reading_title, 17f, true)
            DexcomReadingBlock.diagnosticLines(view).forEachIndexed { index, line ->
                text(box, context.getString(line.id, *line.args.toTypedArray()), 13f, ink = R.color.secondary_text).tag =
                    "dexcom_reading_line_$index"
            }
        }
    }

    /**
     * Chart of Inicio, under "Glucosa actual": the composed plot of real readings and its lines. The renderer only
     * draws what [GlucoseChartBlock] composed.
     */
    private fun glucoseChart(chart: GlucoseChartData?, band: ForecastBandData? = null) {
        if (chart == null) return
        fun resolve(line: UiText) = context.getString(line.id, *line.args.toTypedArray())
        val wide = band != null
        val box = if (wide) LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // From edge to edge of the page, over its side margins; the lines keep them.
            content.addView(this, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(8)
                marginStart = -content.paddingLeft
                marginEnd = -content.paddingRight
            })
        } else card()
        fun inset(view: TextView) { if (wide) view.setPadding(content.paddingLeft, 0, content.paddingRight, 0) }
        box.tag = "glucose_chart"
        // On Inicio the curve needs no title: the figure is right above it and its lines say the hours it covers.
        if (!wide || chart.plot == null) inset(text(box, resolve(chart.title), 15f, true))
        val lines = chart.lines.map(::resolve)
        chart.plot?.let { plot ->
            box.addView(GlucoseChartCanvas(context).apply {
                // ADR 0126: on Inicio the band of «Glucosa futura» follows the readings in the same drawing.
                show(plot, band?.plot)
                tag = "glucose_chart_plot"
                contentDescription = (lines + if (showsFuture) band?.lines.orEmpty() else emptyList()).joinToString(". ")
                layoutParams = LinearLayout.LayoutParams(-1, dp(if (wide) 270 else 200)).apply { bottomMargin = dp(8) }
            })
        }
        lines.forEachIndexed { index, line ->
            text(box, line, 13f, ink = R.color.secondary_text).apply {
                tag = "glucose_chart_line_$index"
                inset(this)
                (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(4)
            }
        }
    }

    /**
     * «Glucosa futura» (ADR 0057): the words of the band [ForecastBandBlock] composed, or the real cause there is none.
     * The band itself is drawn after the readings ([drawn]); without a chart to follow it keeps its own drawing.
     */
    private fun forecastBand(band: ForecastBandData?, drawn: Boolean) {
        if (band == null) return
        LinearLayout(context).also { box ->
            box.orientation = LinearLayout.VERTICAL
            content.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(16) })
            box.tag = "forecast_band"
            text(box, R.string.forecast_band_title, 15f, true).apply { (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(2) }
            band.plot?.takeIf { !drawn }?.let { plot ->
                box.addView(ForecastBandCanvas(context).apply {
                    show(plot, color(R.color.accent), color(R.color.status_border), color(R.color.secondary_text),
                        ForecastBandBlock.CUT_LABEL)
                    tag = "forecast_band_plot"
                    contentDescription = band.lines.joinToString(" ")
                    layoutParams = LinearLayout.LayoutParams(-1, dp(150)).apply { bottomMargin = dp(8) }
                })
            }
            // ADR 0080: the estimate in red when it goes out of range and in orange when it nears the limits.
            band.lines.forEachIndexed { index, line ->
                val ink = band.heading.ink?.takeIf { index == 0 }
                text(box, line, if (ink != null) 14f else 13f, ink != null, ink ?: R.color.secondary_text).apply {
                    tag = "forecast_band_line_$index"
                    (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(4)
                }
            }
        }
    }

    /** Diagnóstico (ADR 0057, phase 2): the table of the bench and the state of the seed, as technical lines. */
    private fun forecastBench(lines: List<String>?) {
        if (lines == null) return
        // ADR 0126: long and seldom read, so it is folded until it is wanted.
        val kit = FormKit(context)
        val folded = kit.fold(content, ForecastBenchBlock.TITLE, null, "forecast_bench:fold", false) { }
        kit.foldIcon(content, "forecast_bench:fold", R.drawable.ic_chart, DuoTone.VIOLET)
        folded.also { box ->
            box.tag = "forecast_bench"
            lines.forEachIndexed { index, line ->
                text(box, line, 12f, ink = R.color.secondary_text).apply {
                    tag = "forecast_bench_line_$index"
                    setTextIsSelectable(true)
                }
            }
        }
    }

    /**
     * The lane «Lo que queda por actuar» (ADR 0040): the insulin and carbohydrate series of the single engine as
     * [ActivityLaneBlock] composed them. The first two lines name each series in the colour of its curve. ADR 0068
     * draws its two lanes with the same card, under their own [tag] and, for «¿Y si…?», inside [parent].
     */
    fun activityLane(lane: ActivityLaneData?, tag: String = "activity_lane", parent: LinearLayout = content) {
        if (lane == null) return
        card(parent).also { box ->
            box.tag = tag
            text(box, lane.title, 15f, true)
            lane.plot?.let { plot ->
                box.addView(ActivityLaneCanvas(context).apply {
                    show(plot, color(R.color.lane_insulin), color(R.color.lane_carbs), color(R.color.status_border),
                        color(R.color.secondary_text))
                    this.tag = "${tag}_plot"
                    contentDescription = lane.lines.joinToString(". ")
                    layoutParams = LinearLayout.LayoutParams(-1, dp(96)).apply { bottomMargin = dp(8) }
                })
            }
            lane.lines.forEachIndexed { index, line ->
                val ink = when (index) {
                    0 -> R.color.lane_insulin
                    1 -> R.color.lane_carbs
                    else -> R.color.secondary_text
                }
                text(box, line, 13f, ink = ink).tag = "${tag}_line_$index"
            }
        }
    }

    /**
     * [summary] is the composed insulin summary (ADR 0036): IOB from the single engine, last bolus and latest doses from
     * the local dose ledger, each absent value with its cause. Without it the cells say only that nothing is known.
     */
    private fun home(state: UnavailableOverview, reading: DexcomReadingView?, chart: GlucoseChartData?,
                     summary: HomeSummary?, lane: ActivityLaneData?, band: ForecastBandData?, range: RangeRing?) {
        // ADR 0126: the glucose straight on the page, large, with the ring of the time in range at its side. ADR 0106:
        // the ring is that of the last 24 h, with its figure in words under it and the arrow of a current reading inside.
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            content.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            top.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val shown = range as? RangeRing.Shown
        val current = reading?.current?.takeIf { it.value != null }
        currentGlucose(words, state, reading?.current, 15f, 84f, arrowInRing = shown != null && current != null)
        shown?.let { ring ->
            // Owner report of 2026-12-12: the ring and its arrow take the colour of the current reading: green, orange
            // near the limits, red out. Without a current reading there is no colour to take: the ring is the quiet one.
            val ringInk = when (current?.heading) {
                GlucoseHeading.IN_RANGE -> R.color.glucose_in
                GlucoseHeading.NEAR_LIMIT -> R.color.glucose_near
                GlucoseHeading.OUT_OF_RANGE -> R.color.glucose_out
                null -> R.color.secondary_text
            }
            val column = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                top.addView(this, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            }
            column.addView(ShareRing(context).apply { show(ring.share, color(ringInk), current?.trend) },
                LinearLayout.LayoutParams(dp(98), dp(98)))
            text(column, ring.caption, 13f).apply {
                tag = "range_ring:caption"
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) }
            }
        }
        // The real cause of a figure that is not there, instead of an empty ring.
        (range as? RangeRing.Missing)?.let {
            text(words, it.cause, 13f, ink = R.color.secondary_text).tag = "range_ring:missing"
        }
        glucoseChart(chart, band ?: ForecastBandData(null, emptyList()))
        forecastBand(band, drawn = chart?.plot?.frame != null && band?.plot?.frame != null)
        renderSecondDose?.invoke()
        val metrics = pieces.cells(content)
        val unknown = HomeMetric(context.getString(R.string.unknown))
        listOf(Triple(R.string.iob, summary?.iob ?: unknown, "iob"), Triple(R.string.cob, summary?.cob ?: unknown, "cob"),
            Triple(R.string.last_bolus, summary?.lastBolus ?: HomeMetric(context.getString(R.string.unavailable)),
                "last_bolus")).forEachIndexed { index, (label, metric, name) ->
            card(metrics).also {
                it.layoutParams = pieces.cell(metrics, index == 0, 10)
                it.gravity = Gravity.CENTER_HORIZONTAL
                it.setPadding(dp(8), dp(14), dp(8), dp(8))
                // ADR 0126: each drawing comes from the engine's own figures; without them there is no drawing.
                val drawing = when (name) {
                    "iob" -> lane?.plot?.insulin?.takeIf { points -> points.size > 1 }?.let { points -> InsulinLeft(context).show(points) }
                    "cob" -> (metric.drawing as? HomeMetric.Drawn.Share)?.let { share -> CarbBowl(context).show(share.left) }
                    else -> (metric.drawing as? HomeMetric.Drawn.Since)?.let { since -> SinceClock(context).show(since.nowMinute, since.elapsed) }
                }
                it.addView(drawing ?: android.widget.Space(context), LinearLayout.LayoutParams(dp(74), dp(54)).apply { bottomMargin = dp(8) })
                fun line(value: String, size: Float, bold: Boolean, ink: Int) = text(it, value, size, bold, ink).apply {
                    gravity = Gravity.CENTER
                    (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(2)
                }
                val known = summary != null && metric.value != HomeSummaryText.NO_DATA
                line(metric.value, if (known && metric.value.length < 7) 21f else 16f, summary != null,
                    if (known) R.color.primary_text else R.color.secondary_text).tag = "home:$name"
                line(context.getString(label), 13f, false, R.color.secondary_text)
                metric.detail?.let { detail -> line(detail, 12f, false, R.color.secondary_text).tag = "home:$name:detail" }
            }
        }
        summary?.notes?.forEachIndexed { index, note ->
            text(content, note, 13f, ink = R.color.secondary_text).tag = "home:note:$index"
        }
        content.startRight()
        // ADR 0101: «Calcular bolo» is the one main action of Inicio; ADR 0126: the other ways in are tiles under it.
        button(content, R.string.calculate_link, "link:${Destination.BOLUS.route}") { open(Destination.BOLUS) }.apply {
            Surfaces.primary(this)
            textSize = 19f
            gravity = Gravity.CENTER
            minHeight = dp(64)
            (layoutParams as LinearLayout.LayoutParams).apply { topMargin = dp(6); bottomMargin = dp(18) }
            // The syringe goes next to the words, not at the edge of the button.
            text = android.text.SpannableString("\u2002" + context.getString(R.string.calculate_link)).apply {
                val icon = tinted(R.drawable.ic_syringe, R.color.on_accent, 28)
                setSpan(CentredIcon(icon, dp(10)), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            contentDescription = context.getString(R.string.calculate_link)
        }
        val shortcuts = listOf(Shortcut(Destination.FAVORITES, R.string.favorites, R.drawable.ic_star, DuoTone.AMBER),
            Shortcut(Destination.FOODS, R.string.foods_link, R.drawable.ic_book, DuoTone.TEAL),
            Shortcut(Destination.SCALE, R.string.scale, R.drawable.ic_scale, DuoTone.BLUE),
            Shortcut(Destination.HISTORY, R.string.history, R.drawable.ic_clock, DuoTone.VIOLET))
        shortcuts.chunked(if (pieces.stacks) 2 else 4).forEach { group ->
            val row = LinearLayout(context).apply {
                content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            }
            group.forEach { shortcut(row, it.destination, it.label, it.icon, it.tone) }
        }
        heading(R.string.recent_activity)
        if (summary == null) info(R.string.history_pending, R.string.history_detail) else card().also { box ->
            if (summary.recent.isEmpty()) {
                text(box, summary.recentEmpty, 14f, ink = R.color.secondary_text).tag = "home:recent:empty"
            }
            // ADR 0102: one row per entry: its icon on a tile, what was noted and its time; the line is read whole.
            summary.recentRows.forEachIndexed { index, row -> recentRow(box, row, summary.recent[index], index) }
            // Owner report 2026-12-12: the site of the last bolus stays in view after the dose is noted.
            summary.lastSite?.let { text(box, it, 13f, ink = R.color.secondary_text).tag = "home:last_site" }
        }
        link(Destination.HISTORY, R.string.view_all)
        activityLane(lane)
    }

    private class Shortcut(val destination: Destination, val label: Int, val icon: Int, val tone: DuoTone)

    private fun recentRow(box: LinearLayout, row: RecentRow, line: String, index: Int) {
        if (index > 0) box.addView(android.view.View(context).apply {
            setBackgroundColor(color(R.color.status_border))
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, maxOf(1, dp(1))))
        val dose = row.kind == RecentRow.Kind.DOSE
        val item = pieces.row(box, if (dose) R.drawable.ic_pen else R.drawable.ic_meal, if (dose) DuoTone.BLUE else DuoTone.CARBS,
            row.detail, row.time, titleTag = "home:recent:$index")
        item.contentDescription = line
        Pieces.words(item).importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun menu() {
        // ADR 0126: each group is a grid of tiles, two to a row; one with large fonts.
        val perRow = if (WideScreen.of(context)) 4 else 2
        menuSections.forEach { section ->
            heading(section.title)
            section.links.chunked(perRow).forEach { pair ->
                val row = pieces.cells(content)
                pair.forEachIndexed { index, link ->
                    tile(row, index == 0, link.icon, link.tone, link.label, link.detail, "link:${link.destination.route}") { open(link.destination) }
                }
                evenOut(row, pair.size, perRow)
            }
        }
    }

    /** A last row with one tile keeps the width of the others. */
    private fun evenOut(row: LinearLayout, tiles: Int, perRow: Int, gap: Int = 12) {
        if (row.orientation == LinearLayout.HORIZONTAL) repeat(perRow - tiles) {
            row.addView(android.widget.Space(context), LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(gap) })
        }
    }

    private fun bolus(state: UnavailableOverview, reading: DexcomReadingView?) {
        // Owner decision 2026-12-03: Bolo shows its calculation without blocked buttons or a blocked banner.
        // Owner request 2026-12-04: glucose, where a meal comes from, the chosen meal and the calculation right under it;
        // no explanatory text.
        // ADR 0126: the plate of the chosen meal first and the ways to choose one under it. The glucose of now is in the
        // calculation, in its card; here only when there is none to use, with its cause and the way to type it.
        if (mealChosen()) renderSelection?.invoke() else heading(R.string.meal_title)
        // Where a meal comes from, side by side; stacked with large fonts so no label is cut.
        val sources = LinearLayout(context).apply {
            orientation = if (context.resources.configuration.fontScale > 1.3f) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        }
        listOf(Triple(Destination.MEALS, R.string.manual_drafts_link, R.drawable.ic_meal),
            Triple(Destination.FAVORITES, R.string.favorites, R.drawable.ic_star),
            Triple(Destination.FOODS, R.string.foods_link, R.drawable.ic_book)).forEachIndexed { index, (destination, label, icon) ->
            source(sources, destination, label, icon, listOf(DuoTone.CARBS, DuoTone.AMBER, DuoTone.TEAL)[index])
            if (sources.orientation == LinearLayout.HORIZONTAL) {
                sources.getChildAt(index).apply {
                    layoutParams = LinearLayout.LayoutParams(0, -1, 1f).apply { if (index > 0) marginStart = dp(6) }
                }
            }
        }
        if (!mealChosen()) renderSelection?.invoke() ?: card().also { text(it, R.string.macros_absent, ink = R.color.secondary_text) }
        content.startRight()
        if (reading?.current?.value == null) withoutGlucose(state, reading?.current)
        // ADR 0024: the calculation of the single engine, only in Bolo.
        renderTestCalculation?.invoke()
        // ADR 0047: the registers, the limits and the engine identity live in Historial and Diagnóstico. Owner decision
        // of 2026-12-05 (ADR 0056): the blocking codes too; Bolo still starts the profile read, but shows no
        // «Detalles del bloqueo».
    }

    /** ADR 0126: Bolo without a glucose to use: what happens and why, read whole, and a button to type one. */
    private fun withoutGlucose(state: UnavailableOverview, current: CurrentGlucoseView?) {
        val box = pieces.tinted(content, R.color.non_authoritative_background, R.color.notice_border)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            box.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        row.addView(DuoIcon.tile(context, R.drawable.ic_clock, DuoTone.AMBER, 48),
            LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(14) })
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            row.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        currentGlucose(words, state, current, 14f, 40f)
        typeGlucose()?.let { type -> button(box, R.string.type_glucose, "glucose:type", type).gravity = Gravity.CENTER }
    }

    /** One section of Ajustes while another is open: its icon over its name, on its tile while chosen. */
    private fun settingsTab(row: LinearLayout, section: SettingsSection, chosen: Boolean, first: Boolean) {
        val tab = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            tag = "settings:${section.name}"
            isSelected = chosen
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(section.title)
            setPadding(dp(2), dp(10), dp(2), dp(8))
            minimumHeight = dp(74)
            background = Surfaces.ripple(context,
                if (chosen) Surfaces.box(context, R.color.segment_selected, R.color.accent, 18f)
                else Surfaces.card(context, 18f), radius = 18f)
            setOnClickListener { selectSettings(section) }
            row.addView(this, LinearLayout.LayoutParams(0, -1, 1f).apply { if (!first) marginStart = dp(8) })
        }
        tab.addView(DuoIcon.plain(context, section.icon, section.tone),
            LinearLayout.LayoutParams(dp(26), dp(26)).apply { bottomMargin = dp(6) })
        tab.addView(TextView(context).apply {
            setText(section.title)
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(color(R.color.primary_text))
            if (chosen) setTypeface(typeface, Typeface.BOLD)
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-2, -2))
    }

    /**
     * ADR 0126: Ajustes opens on a grid of its sections, each with one line of what is there. With one open ([selected]),
     * all of them stay at hand in a small strip over it (ADR 0103), so going from one to another needs no way back.
     */
    private fun settings(state: UnavailableOverview, selected: SettingsSection?) {
        if (selected == null) {
            SettingsSection.entries.chunked(2).forEach { pair ->
                val row = pieces.cells(content)
                pair.forEachIndexed { index, section ->
                    tile(row, index == 0, section.icon, section.tone, section.title, section.detail, "settings:${section.name}") {
                        selectSettings(section)
                    }
                }
                evenOut(row, pair.size, 2)
            }
            return
        }
        val perRow = if (pieces.stacks) 2 else 4
        SettingsSection.entries.chunked(perRow).forEach { sections ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
            sections.forEachIndexed { index, section -> settingsTab(row, section, section == selected, index == 0) }
            evenOut(row, sections.size, perRow, 8)
        }
        content.addView(android.widget.Space(context), LinearLayout.LayoutParams(1, dp(8)))
        content.startRight()
        // The clinical profile is editable and saved; the generic "not available yet" line belongs to the other sections.
        if ((selected != SettingsSection.CALCULATION || renderProfile == null) &&
            (selected != SettingsSection.APPEARANCE || renderAppearance == null) &&
            (selected != SettingsSection.LOCK_SCREEN || renderLockScreen == null) &&
            (selected != SettingsSection.ANALYSIS || renderIsfCheck == null) &&
            (selected != SettingsSection.ALERTS || renderAlertSettings == null) &&
            (selected != SettingsSection.VISION || renderPhotoSettings == null) &&
            (selected != SettingsSection.DATA || renderData == null) &&
            (selected != SettingsSection.NIGHTSCOUT || renderNightscout == null) &&
            (selected != SettingsSection.DEXCOM || renderDexcomWrites == null)) {
            text(content, R.string.settings_detail, 14f, ink = R.color.secondary_text)
        }
        when (selected) {
            SettingsSection.CALCULATION -> {
                // Local capture (ADR 0012); the test calculation of Bolo reads the confirmed version (ADR 0024).
                if (renderProfile != null) renderProfile.invoke() else {
                    info(R.string.clinical_parameters, R.string.clinical_fields)
                    disabled(R.string.save_profile_disabled, "save_profile")
                }
            }
            // ADR 0092: the reading state, then the notes Next writes in the Dexcom app.
            SettingsSection.DEXCOM -> {
                glucose(state)
                renderDexcomWrites?.invoke()
            }
            SettingsSection.NIGHTSCOUT -> renderNightscout?.invoke() ?: info(R.string.nightscout, R.string.external_detail)
            // ADR 0059: bolus_ai's «Comprobar ISF», computed by the single engine from the local registers.
            SettingsSection.ANALYSIS -> renderIsfCheck?.invoke() ?: info(R.string.check_isf, R.string.isf_check_detail)
            // ADR 0036: the doses stored in this phone are listed in Historial.
            // ADR 0070: the local backup; the link to Historial stays below it.
            SettingsSection.DATA -> {
                renderData?.invoke()
                link(Destination.HISTORY)
            }
            SettingsSection.VISION -> renderPhotoSettings?.invoke() ?: info(selected.title, R.string.external_detail)
            SettingsSection.APPEARANCE -> renderAppearance?.invoke() ?: info(R.string.appearance, R.string.appearance_detail)
            SettingsSection.LOCK_SCREEN -> renderLockScreen?.invoke() ?: info(R.string.lock_screen_title, R.string.lock_screen_help)
            SettingsSection.ALERTS -> renderAlertSettings?.invoke() ?: info(R.string.alerts_title, R.string.alerts_detail)
        }
    }

    /** Folded technical counts of the Dexcom log (ADR 0021, F3). No glucose value is ever shown here. */
    private fun dexcomLog(view: DexcomLogView) {
        check(view.lines.isNotEmpty()) { "dexcom_log.empty" }
        card().also { text(it, R.string.dexcom_log_title, 17f, true); text(it, R.string.dexcom_log_detail, ink = R.color.secondary_text) }
        val lines = text(content, view.lines.joinToString("\n"), 12f, ink = R.color.secondary_text)
        lines.isVisible = view.open
        lines.tag = "dexcom_log_lines"
        lines.setTextIsSelectable(true)
        button(content, R.string.dexcom_log_toggle, "dexcom_log_toggle") {
            lines.isVisible = !lines.isVisible
            view.toggled(lines.isVisible)
        }
    }

    /** One code per line (ADR 0017, A5 of ADR 0016). Folded unless the activity kept it open on this screen (B7). */
    private fun details(blocking: BlockingView?) {
        val view = requireNotNull(blocking) { "blocking_details.missing" }
        check(view.lines.isNotEmpty()) { "blocking_details.empty" }
        val codes = text(content, view.lines.joinToString("\n"), 12f, ink = R.color.secondary_text)
        codes.isVisible = view.open
        codes.tag = "blocking_codes"
        codes.setTextIsSelectable(true)
        button(content, R.string.technical_details, "details") {
            codes.isVisible = !codes.isVisible
            view.toggled(codes.isVisible)
        }
    }

    private fun glucoseTitle(key: GlucoseStatusMessageKey): Int = when (key) {
        GlucoseStatusMessageKey.MISSING -> R.string.glucose_status_missing
        GlucoseStatusMessageKey.INVALID -> R.string.glucose_status_invalid
        GlucoseStatusMessageKey.EXPIRED -> R.string.glucose_status_expired
        GlucoseStatusMessageKey.UNKNOWN -> R.string.glucose_status_unknown
        GlucoseStatusMessageKey.INCOMPLETE -> R.string.glucose_status_incomplete
        GlucoseStatusMessageKey.CONFLICTING -> R.string.glucose_status_conflicting
        GlucoseStatusMessageKey.PERMISSION_DENIED -> R.string.glucose_status_permission_denied
        GlucoseStatusMessageKey.SOURCE_UNAVAILABLE -> R.string.glucose_status_source_unavailable
        GlucoseStatusMessageKey.AUTHENTICATION_FAILED -> R.string.glucose_status_authentication_failed
        GlucoseStatusMessageKey.CLOCK_ANOMALY -> R.string.glucose_status_clock_anomaly
        GlucoseStatusMessageKey.PARSE_FAILED -> R.string.glucose_status_parse_failed
        GlucoseStatusMessageKey.PERSISTENCE_FAILED -> R.string.glucose_status_persistence_failed
        GlucoseStatusMessageKey.POLICY_NOT_APPROVED -> R.string.glucose_status_policy_not_approved
    }
}

/** An icon that stands in for one character, centred on its line and with [gap] after it. */
private class CentredIcon(private val icon: android.graphics.drawable.Drawable, private val gap: Int) : android.text.style.ReplacementSpan() {
    override fun getSize(paint: android.graphics.Paint, text: CharSequence?, start: Int, end: Int,
                         fm: android.graphics.Paint.FontMetricsInt?): Int = icon.bounds.width() + gap

    override fun draw(canvas: android.graphics.Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int,
                      bottom: Int, paint: android.graphics.Paint) {
        val metrics = paint.fontMetrics
        canvas.withTranslation(x, y + (metrics.ascent + metrics.descent) / 2f - icon.bounds.height() / 2f) { icon.draw(this) }
    }
}
