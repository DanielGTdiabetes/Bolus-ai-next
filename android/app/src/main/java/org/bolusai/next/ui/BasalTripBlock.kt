package org.bolusai.next.ui

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalReminderTime
import org.bolusai.basal.BasalTripCodes
import org.bolusai.basal.BasalTripPlan
import org.bolusai.basal.TripDirection
import org.bolusai.next.R
import org.bolusai.next.basal.AndroidTripCities
import org.bolusai.next.basal.BasalTripChange
import org.bolusai.next.basal.BasalTripEditing
import org.bolusai.next.basal.BasalTripForm
import org.bolusai.next.basal.BasalTripRead
import org.bolusai.next.basal.BasalTripStore
import org.bolusai.next.basal.BasalTripText
import org.bolusai.next.basal.BasalTrips
import org.bolusai.next.basal.TripCitySearch
import org.bolusai.next.basal.TripPlace
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What «Voy a viajar» keeps while the activity lives: the trip as stored, the open form and why it was not saved. */
internal class BasalTripModel(val store: BasalTripStore) : ViewModel() {
    var state: BasalTripRead? = null
        private set
    var form: BasalTripForm? = null
    var rejection: String? = null
    var howOpen = false

    fun load() {
        state = store.read()
    }

    fun reset() {
        form = null
        rejection = null
        howOpen = false
        state = null
    }

    /** Whether a trip, or why it is not known, is drawn before «Anotar basal»; without one only the way in is offered. */
    fun leads(nowEpochMs: Long): Boolean {
        if (state == null) load()
        return when (val read = state) {
            is BasalTripRead.Available -> read.trip?.let(BasalTrips::plan)?.let {
                it !is BasalTripPlan.Ready || !BasalTrips.over(it, nowEpochMs)
            } == true
            else -> true
        }
    }

    override fun onCleared() = store.close()
}

/**
 * The card of «Voy a viajar» in Basal (ADR 0124): the way in, the form with one «Guardar», or the plan of the saved
 * trip. It only shows the plan: it writes to no log, fills in no other form and offers no button to note a dose.
 */
internal class BasalTripCard(
    private val context: Context,
    private val content: LinearLayout,
    private val model: BasalTripModel,
    private val phoneZoneId: String,
    private val nowEpochMs: Long,
    private val basal: BasalLogRead?,
    private val reminder: BasalReminderTime?,
    /** Repaints the screen. */
    private val refresh: () -> Unit,
    /** Repaints with the card in view, once the trip is stored. */
    private val saved: () -> Unit,
) {
    private val kit = FormKit(context)
    private val pieces = Pieces(context)
    private val city = AndroidTripCities::name

    fun render() {
        val form = model.form
        if (form != null) return form(form)
        when (val read = model.state) {
            null -> Unit
            is BasalTripRead.Failed -> {
                val box = kit.card(content, BasalTripText.TITLE, "basal:trip")
                kit.views.text(box, BasalTripText.unavailable(read.code), "basal:trip:state", ink = R.color.error_text)
            }
            is BasalTripRead.Available -> {
                val plan = read.trip?.let(BasalTrips::plan)
                if (plan == null || (plan is BasalTripPlan.Ready && BasalTrips.over(plan, nowEpochMs))) wayIn(read)
                else plan(read, plan)
            }
        }
    }

    private fun wayIn(read: BasalTripRead.Available) = kit.opener(content, R.drawable.ic_clock, DuoTone.TEAL, BasalTripText.TITLE,
        "La basal con cambio de hora", "basal:trip:open") {
        model.rejection = null
        model.form = BasalTripEditing.new(AndroidTripCities.city(phoneZoneId), basal, reminder, read.trip)
        saved()
    }

    private fun plan(read: BasalTripRead.Available, plan: BasalTripPlan) {
        val box = kit.card(content, BasalTripText.TITLE, "basal:trip")
        val doses = (basal as? BasalLogRead.Available)?.state?.doses
        when (plan) {
            is BasalTripPlan.Refused -> kit.views.text(box, BasalTripText.refused(plan.code), "basal:trip:state", ink = R.color.error_text)
            is BasalTripPlan.Ready -> {
                val view = BasalTripText.view(plan, nowEpochMs, doses, reminder != null, city)
                kit.views.help(box, view.route, "basal:trip:route")
                view.now?.let { kit.views.text(box, it, "basal:trip:now", 17f, bold = true) }
                view.ways.forEachIndexed { w, way ->
                    kit.views.divider(box)
                    kit.views.help(box, way.heading, "basal:trip:way:$w").setPadding(0, kit.dp(10), 0, kit.dp(2))
                    way.rows.forEachIndexed { r, row ->
                        // ADR 0126: one dose per row, from the first to the last.
                        pieces.row(box, R.drawable.ic_pen, DuoTone.AMBER, row.line, row.other, titleTag = "basal:trip:way:$w:$r",
                            detailTag = "basal:trip:way:$w:$r:other")
                        row.noted?.let {
                            kit.views.text(box, it, "basal:trip:way:$w:$r:noted", 14f,
                                ink = if (row.differs) R.color.error_text else R.color.secondary_text)
                        }
                    }
                    way.unchanged.forEachIndexed { l, line ->
                        kit.views.text(box, line, "basal:trip:way:$w:same:$l", if (l == 0) 17f else 14f, bold = l == 0)
                    }
                }
                view.latest?.let { kit.views.help(box, it, "basal:trip:latest") }
                if (doses == null) kit.views.text(box, BasalText.unavailable((basal as? BasalLogRead.Failed)?.code ?: "basal_log.read_pending"),
                    "basal:trip:log", 14f, ink = R.color.error_text)
                view.reminder?.let { kit.views.help(box, it, "basal:trip:reminder") }
            }
        }
        val notice = pieces.tinted(box, R.color.tile_amber, R.color.notice_border)
        kit.views.text(notice, BasalTripText.NOTHING_NOTED, "basal:trip:nothing_noted", 14f)
        val actions = kit.columns(box)
        kit.views.secondary(kit.cell(actions), BasalTripText.CHANGE, "basal:trip:change", true) {
            read.trip?.let { model.form = BasalTripEditing.edit(it, AndroidTripCities::city) }
            model.rejection = null
            saved()
        }
        kit.views.danger(kit.cell(actions), BasalTripText.CANCEL_TRIP, "basal:trip:cancel", true) {
            AlertDialog.Builder(context).setMessage(BasalTripText.CANCEL_QUESTION)
                .setNegativeButton(BasalTripText.KEEP, null)
                .setPositiveButton(BasalTripText.CANCEL_TRIP) { _, _ ->
                    model.rejection = model.store.save(null, nowEpochMs)
                    model.load()
                    refresh()
                }
                .show()
        }
        model.rejection?.let { kit.views.text(box, BasalTripText.notStored(it), "basal:trip:rejected", 14f, ink = R.color.error_text) }
        val how = kit.foldRow(box, BasalTripText.HOW_TITLE, null, "basal:trip:how", model.howOpen) { model.howOpen = it }
        BasalTripText.HOW.forEach { kit.views.help(how, it) }
    }

    private fun form(form: BasalTripForm) {
        val box = kit.card(content, BasalTripText.TITLE, "basal:trip")
        fun update(change: (BasalTripForm) -> BasalTripForm) { model.form = model.form?.let(change) }
        var hour: EditText? = null
        var hourFrom: View? = null
        place(box, BasalTripText.HOME, "basal:trip:home", { it.home }) {
            val dropped = model.form?.hourOfDose == true
            update { f -> BasalTripEditing.withHome(f, it) }
            // The hour proposed belonged to the clock of the other city: the field empties with it.
            if (dropped && model.form?.hourOfDose == false) {
                hour?.setText("")
                hourFrom?.visibility = View.GONE
            }
        }
        place(box, BasalTripText.DESTINATION, "basal:trip:destination", { it.destination }) { update { f -> f.copy(destination = it) } }
        moment(box, BasalTripText.DEPARTURE, "basal:trip:departure", { it.departure }) { v -> update { it.copy(departure = v) } }
        moment(box, BasalTripText.RETURN, "basal:trip:return", { it.back }) { v -> update { it.copy(back = v) } }
        kit.field(box, BasalTripText.UNITS, "basal:trip:units", form.units) { v -> update { if (v == it.units) it else it.copy(units = v, unitsFrom = null) } }
        form.unitsFrom?.let { kit.views.help(box, it, "basal:trip:units:from") }
        hour = kit.field(box, BasalTripText.HOUR, "basal:trip:hour", form.hour) { v ->
            update { if (v == it.hour) it else it.copy(hour = v, hourFrom = null, hourOfDose = false) }
        }.apply { inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME }
        hourFrom = form.hourFrom?.let { kit.views.help(box, it, "basal:trip:hour:from") }
        if (form.askOutbound) direction(box, BasalTripText.ASK_OUT, "basal:trip:out", form.outbound) { d -> update { it.copy(outbound = d) } }
        if (form.askInbound) direction(box, BasalTripText.ASK_BACK, "basal:trip:back", form.inbound) { d -> update { it.copy(inbound = d) } }
        model.rejection?.let { code ->
            val stored = code.startsWith("basal_trip.write") || code.startsWith("basal_trip.unsupported") || code.startsWith("basal_trip.unavailable")
            kit.views.text(box, if (stored) BasalTripText.notStored(code) else BasalTripText.refused(code), "basal:trip:rejected", 14f,
                ink = R.color.error_text)
        }
        kit.views.primary(box, BasalTripText.SAVE, "basal:trip:save", true, ::save)
        kit.views.secondary(box, BasalTripText.CLOSE, "basal:trip:close", true) {
            model.form = null
            model.rejection = null
            refresh()
        }
    }

    private fun save() {
        val form = model.form ?: return
        val stored = (model.state as? BasalTripRead.Available)?.trip
        when (val change = BasalTripEditing.read(form, basal, stored, nowEpochMs)) {
            is BasalTripChange.Invalid -> {
                model.rejection = change.code
                when (change.code) {
                    BasalTripCodes.OUTBOUND_DIRECTION_NEEDED -> model.form = form.copy(askOutbound = true)
                    BasalTripCodes.RETURN_DIRECTION_NEEDED -> model.form = form.copy(askInbound = true)
                }
                refresh()
            }
            is BasalTripChange.Trip -> {
                model.rejection = model.store.save(change.trip, nowEpochMs)
                if (model.rejection != null) return refresh()
                model.form = null
                model.load()
                saved()
            }
        }
    }

    private fun direction(box: LinearLayout, question: String, tag: String, chosen: TripDirection?, set: (TripDirection) -> Unit) {
        kit.views.help(box, question, tag)
        kit.choices(box, listOf(TripDirection.EAST to BasalTripText.EAST, TripDirection.WEST to BasalTripText.WEST).map { (way, label) ->
            FormKit.Option(label, "$tag:${way.name.lowercase()}", chosen == way) { set(way); refresh() }
        })
    }

    /** A city looked for by its name: the matches are listed under the field, and only a touched one counts. */
    private fun place(box: LinearLayout, label: String, tag: String, current: (BasalTripForm) -> TripPlace, set: (TripPlace) -> Unit) {
        fun now() = model.form?.let(current) ?: TripPlace()
        lateinit var matches: LinearLayout
        lateinit var field: EditText
        fun list() {
            matches.removeAllViews()
            val place = now()
            if (place.id != null) return
            val found = TripCitySearch.find(AndroidTripCities.all, place.text)
            found.forEach { city ->
                kit.views.inline(matches, city.label, "$tag:${city.id}", true) {
                    set(TripPlace.of(city))
                    field.setText(city.label)
                    field.setSelection(field.text.length)
                }
            }
            if (found.isEmpty() && TripCitySearch.plain(place.text).length >= TripCitySearch.MIN_LETTERS) {
                kit.views.help(matches, BasalTripText.NO_CITY, "$tag:none")
            }
        }
        field = kit.field(box, label, tag, now().text) { text ->
            set(BasalTripEditing.typed(now(), text))
            list()
        }.apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        matches = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            box.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        list()
    }

    private fun moment(box: LinearLayout, label: String, tag: String, current: (BasalTripForm) -> String, set: (String) -> Unit) {
        val field = kit.field(box, label, tag, model.form?.let(current).orEmpty(), set).apply {
            inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_NORMAL
        }
        kit.views.inline(box, BasalTripText.CALENDAR, "$tag:pick", true) {
            val pattern = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm")
            val start = runCatching { LocalDateTime.parse(field.text.toString().trim(), pattern) }.getOrNull()
                ?: LocalDateTime.now(ZoneId.of(phoneZoneId))
            DatePickerDialog(context, { _, year, month, day ->
                TimePickerDialog(context, { _, hour, minute ->
                    field.setText(pattern.format(LocalDateTime.of(year, month + 1, day, hour, minute)))
                }, start.hour, start.minute, true).show()
            }, start.year, start.monthValue - 1, start.dayOfMonth).show()
        }
    }
}
