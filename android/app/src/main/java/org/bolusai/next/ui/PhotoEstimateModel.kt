package org.bolusai.next.ui

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.ViewModel
import org.bolusai.mealphoto.EstimateMealPhoto
import org.bolusai.mealphoto.EstimateResult
import org.bolusai.mealphoto.PhotoSettingsForm
import org.bolusai.mealphoto.PhotoSettingsRead
import org.bolusai.mealphoto.PhotoSettingsStore
import org.bolusai.mealphoto.PhotoSetup
import org.bolusai.mealphoto.PhotoTransport
import org.bolusai.next.application.PhotoImportOutcome
import org.bolusai.next.mealphoto.PreparedPhoto
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * An answer of the provider with the identity and instant it got when it arrived, and the note that went with the
 * photo (ADR 0094). Memory only.
 */
internal data class PhotoAnswer(val result: EstimateResult, val estimateId: String, val atEpochMs: Long, val note: String? = null)

/**
 * State of the photo estimate (ADR 0062): the photo picked, the answer and the settings form. The photo is held in
 * memory only until it is sent or discarded: once the provider answers, or the request fails, its bytes are dropped.
 * The answer is never stored either; only «Pasar a borrador» writes, and it writes a draft the user reviews.
 */
internal class PhotoEstimateModel(
    private val store: PhotoSettingsStore,
    private val transport: PhotoTransport,
    private val clock: () -> Long,
    private val ids: () -> String,
) : ViewModel() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val disposed = AtomicBoolean(false)
    private var request = 0L

    var changed: (() -> Unit)? = null

    var photo: PreparedPhoto.Ready? = null
        private set
    var preparing = false
        private set
    var sending = false
        private set
    var answer: PhotoAnswer? = null
        private set

    /** The weight of the scale sent with the last photo (ADR 0075), or null when it went without one. */
    var sentWeight: Int? = null
        private set

    /**
     * What the person wrote about the meal (ADR 0094). It goes with the photo on «Enviar», trimmed; blank is no note.
     * Kept while the photo changes, so it can be written before or after taking the photo.
     */
    var note: String = ""

    /** ADR 0094: the camera of Escanear is open, and a photo is being taken. */
    var cameraOpen = false
        private set
    var capturing = false
        private set

    /** Stable code of the last local failure (a photo that could not be read, settings not saved…). */
    var notice: String? = null
        private set
    var imported: PhotoImportOutcome? = null
    var importing = false

    /** «Usar en el bolo» saved the draft but could not choose it because another meal was being saved. */
    var notUsedBusy = false

    /** ADR 0121: the answer is on «Mi plato» and what adding it said, or why it was not added. */
    var onPlate = false
    var plateNotice: String? = null

    var form: PhotoSettingsForm? = null
        private set
    var formNotice: String? = null
        private set
    var saved = false
        private set

    /** Whether sending is possible now and, if not, why; read again on every repaint. */
    fun setup(): PhotoSetup = EstimateMealPhoto(store, transport).setup()

    /** Prepares a picked photo on the worker; it replaces any earlier photo and answer. */
    fun prepare(task: () -> PreparedPhoto) {
        if (disposed.get()) return
        val current = ++request
        photo = null
        answer = null
        sentWeight = null
        imported = null
        notice = null
        cameraOpen = false
        capturing = false
        preparing = true
        sending = false
        changed?.invoke()
        worker.execute {
            val prepared = task()
            main.post {
                if (disposed.get() || current != request) return@post
                preparing = false
                when (prepared) {
                    is PreparedPhoto.Ready -> photo = prepared
                    is PreparedPhoto.Failed -> notice = prepared.code
                }
                changed?.invoke()
            }
        }
    }

    /** Sends the photo once to the provider chosen in the settings. The photo is dropped when the call ends. */
    fun send(weightGrams: Int? = null, alreadyOnPlate: List<String> = emptyList()) {
        val ready = photo ?: return
        if (sending || disposed.get()) return
        val current = ++request
        sending = true
        sentWeight = weightGrams
        val sentNote = org.bolusai.mealphoto.PlatePhoto.normalizeNote(note.take(org.bolusai.mealphoto.PlatePhoto.MAX_NOTE_CHARS))
        notice = null
        changed?.invoke()
        worker.execute {
            val noted = ready.photo.weighing(weightGrams).noting(sentNote).onPlate(alreadyOnPlate)
            val result = EstimateMealPhoto(store, transport).estimate(noted)
            val at = clock()
            val id = ids()
            main.post {
                if (disposed.get() || current != request) return@post
                sending = false
                photo = null
                answer = PhotoAnswer(result, id, at, sentNote)
                imported = null
                onPlate = false
                plateNotice = null
                changed?.invoke()
            }
        }
    }

    /** The scale shows a weight that is not this food's alone: nothing is sent, and [code] says what to do. */
    fun notWeighed(code: String) {
        notice = code
        changed?.invoke()
    }

    /** Opens the camera (the permission is already granted); a photo taken replaces any earlier one. */
    fun openCamera() {
        if (preparing || sending) return
        cameraOpen = true
        capturing = false
        notice = null
    }

    fun closeCamera() {
        cameraOpen = false
        capturing = false
    }

    /** The shutter was pressed; the photo arrives through [prepare], or [cameraFailed] says why not. */
    fun captureStarted() {
        if (cameraOpen) capturing = true
    }

    /** The camera could not open or take the photo, or its permission was refused: a stable code, shown as the cause. */
    fun cameraFailed(code: String) {
        cameraOpen = false
        capturing = false
        notice = code
        changed?.invoke()
    }

    /** Forgets the photo, the note and the answer; a request in flight is ignored when it returns. */
    fun discard() {
        ++request
        note = ""
        cameraOpen = false
        capturing = false
        photo = null
        answer = null
        sentWeight = null
        imported = null
        importing = false
        notUsedBusy = false
        onPlate = false
        plateNotice = null
        preparing = false
        sending = false
        notice = null
    }

    /** Opens the settings form from what is saved; a form already open keeps what the user typed. */
    fun openForm() {
        if (form != null) return
        when (val read = store.read()) {
            is PhotoSettingsRead.Loaded -> { form = PhotoSettingsForm(read.settings); formNotice = null }
            is PhotoSettingsRead.Failed -> formNotice = read.code
        }
    }

    /** One «Guardar» for the whole form. On success the form is reopened from what was stored. */
    fun saveForm(): Boolean {
        val current = form ?: return false
        val stored = store.save(current.change())
        saved = stored
        formNotice = if (stored) null else SETTINGS_NOT_STORED
        if (stored) { form = null; openForm() }
        return stored
    }

    /** Leaving the settings drops what was typed and not saved, keys included. */
    fun closeForm() {
        form = null
        formNotice = null
        saved = false
    }

    override fun onCleared() {
        changed = null
        photo = null
        form = null
        if (disposed.compareAndSet(false, true)) worker.shutdown()
    }

    companion object {
        const val SETTINGS_NOT_STORED = "photo.settings.not_stored"
        const val CAMERA_PERMISSION_DENIED = "photo.camera.permission_denied"
    }
}
