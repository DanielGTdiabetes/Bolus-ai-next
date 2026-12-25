package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.ViewModel
import org.bolusai.externalsync.ConnectionCheck
import org.bolusai.externalsync.DecimalText
import org.bolusai.externalsync.Delivery
import org.bolusai.externalsync.DeliveryKind
import org.bolusai.externalsync.DeliveryState
import org.bolusai.externalsync.ExternalSyncSettings
import org.bolusai.meallog.MealLogRead
import org.bolusai.next.R
import org.bolusai.next.externalsync.ExternalSettingsCodes
import org.bolusai.next.externalsync.ExternalSettingsRead
import org.bolusai.next.externalsync.ExternalSettingsRules
import org.bolusai.next.externalsync.ExternalSync
import org.bolusai.next.externalsync.ExternalSyncRead
import org.bolusai.next.externalsync.ExternalSyncSnapshot
import org.bolusai.next.externalsync.ManualResult
import org.bolusai.next.externalsync.SecretChange
import org.bolusai.next.externalsync.StoredExternalSettings
import org.bolusai.status.StatusItem
import java.time.ZoneId

/** The typed Nightscout form; the secret typed here is kept only until «Guardar» and is never shown back. */
internal data class NightscoutForm(
    val address: String,
    val secret: String,
    val removeSecret: Boolean,
    val treatments: Boolean,
    val glucose: Boolean,
) {
    /** Never prints the typed secret (ADR 0092). */
    override fun toString(): String = "NightscoutForm(address=$address, secret=<hidden>, removeSecret=$removeSecret, " +
        "treatments=$treatments, glucose=$glucose)"
}

/**
 * The entries with a tap in progress. A tap enters on the main thread and leaves on the external-sync worker, so the set
 * is safe for both (review M7); a second tap on the same entry while the first runs does nothing.
 */
internal class SlotGate {
    private val busy: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun enter(slot: String): Boolean = busy.add(slot)
    fun leave(slot: String) { busy.remove(slot) }
    fun busy(slot: String): Boolean = slot in busy
}

internal data class DexcomForm(val dexcom: Boolean, val rapid: Boolean, val basal: Boolean, val carbs: Boolean)

/**
 * State of the external writes for the screens (ADR 0092): the stored switches, the outbox, whether the Dexcom app can
 * take notes, the two forms and what each tap answered. Every read runs on the external-sync worker; [changed] is told
 * on that worker and the activity repaints on the main thread.
 */
internal class ExternalSyncModel : ViewModel() {
    var stored: StoredExternalSettings? = null
        private set
    var settingsFailure: String? = null
        private set
    var snapshot: ExternalSyncSnapshot? = null
        private set
    var snapshotFailure: String? = null
        private set
    var dexcomAvailable: Boolean? = null
        private set
    var nightscout: NightscoutForm? = null
    var dexcom: DexcomForm? = null
    /** Code of the last «Guardar» that was not stored, shown until the next action; null after a save. */
    var notice: String? = null
    var saved: Boolean = false
    var check: ConnectionCheck? = null
    var checking: Boolean = false
    /** What a tap on an entry answered, by «eventId:kind»; written on the worker and read on the main thread. */
    val results: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap()
    private val busy = SlotGate()
    @Volatile var loaded = false
        private set

    var changed: (() -> Unit)? = null

    fun settings(): ExternalSyncSettings = stored?.settings ?: ExternalSyncSettings()

    /** Reads the switches, the outbox and the Dexcom receiver; tells [changed] only when something differs. */
    fun load(context: Context) {
        val app = context.applicationContext
        ExternalSync.background {
            val settingsRead = try { ExternalSync.settings(app).read() } catch (_: RuntimeException) {
                ExternalSettingsRead.Failed(ExternalSettingsCodes.UNREADABLE)
            }
            val outbox = try { ExternalSync.snapshot(app) } catch (_: RuntimeException) {
                ExternalSyncRead.Failed(org.bolusai.externalsync.ExternalSyncCodes.STORE_READ_FAILED)
            }
            val receiver = try { ExternalSync.dexcomAvailable(app) } catch (_: RuntimeException) { false }
            val newStored = (settingsRead as? ExternalSettingsRead.Loaded)?.stored
            val newSettingsFailure = (settingsRead as? ExternalSettingsRead.Failed)?.code
            val newSnapshot = (outbox as? ExternalSyncRead.Available)?.snapshot
            val newSnapshotFailure = (outbox as? ExternalSyncRead.Failed)?.code
            val differs = !loaded || newStored != stored || newSettingsFailure != settingsFailure ||
                newSnapshot != snapshot || newSnapshotFailure != snapshotFailure || receiver != dexcomAvailable
            stored = newStored
            settingsFailure = newSettingsFailure
            snapshot = newSnapshot
            snapshotFailure = newSnapshotFailure
            dexcomAvailable = receiver
            loaded = true
            if (differs) changed?.invoke()
        }
    }

    /** The forms start from what is stored, once it is read; a form being typed is kept. */
    fun openForms() {
        val current = stored ?: return
        if (nightscout == null) nightscout = NightscoutForm(current.address.orEmpty(), "", false,
            current.settings.nightscoutTreatments.on, current.settings.nightscoutGlucose.on)
        if (dexcom == null) dexcom = DexcomForm(current.settings.dexcom.on, current.settings.dexcomRapid.on,
            current.settings.dexcomBasal.on, current.settings.dexcomCarbs.on)
    }

    fun saveNightscout(context: Context, now: Long) {
        val form = nightscout ?: return
        val secret = when {
            form.removeSecret -> SecretChange.Remove
            form.secret.isNotEmpty() -> SecretChange.Replace(form.secret)
            else -> SecretChange.Keep
        }
        val app = context.applicationContext
        notice = ExternalSync.settings(app).saveNightscout(ExternalSettingsRules.address(form.address), secret,
            form.treatments, form.glucose, now)
        saved = notice == null
        if (saved) {
            nightscout = null
            dexcom = null
            ExternalSync.schedule(app)
        }
        load(app)
    }

    fun saveDexcom(context: Context, now: Long) {
        val form = dexcom ?: return
        val app = context.applicationContext
        notice = ExternalSync.settings(app).saveDexcom(form.dexcom, form.rapid, form.basal, form.carbs, now)
        saved = notice == null
        if (saved) {
            nightscout = null
            dexcom = null
            ExternalSync.schedule(app)
        }
        load(app)
    }

    fun test(context: Context) {
        val form = nightscout ?: return
        checking = true
        check = null
        ExternalSync.testConnection(context, form.address, form.secret) { result ->
            checking = false
            check = result
            changed?.invoke()
        }
    }

    /** A tap on «Enviar a …» or «Reintentar» under an entry; a second tap while the first runs does nothing. */
    fun act(context: Context, eventId: String, kind: DeliveryKind, action: EntryAction) {
        val slot = "$eventId:${kind.code}"
        if (!busy.enter(slot)) return
        results[slot] = ExternalSyncText.SENDING
        changed?.invoke()
        val app = context.applicationContext
        val done: (ManualResult) -> Unit = { result ->
            results[slot] = when (result) {
                is ManualResult.Refused -> ExternalSyncText.refused(result.code)
                is ManualResult.Done -> when (result.delivery.state) {
                    DeliveryState.SENT -> "enviado ahora"
                    else -> "ahora: ${ExternalSyncText.state(result.delivery, ZoneId.systemDefault())}"
                }
            }
            busy.leave(slot)
            load(app)
        }
        when (action) {
            is EntryAction.Send -> ExternalSync.sendByHand(app, action.kind, action.eventId, done)
            is EntryAction.Retry -> ExternalSync.retry(app, action.key, action.acceptDuplicate, done)
        }
    }
}

/** The kinds an entry of Historial or Basal can be sent as, with the keys its delivery may have. */
internal object ExternalSyncTargets {
    fun dose(eventId: String): List<Pair<DeliveryKind, List<String>>> = listOf(
        DeliveryKind.DEXCOM_RAPID to listOf(Delivery.key(DeliveryKind.DEXCOM_RAPID, eventId)),
        DeliveryKind.NIGHTSCOUT_TREATMENT to listOf(Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, eventId)),
    )

    /** A meal noted with its dose goes to Nightscout inside the dose's treatment; Dexcom takes only its hydrates. */
    fun meal(eventId: String, meals: MealLogRead?): List<Pair<DeliveryKind, List<String>>> {
        val meal = (meals as? MealLogRead.Available)?.state?.let { it.meals + it.voided + it.replaced }
            ?.firstOrNull { it.eventId == eventId }
        val grams = meal?.carbsText?.let(DecimalText::gramsHalfUp)
        val nightscout = listOfNotNull(Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, eventId),
            meal?.doseEventId?.let { Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, it) })
        return listOfNotNull(
            (DeliveryKind.DEXCOM_CARBS to listOf(Delivery.key(DeliveryKind.DEXCOM_CARBS, eventId))).takeIf { grams == null || grams > 0 },
            DeliveryKind.NIGHTSCOUT_TREATMENT to nightscout,
        )
    }

    fun basal(eventId: String): List<Pair<DeliveryKind, List<String>>> =
        listOf(DeliveryKind.DEXCOM_BASAL to listOf(Delivery.key(DeliveryKind.DEXCOM_BASAL, eventId)))
}

/** «Estado»: the three items of the external writes, read without creating anything. */
internal object ExternalSyncStatus {
    fun items(context: Context, zone: ZoneId): List<StatusItem> {
        val app = context.applicationContext
        val settings = when (val read = ExternalSync.settings(app).read()) {
            is ExternalSettingsRead.Failed -> return listOf(StatusItem(ExternalSyncText.STATUS_ID,
                org.bolusai.status.StatusGroup.SOURCES, ExternalSyncText.STATUS_TITLE, org.bolusai.status.StatusLevel.ERROR,
                ExternalSyncText.notice(read.code), read.code))
            is ExternalSettingsRead.Loaded -> read.stored.settings
        }
        return when (val outbox = ExternalSync.snapshot(app)) {
            is ExternalSyncRead.Failed -> ExternalSyncText.status(settings, null, outbox.code, zone)
            is ExternalSyncRead.Available -> ExternalSyncText.status(settings, outbox.snapshot, null, zone)
        }
    }
}

/** Small views shared by the screens of the external writes; they own nothing. */
private class SyncViews(private val context: Context) {
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    fun label(parent: LinearLayout, text: String, tag: String? = null, size: Float = 15f, bold: Boolean = false,
              ink: Int = R.color.primary_text) = TextView(context).apply {
        this.text = text
        this.tag = tag
        textSize = size
        setTextColor(context.getColor(ink))
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setTextIsSelectable(true)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
        parent.addView(this)
    }

    fun button(parent: LinearLayout, text: String, tag: String, enabled: Boolean = true, run: () -> Unit) = Button(context).apply {
        this.text = text
        this.tag = tag
        isAllCaps = false
        isEnabled = enabled
        setOnClickListener { run() }
        parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        Surfaces.button(this) // ADR 0103
    }

    /** ADR 0126: one switch in its card, with its icon; [since] is the line under it. The same control as before. */
    fun check(parent: LinearLayout, icon: Int, tone: DuoTone, text: String, tag: String, checked: Boolean, enabled: Boolean = true,
              since: Pair<String, String>? = null, changed: (Boolean) -> Unit) {
        val kit = ProfileViews(context)
        val card = kit.card(parent)
        val row = kit.horizontal(card)
        row.addView(DuoIcon.tile(context, icon, tone, 48).apply { if (!enabled) alpha = 0.5f },
            LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(14) })
        val box = CheckBox(context).apply {
            this.text = text
            this.tag = tag
            Surfaces.switch(this)
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            isChecked = checked
            kit.enable(this, enabled)
            setOnCheckedChangeListener { _, value -> changed(value) }
        }
        row.addView(box, LinearLayout.LayoutParams(0, -2, 1f))
        since?.let { (line, lineTag) -> label(card, line, lineTag, 13f, ink = R.color.secondary_text) }
    }

    /** A state with its icon, in the colour of what it says. */
    fun state(parent: LinearLayout, text: String, tag: String, good: Boolean) {
        val pieces = Pieces(context)
        val card = pieces.tinted(parent, if (good) R.color.ok_background else R.color.danger_surface,
            if (good) R.color.ok_border else R.color.danger_border)
        val row = ProfileViews(context).horizontal(card)
        val mark = if (good) DuoIcon.plain(context, R.drawable.ic_shield, DuoTone.GREEN) else android.widget.ImageView(context).apply {
            setImageDrawable(requireNotNull(context.getDrawable(R.drawable.ic_warning)).mutate().apply { setTint(context.getColor(R.color.danger_text)) })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        row.addView(mark,
            LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(12) })
        label(row, text, tag, 15f, ink = if (good) R.color.ok_text else R.color.danger_text).layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    }

    /** A text field; a [secret] one shows dots, is never autofilled or kept by the system, and is never prefilled. */
    fun field(parent: LinearLayout, tag: String, value: String, hint: String, type: Int, secret: Boolean = false,
              changed: (String) -> Unit) = EditText(context).apply {
        this.tag = tag
        this.hint = hint
        contentDescription = hint
        isSingleLine = true
        inputType = type
        setText(value)
        if (secret) {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            isSaveEnabled = false
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { changed(s?.toString().orEmpty()) }
        })
        parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        Surfaces.field(this) // ADR 0103
    }
}

/** Ajustes → Nightscout: a plain form (ADR 0034) with one «Guardar» and «Probar conexión». */
internal class NightscoutSettingsScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: ExternalSyncModel,
    private val zone: ZoneId,
    private val save: () -> Unit,
    private val test: () -> Unit,
    private val repaint: () -> Unit,
) {
    private val views = SyncViews(context)

    fun render() {
        views.label(content, ExternalSyncText.NS_ABOUT, "nightscout:about", 13f, ink = R.color.secondary_text)
        model.settingsFailure?.let { views.label(content, ExternalSyncText.notice(it), "nightscout:failure", ink = R.color.error_text) }
        model.openForms()
        val stored = model.stored
        val form = model.nightscout
        if (stored == null || form == null) {
            if (model.settingsFailure == null) views.label(content, ExternalSyncText.LOADING,
                "nightscout:loading", 13f, ink = R.color.secondary_text)
            return
        }
        model.notice?.let { views.label(content, ExternalSyncText.notice(it), "nightscout:notice", ink = R.color.error_text) }
        views.label(content, ExternalSyncText.ADDRESS, size = 13f, ink = R.color.secondary_text)
        views.field(content, "nightscout:address", form.address, ExternalSyncText.ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI) {
            model.nightscout = model.nightscout?.copy(address = it); model.saved = false
        }
        views.label(content, ExternalSyncText.ADDRESS_HELP, size = 12f, ink = R.color.secondary_text)
        views.label(content, when {
            form.removeSecret -> ExternalSyncText.SECRET_WILL_REMOVE
            stored.secretSaved -> ExternalSyncText.SECRET_SAVED
            else -> ExternalSyncText.SECRET_NONE
        }, "nightscout:secret_state")
        views.field(content, "nightscout:secret", form.secret, ExternalSyncText.SECRET_NEW,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, secret = true) {
            model.nightscout = model.nightscout?.copy(secret = it); model.saved = false
        }
        if (stored.secretSaved) {
            views.button(content, if (form.removeSecret) ExternalSyncText.KEEP_SECRET else ExternalSyncText.REMOVE_SECRET,
                "nightscout:remove_secret") {
                model.nightscout = model.nightscout?.copy(removeSecret = !form.removeSecret); model.saved = false; repaint()
            }.also { if (!form.removeSecret) Surfaces.danger(it) }
        }
        views.check(content, R.drawable.ic_meal, DuoTone.AMBER, ExternalSyncText.TREATMENTS, "nightscout:treatments", form.treatments,
            since = ExternalSyncText.since(stored.settings.nightscoutTreatments, zone)?.let { it to "nightscout:treatments_since" }) {
            model.nightscout = model.nightscout?.copy(treatments = it); model.saved = false
        }
        views.check(content, R.drawable.ic_pulse, DuoTone.TEAL, ExternalSyncText.GLUCOSE, "nightscout:glucose", form.glucose,
            since = ExternalSyncText.since(stored.settings.nightscoutGlucose, zone)?.let { it to "nightscout:glucose_since" }) {
            model.nightscout = model.nightscout?.copy(glucose = it); model.saved = false
        }
        if (model.saved) views.label(content, ExternalSyncText.SAVED, "nightscout:saved")
        views.button(content, ExternalSyncText.SAVE, "nightscout:save", run = save).also { Surfaces.primary(it) }
        views.button(content, if (model.checking) ExternalSyncText.TESTING else ExternalSyncText.TEST, "nightscout:test",
            !model.checking, test)
        model.check?.let { views.state(content, ExternalSyncText.check(it), "nightscout:check", it == ConnectionCheck.Reachable) }
    }
}

/** Ajustes → Dexcom, below the state of the readings: the notes Next writes in the Dexcom app, with one «Guardar». */
internal class DexcomWritesScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: ExternalSyncModel,
    private val zone: ZoneId,
    private val save: () -> Unit,
    private val repaint: () -> Unit,
) {
    private val views = SyncViews(context)

    fun render() {
        views.label(content, ExternalSyncText.DEXCOM_TITLE, size = 18f, bold = true)
        views.label(content, ExternalSyncText.DEXCOM_ABOUT, "dexcom_writes:about", 13f, ink = R.color.secondary_text)
        model.settingsFailure?.let { views.label(content, ExternalSyncText.notice(it), "dexcom_writes:failure", ink = R.color.error_text) }
        val receiver = ExternalSyncText.receiver(model.dexcomAvailable)
        model.dexcomAvailable?.let { views.state(content, receiver, "dexcom_writes:receiver", it) }
            ?: views.label(content, receiver, "dexcom_writes:receiver")
        model.openForms()
        val stored = model.stored ?: return
        val form = model.dexcom ?: return
        model.notice?.let { views.label(content, ExternalSyncText.notice(it), "dexcom_writes:notice", ink = R.color.error_text) }
        views.check(content, R.drawable.ic_pulse, DuoTone.TEAL, ExternalSyncText.DEXCOM, "dexcom_writes:on", form.dexcom,
            since = ExternalSyncText.since(stored.settings.dexcom, zone)?.let { it to "dexcom_writes:since" }) {
            model.dexcom = model.dexcom?.copy(dexcom = it); model.saved = false; repaint()
        }
        views.check(content, R.drawable.ic_pen, DuoTone.BLUE, ExternalSyncText.RAPID, "dexcom_writes:rapid", form.rapid, form.dexcom) {
            model.dexcom = model.dexcom?.copy(rapid = it); model.saved = false
        }
        views.check(content, R.drawable.ic_pen, DuoTone.GREEN, ExternalSyncText.BASAL, "dexcom_writes:basal", form.basal, form.dexcom) {
            model.dexcom = model.dexcom?.copy(basal = it); model.saved = false
        }
        views.check(content, R.drawable.ic_meal, DuoTone.AMBER, ExternalSyncText.CARBS, "dexcom_writes:carbs", form.carbs, form.dexcom) {
            model.dexcom = model.dexcom?.copy(carbs = it); model.saved = false
        }
        if (model.saved) views.label(content, ExternalSyncText.SAVED, "dexcom_writes:saved")
        views.button(content, ExternalSyncText.SAVE, "dexcom_writes:save", run = save).also { Surfaces.primary(it) }
    }
}

/** The lines under one entry of Historial or Basal, with their buttons. */
internal object ExternalSyncEntryViews {
    fun render(context: Context, parent: LinearLayout, lines: List<EntrySyncLine>, tap: (EntrySyncLine) -> Unit) {
        val views = SyncViews(context)
        // ADR 0103: each destination in one line, its state on the left and, when there is one, its action as a link.
        lines.forEach { line ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                parent.addView(this, LinearLayout.LayoutParams(-1, -2))
            }
            views.label(row, line.text, line.tag, 12f, ink = R.color.secondary_text).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            line.button?.let { text ->
                ProfileViews(context).inline(row, text, "${line.tag}:button", true) { tap(line) }.apply {
                    textSize = 13f
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
                    setPadding((8 * context.resources.displayMetrics.density).toInt(), paddingTop, 0, paddingBottom)
                }
            }
        }
    }
}

/** Diagnóstico: the three items of «Estado» and every delivery not yet settled, with its key and code. */
internal object ExternalSyncDiagnostics {
    private const val SHOWN = 20

    fun lines(model: ExternalSyncModel, zone: ZoneId): List<String> {
        val items = ExternalSyncText.status(model.settings(), model.snapshot, model.snapshotFailure ?: model.settingsFailure, zone)
        val open = model.snapshot?.deliveries?.values.orEmpty()
            .filter { it.state != DeliveryState.SENT && it.state != DeliveryState.WITHDRAWN && it.state != DeliveryState.CANCELLED &&
                it.state != DeliveryState.EXPIRED }
            .sortedByDescending { it.occurredAtEpochMs }
        return items.map { "${it.title}: ${it.summary}" + (it.code?.let { code -> " [$code]" }.orEmpty()) } +
            open.take(SHOWN).map { "${it.key} · ${it.state.code}" + (it.code?.let { code -> " · $code" }.orEmpty()) } +
            listOfNotNull(if (open.size > SHOWN) "… ${open.size - SHOWN} más" else null)
    }

    fun render(context: Context, parent: LinearLayout, model: ExternalSyncModel, zone: ZoneId) {
        val views = SyncViews(context)
        val card = ProfileViews(context).card(parent)
        views.label(card, ExternalSyncText.STATUS_TITLE, "diagnostics:external_sync:title", 17f, true)
        views.label(card, lines(model, zone).joinToString("\n"), "diagnostics:external_sync", 12f, ink = R.color.secondary_text)
    }
}
