package org.bolusai.next.mealphoto

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import org.bolusai.next.products.LumaFrame
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/**
 * ADR 0094: the camera of Escanear. It shows the back camera in [preview] and takes one photo into memory
 * ([ImageCapture.takePicture] with an in-memory callback): no file, no gallery entry and no content provider.
 * The bitmap goes to [PlatePhotos.fromCapture], which scales, turns and encodes it like a picked photo.
 *
 * The camera is bound to the activity's lifecycle, so it pauses with the screen; [stop] releases it as soon as the
 * camera is closed, a photo is taken or the person leaves Escanear. The caller asks for the permission first.
 *
 * ADR 0117: for a barcode it hands the brightness of the live frames to a reader instead of taking a photo; each frame
 * is dropped as soon as it is read.
 */
internal class PlateCamera(private val activity: ComponentActivity) {
    /** One preview for the life of the activity, so a repaint of Escanear reuses it instead of rebinding. */
    val preview: PreviewView by lazy {
        PreviewView(activity).apply {
            tag = "photo:camera:preview"
            contentDescription = "Vista de la cámara"
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
    }

    private val worker = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var attempts = 0
    private var capture: ImageCapture? = null
    private var starting = false
    private var reading = false

    val ready: Boolean get() = capture != null

    /**
     * Binds the back camera to the preview; [failed] gets a stable code when there is none or it cannot open. With
     * [frames] it reads a barcode: they arrive off the main thread, only the latest one, and no photo can be taken.
     */
    fun start(frames: ((LumaFrame) -> Unit)? = null, failed: (String) -> Unit) {
        if ((provider != null || starting) && reading == (frames != null)) return
        stop()
        starting = true
        reading = frames != null
        val attempt = ++attempts
        val future = ProcessCameraProvider.getInstance(activity)
        future.addListener({
            // Closed (or the person left Escanear) before the camera service answered: nothing is bound.
            if (!starting || attempt != attempts) return@addListener
            starting = false
            val cameras = try {
                future.get()
            } catch (_: ExecutionException) {
                return@addListener failed(UNAVAILABLE)
            } catch (_: InterruptedException) {
                return@addListener failed(UNAVAILABLE)
            }
            val selector = CameraSelector.DEFAULT_BACK_CAMERA
            try {
                if (!cameras.hasCamera(selector)) return@addListener failed(UNAVAILABLE)
                val shown = Preview.Builder().build().also { it.surfaceProvider = preview.surfaceProvider }
                val photo = if (frames != null) null
                    else ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
                cameras.unbindAll()
                cameras.bindToLifecycle(activity, selector, shown, photo ?: analysis(checkNotNull(frames)))
                provider = cameras
                capture = photo
            } catch (_: IllegalArgumentException) {
                failed(UNAVAILABLE)
            } catch (_: IllegalStateException) {
                failed(UNAVAILABLE)
            } catch (_: androidx.camera.core.CameraInfoUnavailableException) {
                failed(UNAVAILABLE)
            }
        }, ContextCompat.getMainExecutor(activity))
    }

    private fun analysis(frames: (LumaFrame) -> Unit): ImageAnalysis = ImageAnalysis.Builder()
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
            ResolutionStrategy(READ_SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
        .build().apply { setAnalyzer(worker) { image -> image.use { frames(luma(it)) } } }

    /** The first plane of a YUV frame is its brightness; the padding of each row is left out. */
    private fun luma(image: ImageProxy): LumaFrame {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val out = ByteArray(image.width * image.height)
        for (row in 0 until image.height) {
            buffer.position(row * plane.rowStride)
            buffer.get(out, row * image.width, image.width)
        }
        return LumaFrame(out, image.width, image.height)
    }

    /**
     * Takes one photo. [taken] gets the bitmap and the rotation the camera reports, off the main thread; [failed] a
     * stable code. The image buffer is closed here in every case.
     */
    fun take(taken: (Bitmap, Int) -> Unit, failed: (String) -> Unit) {
        val photo = capture ?: return failed(UNAVAILABLE)
        photo.takePicture(worker, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val rotation = image.imageInfo.rotationDegrees
                val bitmap = try {
                    image.toBitmap()
                } catch (_: OutOfMemoryError) {
                    null
                } catch (_: UnsupportedOperationException) {
                    null
                } finally {
                    image.close()
                }
                if (bitmap == null) failed(CAPTURE_FAILED) else taken(bitmap, rotation)
            }

            override fun onError(exception: ImageCaptureException) = failed(CAPTURE_FAILED)
        })
    }

    /** Releases the camera; the preview stays black until the next [start]. */
    fun stop() {
        starting = false
        provider?.unbindAll()
        provider = null
        capture = null
    }

    fun close() {
        stop()
        worker.shutdown()
    }

    companion object {
        /** Enough lines across a barcode held near the phone. Technical. */
        private val READ_SIZE = android.util.Size(1280, 720)
        const val UNAVAILABLE = "photo.camera.unavailable"
        const val CAPTURE_FAILED = "photo.camera.capture_failed"
    }
}
