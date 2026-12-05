package com.pepomote.realpointer.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Range

/**
 * Gestor Camera2 de baja latencia:
 * - Selecciona cámara trasera (LENS_FACING_BACK).
 * - Solicita 60 FPS [60, 60] con respaldo automático a [30, 30] si el hardware no soporta 60 FPS.
 * - Entrega frames YUV_420_888 de 640x480 en hilo dedicado sin acumulación de buffer.
 */
class Camera60FpsManager(
    private val context: Context,
    private val onFrame: (image: Image, sensorOrientationDeg: Int) -> Unit,
    private val onFpsNegotiated: (Range<Int>) -> Unit,
    private val onError: (String) -> Unit
) {
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null

    private var sensorOrientation = 90

    @SuppressLint("MissingPermission")
    fun start() {
        stop()
        startBackgroundThread()

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val backCameraId = manager.cameraIdList.firstOrNull { id ->
            val chars = manager.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: manager.cameraIdList.firstOrNull()

        if (backCameraId == null) {
            onError("No se encontró cámara trasera disponible.")
            return
        }

        val chars = manager.getCameraCharacteristics(backCameraId)
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val availableRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: emptyArray()

        val targetFpsRange = chooseBestFpsRange(availableRanges)
        onFpsNegotiated(targetFpsRange)

        imageReader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2).apply {
            setOnImageAvailableListener({ reader ->
                val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    onFrame(img, sensorOrientation)
                } finally {
                    img.close()
                }
            }, backgroundHandler)
        }

        manager.openCamera(backCameraId, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                cameraDevice = camera
                createSession(camera, targetFpsRange)
            }

            override fun onDisconnected(camera: CameraDevice) {
                camera.close()
                cameraDevice = null
            }

            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                cameraDevice = null
                onError("Error al abrir cámara trasera (código $error).")
            }
        }, backgroundHandler)
    }

    private fun chooseBestFpsRange(ranges: Array<Range<Int>>): Range<Int> {
        // 1. Prioridad: 60 FPS fijos [60, 60]
        ranges.firstOrNull { it.lower == 60 && it.upper == 60 }?.let { return it }
        // 2. Alternativa 60 FPS pico [30, 60] o similar
        ranges.filter { it.upper >= 60 }.maxByOrNull { it.lower }?.let { return it }
        // 3. Respaldo estándar: 30 FPS fijos [30, 30]
        ranges.firstOrNull { it.lower == 30 && it.upper == 30 }?.let { return it }
        // 4. Mejor rango disponible
        return ranges.maxByOrNull { it.upper } ?: Range(30, 30)
    }

    private fun createSession(camera: CameraDevice, fpsRange: Range<Int>) {
        val surface = imageReader?.surface ?: return
        try {
            val requestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            }

            @Suppress("DEPRECATION")
            camera.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        captureSession = session
                        try {
                            session.setRepeatingRequest(requestBuilder.build(), null, backgroundHandler)
                        } catch (e: Exception) {
                            onError("No se pudo iniciar captura continua: ${e.message}")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        onError("Falló la configuración de sesión Camera2 a ${fpsRange.upper} FPS.")
                    }
                },
                backgroundHandler
            )
        } catch (e: Exception) {
            onError("Error creando sesión Camera2: ${e.message}")
        }
    }

    fun stop() {
        try {
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
            imageReader?.close()
            imageReader = null
        } catch (_: Exception) {
        }
        stopBackgroundThread()
    }

    private fun startBackgroundThread() {
        backgroundThread = HandlerThread("PunteroRealCameraThread").also { it.start() }
        backgroundHandler = Handler(backgroundThread!!.looper)
    }

    private fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join(500)
        } catch (_: InterruptedException) {
        }
        backgroundThread = null
        backgroundHandler = null
    }
}
