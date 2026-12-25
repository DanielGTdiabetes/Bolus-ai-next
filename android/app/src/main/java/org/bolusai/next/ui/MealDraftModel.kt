package org.bolusai.next.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.ViewModel
import org.bolusai.meals.*
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lifecycle state and worker dispatch of the meal forms (ADR 0034, «Comidas»). Shared use cases own the draft
 * operations. A form opens on the saved record (or an empty or copied one), is edited in place and one «Guardar» saves
 * it; there is no edit mode, history or restoration, and no revision number is shown.
 */
internal class MealDraftModel(
    private val useCases: MealDrafts,
    private val storage: Closeable,
    restored: Bundle?,
    private val review: ReviewMealSelection? = null,
) : ViewModel() {
    private val worker = Executors.newSingleThreadExecutor()
    private val disposed = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    var changed: (() -> Unit)? = null
    var selectionChanged: (() -> Unit)? = null
    val lists = mutableMapOf<MealKind, MealRead>()
    /** ADR 0081: what is typed in the search of each list, the search applied and how many of its results are shown. */
    val typedSearch = mutableMapOf<MealKind, String>()
    val search = mutableMapOf<MealKind, String>()
    val shownResults = mutableMapOf<MealKind, Int>()

    fun search(kind: MealKind) {
        val query = typedSearch[kind].orEmpty().trim()
        if (query.isEmpty()) search.remove(kind) else search[kind] = query
        shownResults[kind] = MealListing.PAGE
        changed?.invoke()
    }

    fun clearSearch(kind: MealKind) {
        typedSearch.remove(kind)
        search.remove(kind)
        shownResults.remove(kind)
        changed?.invoke()
    }

    fun moreResults(kind: MealKind) {
        shownResults[kind] = (shownResults[kind] ?: MealListing.PAGE) + MealListing.PAGE
        changed?.invoke()
    }

    /** Leaving the screen lists the newest meals again. */
    fun resetSearch() {
        typedSearch.clear()
        search.clear()
        shownResults.clear()
    }
    private val loading = mutableSetOf<MealKind>()
    var editor: MealRecord? = restored?.let { record(it) }
        private set

    /** The form as it was opened or last saved. Survives recreation, so «Descartar cambios» returns to it. */
    private var opened: MealRecord? = when {
        editor == null -> null
        restored?.getBoolean("dirty", true) == false -> editor
        else -> restored?.getBundle("opened")?.let { record(it) }
    }
    var busy = false
        private set
    var failure: MealFailure? = null
        private set

    /** The form differs from what it was opened with or last saved. */
    val dirty: Boolean get() = editor != null && editor != opened

    /** The form shows exactly a saved revision, so it can be used in Bolo or copied. */
    val saved: Boolean get() = editor?.let { it.revision > 0 && !dirty } == true
    val canSave: Boolean get() = !busy && editor?.let { it.revision == 0L || dirty } == true
    var selection: MealSelection? = null
        private set
    /**
     * ADR 0108: the saved drafts imported from MyFitnessPal, read together with the selection, so Bolo offers the ones
     * still without a dose. Empty until read; a store that cannot be read shows its cause in the selection.
     */
    var imported: List<MealRecord> = emptyList()
        private set
    private var readingSelection = false
    private var selectionRequest = 0L

    fun refreshSelection() {
        if (disposed.get() || readingSelection || busy) return
        readingSelection = true
        val request = ++selectionRequest
        selection = null
        selectionChanged?.invoke()
        worker.execute {
            val result = review?.read() ?: MealSelection.Failed(MealFailure.READ_FAILED)
            val drafts = readImported()
            main.post {
                if (disposed.get()) return@post
                imported = drafts
                if (request != selectionRequest) return@post
                selection = result
                readingSelection = false
                selectionChanged?.invoke()
            }
        }
    }

    /** Runs on the storage worker. */
    private fun readImported(): List<MealRecord> =
        (useCases.read(MealKind.DRAFT) as? MealRead.Loaded)?.records.orEmpty().filter { it.id.startsWith(IMPORTED_PREFIX) }

    /**
     * ADR 0108: a reading on leaving MyFitnessPal has just saved drafts outside this model while Next is open. Only the
     * imported drafts are read again; the selection and the form are not touched. [done] runs when they changed.
     */
    fun refreshImported(done: () -> Unit) {
        if (disposed.get()) return
        worker.execute {
            val drafts = readImported()
            main.post {
                if (disposed.get() || drafts == imported) return@post
                imported = drafts
                done()
            }
        }
    }

    /**
     * ADR 0064: reads the selection again on the storage worker and hands it to [done] on the main thread, so a dose
     * is noted against the meal as it is now. The shown selection is updated with it. Nothing is read while saving.
     */
    fun checkSelection(done: (MealSelection) -> Unit) {
        if (disposed.get()) return
        val request = ++selectionRequest
        worker.execute {
            val result = review?.read() ?: MealSelection.Failed(MealFailure.READ_FAILED)
            main.post {
                if (disposed.get()) return@post
                if (request == selectionRequest) {
                    selection = result
                    readingSelection = false
                }
                done(result)
            }
        }
    }

    /** The meal last chosen here, before its selection is stored (ADR 0121). */
    var chosenId: String? = null
        private set

    /** Chooses [record] for Bolo. False when nothing was started because the model is busy or gone. */
    fun select(record: MealRecord): Boolean {
        if (disposed.get() || busy) return false
        chosenId = record.id
        busy = true
        ++selectionRequest
        readingSelection = false
        selection = null
        changed?.invoke()
        worker.execute {
            val result = review?.select(record) ?: MealSelection.Failed(MealFailure.SAVE_FAILED)
            main.post {
                if (disposed.get()) return@post
                busy = false
                selection = result
                changed?.invoke()
            }
        }
        return true
    }

    fun clearSelection() {
        if (disposed.get() || busy) return
        busy = true
        ++selectionRequest
        readingSelection = false
        selection = null
        changed?.invoke()
        worker.execute {
            val result = review?.clear() ?: MealSelection.Failed(MealFailure.SAVE_FAILED)
            main.post {
                if (disposed.get()) return@post
                busy = false
                selection = result
                changed?.invoke()
            }
        }
    }

    fun load(kind: MealKind) {
        if (lists.containsKey(kind) || !loading.add(kind)) return
        worker.execute {
            val result = useCases.read(kind)
            main.post { lists[kind] = result; loading.remove(kind); changed?.invoke() }
        }
    }

    /**
     * Runs an import into the drafts on this model's storage worker (ADR 0032) and reports on the main thread. The
     * draft list is read again afterwards. The form and the Bolo selection are not touched: an imported revision makes
     * a selected older one obsolete, as any other save does.
     */
    fun <T> importDraft(task: (drafts: () -> MealRead, save: (MealRecord) -> MealSave) -> T, done: (T) -> Unit) {
        if (disposed.get()) return
        worker.execute {
            val result = task({ useCases.read(MealKind.DRAFT) }, useCases::save)
            main.post {
                if (disposed.get()) return@post
                lists.remove(MealKind.DRAFT)
                done(result)
            }
        }
    }

    /**
     * ADR 0035: opens the saved draft [id] in its form, for the notice of a meal read on leaving MyFitnessPal. The
     * drafts are read afresh, because that reading saved it outside this model. A form with unsaved changes is never
     * replaced. [done] says whether the form now shows the draft.
     */
    fun openDraft(id: String, done: (Boolean) -> Unit) {
        if (disposed.get()) return
        worker.execute {
            val result = useCases.read(MealKind.DRAFT)
            main.post {
                if (disposed.get()) return@post
                lists[MealKind.DRAFT] = result
                val record = (result as? MealRead.Loaded)?.records?.singleOrNull { it.id == id }
                val shown = record != null && !busy && !dirty
                if (record != null && shown) open(record)
                done(shown)
            }
        }
    }

    fun retry(kind: MealKind) { lists.remove(kind); load(kind); changed?.invoke() }
    fun new(kind: MealKind) = open(useCases.new(kind))
    fun edit(record: MealRecord) = open(record)
    fun copy(record: MealRecord) = open(useCases.copyDish(record))

    /**
     * ADR 0045: a new meal of [kind] whose form already shows [content], as a change of a blank form: it is unsaved
     * and dirty until «Guardar», so leaving it asks before discarding.
     */
    fun newWith(kind: MealKind, content: MealContent) {
        if (busy) return
        val blank = useCases.new(kind)
        editor = useCases.change(blank, content, blank)
        opened = blank
        failure = null
        changed?.invoke()
    }

    private fun open(record: MealRecord) {
        if (busy) return
        editor = record
        opened = record
        failure = null
        changed?.invoke()
    }

    fun update(content: MealContent) {
        if (busy) return
        editor = editor?.let { useCases.change(it, content, opened) }
        failure = null
    }

    /**
     * ADR 0043: replaces the foods of the form and recomputes its totals, then redraws it. Like any other change it is
     * saved only with «Guardar».
     */
    fun changeFoods(foods: List<MealFood>) {
        if (busy) return
        val current = editor ?: return
        update(MealFoods.withFoods(current.content, foods))
        changed?.invoke()
    }

    /** Returns the form to what it was opened with or last saved. Nothing is read or written. */
    fun discard() {
        if (busy) return
        val back = opened ?: return closeEditor()
        editor = back
        failure = null
        changed?.invoke()
    }

    fun closeEditor() {
        if (busy) return
        editor = null
        opened = null
        failure = null
        changed?.invoke()
    }

    fun save() {
        val pending = editor ?: return
        if (!canSave) return
        busy = true
        failure = null
        changed?.invoke()
        worker.execute {
            val result = useCases.save(pending)
            main.post {
                busy = false
                when (result) {
                    is MealSave.Saved -> {
                        editor = result.record
                        opened = result.record
                        lists.remove(result.record.kind)
                        refreshSelection()
                    }
                    is MealSave.Failed -> {
                        failure = result.reason
                        if (result.reason == MealFailure.CONFLICT) lists.remove(pending.kind)
                    }
                }
                changed?.invoke()
            }
        }
    }

    fun snapshot(): Bundle? = editor?.let { record ->
        bundle(record).apply {
            putBoolean("dirty", dirty)
            opened?.takeIf { dirty }?.let { putBundle("opened", bundle(it)) }
        }
    }

    private fun bundle(record: MealRecord) = Bundle().apply {
        putString("id", record.id)
        putLong("revision", record.revision)
        putString("kind", record.kind.name)
        putString("basis", record.content.basis.name)
        putStringArrayList("fields", ArrayList(record.content.fields.map { it.editText() }))
        record.copiedFrom?.let { putString("source", it.id); putLong("sourceRevision", it.revision) }
        // Legacy provenance of a revision saved before ADR 0034, kept so the form still equals the stored record.
        record.restoredFrom?.let { putLong("restoredFrom", it) }
        record.content.foods?.let { putString("foods", MealFoods.encode(it)) }
    }

    private fun record(bundle: Bundle): MealRecord? = try {
        val fields = requireNotNull(bundle.getStringArrayList("fields")).map { draftField(it) }
        require(fields.size == 6)
        MealRecord(requireNotNull(bundle.getString("id")), bundle.getLong("revision"),
            MealKind.valueOf(requireNotNull(bundle.getString("kind"))),
            MealContent(fields[0], fields[1], fields[2], fields[3], fields[4], fields[5],
                NutritionBasis.valueOf(requireNotNull(bundle.getString("basis"))),
                bundle.getString("foods")?.let(MealFoods::decode)),
            bundle.getString("source")?.let { DishReference(it, bundle.getLong("sourceRevision")) },
            if (bundle.containsKey("restoredFrom")) bundle.getLong("restoredFrom") else null)
    } catch (_: IllegalArgumentException) { null }

    override fun onCleared() {
        changed = null
        selectionChanged = null
        dispose()
    }

    private companion object {
        const val IMPORTED_PREFIX = "mfp:"
    }

    internal fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        worker.execute { storage.close() }
        worker.shutdown()
    }
}
