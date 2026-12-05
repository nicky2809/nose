package com.pepomote.realpointer.vision

import android.graphics.Bitmap
import android.media.Image
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import java.nio.ByteBuffer
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class OpticalResult(
    val x: Float,              // 0..1 normalized pointer X
    val y: Float,              // 0..1 normalized pointer Y
    val zMeters: Float,        // Estimated depth from sensor bar in meters
    val rollDeg: Float,        // Wrist roll angle in degrees
    val detected: Boolean,
    val contourCount: Int,
    val pixelDistance: Float,
    val debugBitmap: Bitmap? = null
)

/**
 * Procesador de Visión por Computadora con OpenCV:
 * 1. Extrae luminancia (plano Y de YUV_420_888) directamente en Mat CV_8UC1.
 * 2. Rota según orientación del sensor y aplica espejo horizontal (Core.flip code=1).
 * 3. Aplica umbral binario alto (threshold ~245) para aislar LEDs IR o velas.
 * 4. Detecta contornos, filtra ruido por área mínima y triangula X, Y, Z y Roll.
 */
class OpticalTrackerOpenCV {

    companion object {
        // Distancia física estándar entre los dos emisores IR de una Sensor Bar Wii (~20 cm)
        private const val SENSOR_BAR_WIDTH_METERS = 0.20f
        // Factor focal aproximado para cámara trasera estándar (~60° HFOV)
        private const val FOCAL_FACTOR = 1.15f
    }

    private var rawGrayMat: Mat? = null
    private var rotatedMat: Mat? = null
    private var mirroredMat: Mat? = null
    private var binaryMat: Mat? = null
    private var debugRgbaMat: Mat? = null
    private var rowBuffer: ByteArray? = null

    fun processImage(
        image: Image,
        sensorOrientationDeg: Int,
        thresholdValue: Double = 245.0,
        minContourArea: Double = 4.0,
        sensitivity: Float = 1.25f,
        mirrorHorizontal: Boolean = true,
        renderDebugBitmap: Boolean = false
    ): OpticalResult {
        val width = image.width
        val height = image.height
        val yPlane = image.planes[0]
        val yBuffer: ByteBuffer = yPlane.buffer
        val rowStride = yPlane.rowStride

        if (rawGrayMat == null || rawGrayMat?.cols() != width || rawGrayMat?.rows() != height) {
            rawGrayMat?.release()
            rawGrayMat = Mat(height, width, CvType.CV_8UC1)
        }
        val gray = rawGrayMat!!

        // Copia rápida del plano Y (ya está en escala de grises 8-bit) respetando rowStride
        if (rowStride == width) {
            val total = width * height
            if (rowBuffer == null || rowBuffer!!.size != total) {
                rowBuffer = ByteArray(total)
            }
            yBuffer.rewind()
            yBuffer.get(rowBuffer!!, 0, total)
            gray.put(0, 0, rowBuffer!!)
        } else {
            if (rowBuffer == null || rowBuffer!!.size != width) {
                rowBuffer = ByteArray(width)
            }
            for (row in 0 until height) {
                yBuffer.position(row * rowStride)
                yBuffer.get(rowBuffer!!, 0, width)
                gray.put(row, 0, rowBuffer!!)
            }
        }

        // 1. Rotación a orientación vertical (portrait) + Efecto Espejo horizontal
        val rotated = rotatedMat ?: Mat().also { rotatedMat = it }
        when (sensorOrientationDeg) {
            90 -> Core.rotate(gray, rotated, Core.ROTATE_90_CLOCKWISE)
            180 -> Core.rotate(gray, rotated, Core.ROTATE_180)
            270 -> Core.rotate(gray, rotated, Core.ROTATE_90_COUNTERCLOCKWISE)
            else -> gray.copyTo(rotated)
        }

        val mirrored = mirroredMat ?: Mat().also { mirroredMat = it }
        if (mirrorHorizontal) {
            // flipCode = 1 -> invierte eje X para movimiento natural tipo espejo
            Core.flip(rotated, mirrored, 1)
        } else {
            rotated.copyTo(mirrored)
        }

        val procW = mirrored.cols().toFloat()
        val procH = mirrored.rows().toFloat()
        val maxNoiseArea = (procW * procH) * 0.18

        // 2. Umbralización binaria alta (ej. 245) para eliminar ruido de habitación
        val binary = binaryMat ?: Mat().also { binaryMat = it }
        Imgproc.threshold(mirrored, binary, thresholdValue, 255.0, Imgproc.THRESH_BINARY)

        // 3. Detección de contornos sobre la máscara binaria
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        Imgproc.findContours(
            binary,
            contours,
            hierarchy,
            Imgproc.RETR_EXTERNAL,
            Imgproc.CHAIN_APPROX_SIMPLE
        )
        hierarchy.release()

        data class Blob(val cx: Float, val cy: Float, val area: Double, val rect: Rect, val contour: MatOfPoint)

        val validBlobs = ArrayList<Blob>(contours.size)
        for (c in contours) {
            val area = Imgproc.contourArea(c)
            // Filtro de área mínima (ruido) y máxima (ventanas o paredes quemadas)
            val effectiveArea = if (area == 0.0) c.total().toDouble() else area
            if (effectiveArea >= minContourArea && effectiveArea < maxNoiseArea) {
                val m = Imgproc.moments(c)
                val cx: Float
                val cy: Float
                if (m.m00 > 0.0) {
                    cx = (m.m10 / m.m00).toFloat()
                    cy = (m.m01 / m.m00).toFloat()
                } else {
                    val r = Imgproc.boundingRect(c)
                    cx = r.x + r.width / 2f
                    cy = r.y + r.height / 2f
                }
                validBlobs.add(Blob(cx, cy, effectiveArea, Imgproc.boundingRect(c), c))
            }
        }

        // Ordenar por área descendente y seleccionar los 2 puntos IR/velas principales
        validBlobs.sortByDescending { it.area }
        val topTwo = validBlobs.take(2)

        var normX = 0.5f
        var normY = 0.5f
        var zMeters = 1.2f
        var rollDeg = 0f
        var distPx = 0f
        val detected = topTwo.isNotEmpty()

        if (topTwo.size == 2) {
            val ordered = if (topTwo[0].cx <= topTwo[1].cx) {
                topTwo[0] to topTwo[1]
            } else {
                topTwo[1] to topTwo[0]
            }
            val p1 = ordered.first
            val p2 = ordered.second

            // 4A. Punto medio (X, Y) normalizado con sensibilidad centrada
            val midX = (p1.cx + p2.cx) * 0.5f / procW
            val midY = (p1.cy + p2.cy) * 0.5f / procH
            normX = (0.5f + (midX - 0.5f) * sensitivity).coerceIn(0.01f, 0.99f)
            normY = (0.5f + (midY - 0.5f) * sensitivity).coerceIn(0.01f, 0.99f)

            // 4B. Distancia euclidiana en píxeles -> Profundidad (Eje Z en metros)
            distPx = hypot((p2.cx - p1.cx).toDouble(), (p2.cy - p1.cy).toDouble()).toFloat()
            val focalPx = procW * FOCAL_FACTOR
            zMeters = ((SENSOR_BAR_WIDTH_METERS * focalPx) / max(8f, distPx)).coerceIn(0.25f, 4.5f)

            // 4C. Ángulo entre ambos puntos -> Inclinación de muñeca (Roll)
            val angleRad = atan2((p2.cy - p1.cy).toDouble(), (p2.cx - p1.cx).toDouble())
            rollDeg = Math.toDegrees(angleRad).toFloat().coerceIn(-60f, 60f)
        } else if (topTwo.size == 1) {
            val p1 = topTwo[0]
            val rawX = p1.cx / procW
            val rawY = p1.cy / procH
            normX = (0.5f + (rawX - 0.5f) * sensitivity).coerceIn(0.01f, 0.99f)
            normY = (0.5f + (rawY - 0.5f) * sensitivity).coerceIn(0.01f, 0.99f)
        }

        // Vista de depuración opcional: frame binarizado + contornos + línea de triangulación
        var debugBitmap: Bitmap? = null
        if (renderDebugBitmap) {
            val rgba = debugRgbaMat ?: Mat().also { debugRgbaMat = it }
            Imgproc.cvtColor(binary, rgba, Imgproc.COLOR_GRAY2RGBA)

            for (idx in topTwo.indices) {
                val b = topTwo[idx]
                Imgproc.drawContours(rgba, listOf(b.contour), -1, Scalar(0.0, 229.0, 255.0, 255.0), 2)
                Imgproc.rectangle(rgba, b.rect.tl(), b.rect.br(), Scalar(16.0, 185.0, 129.0, 255.0), 2)
            }

            if (topTwo.size == 2) {
                val pt1 = Point(topTwo[0].cx.toDouble(), topTwo[0].cy.toDouble())
                val pt2 = Point(topTwo[1].cx.toDouble(), topTwo[1].cy.toDouble())
                val mid = Point(((pt1.x + pt2.x) * 0.5), ((pt1.y + pt2.y) * 0.5))
                Imgproc.line(rgba, pt1, pt2, Scalar(0.0, 154.0, 199.0, 255.0), 2)
                Imgproc.circle(rgba, mid, 6, Scalar(244.0, 63.0, 94.0, 255.0), -1)
            }

            val bmp = Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(rgba, bmp)
            debugBitmap = bmp
        }

        for (c in contours) {
            c.release()
        }

        return OpticalResult(
            x = normX,
            y = normY,
            zMeters = zMeters,
            rollDeg = rollDeg,
            detected = detected,
            contourCount = topTwo.size,
            pixelDistance = distPx,
            debugBitmap = debugBitmap
        )
    }

    fun release() {
        rawGrayMat?.release()
        rotatedMat?.release()
        mirroredMat?.release()
        binaryMat?.release()
        debugRgbaMat?.release()
        rawGrayMat = null
        rotatedMat = null
        mirroredMat = null
        binaryMat = null
        debugRgbaMat = null
    }
}
