package com.pepomote.realpointer.bluetooth

import com.pepomote.realpointer.sensors.FusedPointerState
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class WiiButton(val byteIndex: Int, val mask: Int) {
    LEFT(0, 0x01),
    RIGHT(0, 0x02),
    DOWN(0, 0x04),
    UP(0, 0x08),
    PLUS(0, 0x10),

    TWO(1, 0x01),
    ONE(1, 0x02),
    B(1, 0x04),
    A(1, 0x08),
    MINUS(1, 0x10),
    HOME(1, 0x80)
}

/**
 * Descriptor HID oficial de Nintendo RVL-CNT-01 (Wii Remote) y codificador de reportes Input/Output.
 *
 * Referencia de reportes:
 * - Output Reports (Wii -> Control): 0x11 (LED/Rumble), 0x12 (Modo reporte), 0x13/0x1a (IR Enable),
 *   0x15 (Status request), 0x16 (Write memory), 0x17 (Read memory / EEPROM).
 * - Input Reports (Control -> Wii): 0x20 (Status), 0x21 (Read data), 0x22 (ACK),
 *   0x30 (Botones), 0x31 (Botones + Accel), 0x33 (Botones + Accel + 12B Extended IR),
 *   0x37 (Botones + Accel + 10B Basic IR + 6B Ext).
 */
object WiiHidDescriptor {

    const val DEVICE_NAME = "Nintendo RVL-CNT-01"
    const val PROVIDER_NAME = "Nintendo"

    const val REPORT_ID_STATUS = 0x20
    const val REPORT_ID_READ_DATA = 0x21
    const val REPORT_ID_ACK = 0x22

    const val REPORT_ID_BUTTONS = 0x30
    const val REPORT_ID_BUTTONS_ACCEL = 0x31
    const val REPORT_ID_BUTTONS_ACCEL_IR12 = 0x33
    const val REPORT_ID_BUTTONS_ACCEL_IR10_EXT6 = 0x37

    /**
     * Descriptor HID oficial del Nintendo Wii Remote (Input + Output Reports 0x10..0x3f).
     */
    val HID_REPORT_DESCRIPTOR: ByteArray = byteArrayOf(
        0x05, 0x01,                         // Usage Page (Generic Desktop)
        0x09, 0x05,                         // Usage (Game Pad)
        0xA1.toByte(), 0x01,                // Collection (Application)
        0x85.toByte(), 0x10,                //   Report ID (0x10)
        0x15, 0x00,                         //   Logical Minimum (0)
        0x26, 0xFF.toByte(), 0x00,          //   Logical Maximum (255)
        0x75, 0x08,                         //   Report Size (8)
        0x95.toByte(), 0x01,                //   Report Count (1)
        0x06, 0x00, 0xFF.toByte(),          //   Usage Page (Vendor Defined)
        0x09, 0x01,                         //   Usage (1)
        0x91.toByte(), 0x00,                //   Output (Data,Ary,Abs)
        0x85.toByte(), 0x11,                //   Report ID (0x11 - LEDs & Rumble)
        0x95.toByte(), 0x01,                //   Report Count (1)
        0x09, 0x01,
        0x91.toByte(), 0x00,
        0x85.toByte(), 0x12,                //   Report ID (0x12 - Data Reporting Mode)
        0x95.toByte(), 0x02,                //   Report Count (2)
        0x09, 0x01,
        0x91.toByte(), 0x00,
        0x85.toByte(), 0x13,                //   Report ID (0x13 - IR Camera Enable 1)
        0x95.toByte(), 0x01,
        0x09, 0x01,
        0x91.toByte(), 0x00,
        0x85.toByte(), 0x14,                //   Report ID (0x14 - Speaker Enable)
        0x95.toByte(), 0x01,
        0x09, 0x01,
        0x91.toByte(), 0x00,
        0x85.toByte(), 0x15,                //   Report ID (0x15 - Status Information Request)
        0x95.toByte(), 0x01,
        0x09, 0x01,
        0x91.toByte(), 0x00,
        0x85.toByte(), 0x16,                //   Report ID (0x16 - Write Memory)
        0x95.toByte(), 0x15,                //   Report Count (21)
        0x09, 0x01,
        0x91.toByte(), 0x00,
        0x85.toByte(), 0x17,                //   Report ID (0x17 - Read Memory)
        0x95.toByte(), 0x06,                //   Report Count (6)
        0x09, 0x01,
        0x91.toByte(), 0x00,
        0x85.toByte(), 0x18,                //   Report ID (0x18 - Speaker Data)
        0x95.toByte(), 0x15,                //   Report Count (21)
        0x09, 0x01,
        0x91.toByte(), 0x00,
        0x85.toByte(), 0x19,                //   Report ID (0x19 - Speaker Mute)
        0x95.toByte(), 0x01,
        0x09, 0x01,
        0x91.toByte(), 0x00,
        0x85.toByte(), 0x1A,                //   Report ID (0x1A - IR Camera Enable 2)
        0x95.toByte(), 0x01,
        0x09, 0x01,
        0x91.toByte(), 0x00,
        // Input Reports
        0x85.toByte(), 0x20,                //   Report ID (0x20 - Status Info)
        0x95.toByte(), 0x06,                //   Report Count (6)
        0x09, 0x01,
        0x81.toByte(), 0x00,                //   Input (Data,Ary,Abs)
        0x85.toByte(), 0x21,                //   Report ID (0x21 - Read Memory Data)
        0x95.toByte(), 0x15,                //   Report Count (21)
        0x09, 0x01,
        0x81.toByte(), 0x00,
        0x85.toByte(), 0x22,                //   Report ID (0x22 - Acknowledge)
        0x95.toByte(), 0x04,                //   Report Count (4)
        0x09, 0x01,
        0x81.toByte(), 0x00,
        0x85.toByte(), 0x30,                //   Report ID (0x30 - Core Buttons)
        0x95.toByte(), 0x02,                //   Report Count (2)
        0x09, 0x01,
        0x81.toByte(), 0x00,
        0x85.toByte(), 0x31,                //   Report ID (0x31 - Core Buttons + Accel)
        0x95.toByte(), 0x05,                //   Report Count (5)
        0x09, 0x01,
        0x81.toByte(), 0x00,
        0x85.toByte(), 0x32,                //   Report ID (0x32 - Core Buttons + 8 Ext)
        0x95.toByte(), 0x0A,                //   Report Count (10)
        0x09, 0x01,
        0x81.toByte(), 0x00,
        0x85.toByte(), 0x33,                //   Report ID (0x33 - Core Buttons + Accel + 12 IR)
        0x95.toByte(), 0x11,                //   Report Count (17)
        0x09, 0x01,
        0x81.toByte(), 0x00,
        0x85.toByte(), 0x34,                //   Report ID (0x34 - Core Buttons + 19 Ext)
        0x95.toByte(), 0x15,                //   Report Count (21)
        0x09, 0x01,
        0x81.toByte(), 0x00,
        0x85.toByte(), 0x35,                //   Report ID (0x35 - Core Buttons + Accel + 16 Ext)
        0x95.toByte(), 0x15,                //   Report Count (21)
        0x09, 0x01,
        0x81.toByte(), 0x00,
        0x85.toByte(), 0x36,                //   Report ID (0x36 - Core Buttons + 10 IR + 9 Ext)
        0x95.toByte(), 0x15,                //   Report Count (21)
        0x09, 0x01,
        0x81.toByte(), 0x00,
        0x85.toByte(), 0x37,                //   Report ID (0x37 - Core Buttons + Accel + 10 IR + 6 Ext)
        0x95.toByte(), 0x15,                //   Report Count (21)
        0x09, 0x01,
        0x81.toByte(), 0x00,
        0x85.toByte(), 0x3D,                //   Report ID (0x3D - 21 Ext)
        0x95.toByte(), 0x15,                //   Report Count (21)
        0x09, 0x01,
        0x81.toByte(), 0x00,
        0x85.toByte(), 0x3E,                //   Report ID (0x3E - Interleaved I)
        0x95.toByte(), 0x15,
        0x09, 0x01,
        0x81.toByte(), 0x00,
        0x85.toByte(), 0x3F,                //   Report ID (0x3F - Interleaved II)
        0x95.toByte(), 0x15,
        0x09, 0x01,
        0x81.toByte(), 0x00,
        0xC0.toByte()                       // End Collection
    )

    fun encodeButtonMask(pressed: Set<WiiButton>): Pair<Byte, Byte> {
        var b0 = 0
        var b1 = 0
        for (btn in pressed) {
            if (btn.byteIndex == 0) b0 = b0 or btn.mask
            else b1 = b1 or btn.mask
        }
        return b0.toByte() to b1.toByte()
    }

    /**
     * Convierte acelerómetro en m/s² a bytes centrados en 0x80 (128 ± ~25 LSB por 1G).
     */
    fun encodeAccelBytes(ax: Float, ay: Float, az: Float): Triple<Byte, Byte, Byte> {
        val scale = 25f / 9.81f
        val bx = (128f + ax * scale).roundToInt().coerceIn(0, 255).toByte()
        val by = (128f + ay * scale).roundToInt().coerceIn(0, 255).toByte()
        val bz = (128f + az * scale).roundToInt().coerceIn(0, 255).toByte()
        return Triple(bx, by, bz)
    }

    /**
     * Calcula los 2 puntos virtuales PixArt IR (1024x768) a partir del puntero fusionado (X, Y),
     * profundidad (Z -> separación y tamaño del punto) y ángulo de muñeca (Roll).
     *
     * Nota Wiibrew: La cámara IR de la Wii mide X invertido respecto a la pantalla (cursorX = 1023 - irX),
     * por lo que invertimos fusedX al empaquetar las coordenadas PixArt.
     */
    private fun computeTwoIrPoints(state: FusedPointerState): Array<IntArray> {
        val centerX = ((1f - state.x).coerceIn(0.02f, 0.98f)) * 1023f
        val centerY = (state.y.coerceIn(0.02f, 0.98f)) * 767f

        // Separación en píxeles PixArt inversamente proporcional a la profundidad Z
        val halfSep = (110f / state.zMeters.coerceIn(0.35f, 4.0f)).coerceIn(28f, 240f)
        val rollRad = Math.toRadians(state.rollDeg.toDouble())
        val dx = (halfSep * cos(rollRad)).toFloat()
        val dy = (halfSep * sin(rollRad)).toFloat()

        // Tamaño del punto IR (0..15) proporcional a cercanía Z
        val spotSize = (8f / state.zMeters.coerceIn(0.5f, 3.5f)).roundToInt().coerceIn(2, 14)

        val p1x = (centerX - dx).roundToInt().coerceIn(0, 1023)
        val p1y = (centerY - dy).roundToInt().coerceIn(0, 767)
        val p2x = (centerX + dx).roundToInt().coerceIn(0, 1023)
        val p2y = (centerY + dy).roundToInt().coerceIn(0, 767)

        return arrayOf(
            intArrayOf(p1x, p1y, spotSize),
            intArrayOf(p2x, p2y, spotSize)
        )
    }

    /**
     * Empaquetado oficial 12 bytes Extended IR (Modo 0x33): 4 puntos x 3 bytes.
     * Byte 0: X[7:0]
     * Byte 1: Y[7:0]
     * Byte 2: (Y[9:8] << 6) | (X[9:8] << 4) | (size & 0x0F)
     */
    fun encodeExtendedIr12Bytes(state: FusedPointerState): ByteArray {
        val out = ByteArray(12) { 0xFF.toByte() }
        val pts = computeTwoIrPoints(state)

        for (i in 0 until 2) {
            val x = pts[i][0]
            val y = pts[i][1]
            val size = pts[i][2] and 0x0F
            val base = i * 3
            out[base] = (x and 0xFF).toByte()
            out[base + 1] = (y and 0xFF).toByte()
            out[base + 2] = ((((y shr 8) and 0x03) shl 6) or (((x shr 8) and 0x03) shl 4) or size).toByte()
        }
        return out
    }

    /**
     * Empaquetado oficial 10 bytes Basic IR (Modo 0x36 / 0x37): 2 pares x 5 bytes.
     */
    fun encodeBasicIr10Bytes(state: FusedPointerState): ByteArray {
        val out = ByteArray(10) { 0xFF.toByte() }
        val pts = computeTwoIrPoints(state)
        val x1 = pts[0][0]
        val y1 = pts[0][1]
        val x2 = pts[1][0]
        val y2 = pts[1][1]

        out[0] = (x1 and 0xFF).toByte()
        out[1] = (y1 and 0xFF).toByte()
        out[2] = ((((y1 shr 8) and 0x03) shl 6) or
            (((x1 shr 8) and 0x03) shl 4) or
            (((y2 shr 8) and 0x03) shl 2) or
            ((x2 shr 8) and 0x03)).toByte()
        out[3] = (x2 and 0xFF).toByte()
        out[4] = (y2 and 0xFF).toByte()
        return out
    }

    /** Report 0x33: 2B Botones + 3B Accel + 12B Extended IR = 17 bytes payload */
    fun buildReport0x33(buttons: Set<WiiButton>, state: FusedPointerState): ByteArray {
        val (b0, b1) = encodeButtonMask(buttons)
        val (ax, ay, az) = encodeAccelBytes(state.accelX, state.accelY, state.accelZ)
        val ir12 = encodeExtendedIr12Bytes(state)
        val payload = ByteArray(17)
        payload[0] = b0
        payload[1] = b1
        payload[2] = ax
        payload[3] = ay
        payload[4] = az
        System.arraycopy(ir12, 0, payload, 5, 12)
        return payload
    }

    /** Report 0x37: 2B Botones + 3B Accel + 10B Basic IR + 6B Ext = 21 bytes payload */
    fun buildReport0x37(buttons: Set<WiiButton>, state: FusedPointerState): ByteArray {
        val (b0, b1) = encodeButtonMask(buttons)
        val (ax, ay, az) = encodeAccelBytes(state.accelX, state.accelY, state.accelZ)
        val ir10 = encodeBasicIr10Bytes(state)
        val payload = ByteArray(21)
        payload[0] = b0
        payload[1] = b1
        payload[2] = ax
        payload[3] = ay
        payload[4] = az
        System.arraycopy(ir10, 0, payload, 5, 10)
        // 6 bytes de extensión vacíos (0x00)
        return payload
    }

    /** Report 0x31: 2B Botones + 3B Accel = 5 bytes payload */
    fun buildReport0x31(buttons: Set<WiiButton>, state: FusedPointerState): ByteArray {
        val (b0, b1) = encodeButtonMask(buttons)
        val (ax, ay, az) = encodeAccelBytes(state.accelX, state.accelY, state.accelZ)
        return byteArrayOf(b0, b1, ax, ay, az)
    }

    /** Report 0x30: 2B Botones */
    fun buildReport0x30(buttons: Set<WiiButton>): ByteArray {
        val (b0, b1) = encodeButtonMask(buttons)
        return byteArrayOf(b0, b1)
    }

    /** Report 0x20: Status Information (6 bytes) */
    fun buildStatusReport0x20(
        buttons: Set<WiiButton>,
        ledMask: Int,
        irEnabled: Boolean,
        batteryLevel: Byte = 0xD0.toByte()
    ): ByteArray {
        val (b0, b1) = encodeButtonMask(buttons)
        var flags = ledMask and 0xF0
        if (irEnabled) flags = flags or 0x08
        // bit 0 = battery nearly empty (0), bit 1 = extension (0), bit 2 = speaker (0)
        return byteArrayOf(b0, b1, flags.toByte(), 0x00, 0x00, batteryLevel)
    }

    /** Report 0x22: Acknowledge Output Report (4 bytes) */
    fun buildAckReport0x22(buttons: Set<WiiButton>, ackReportId: Int, errorCode: Int = 0x00): ByteArray {
        val (b0, b1) = encodeButtonMask(buttons)
        return byteArrayOf(b0, b1, ackReportId.toByte(), errorCode.toByte())
    }

    /**
     * Report 0x21: Read Memory / EEPROM Calibration (21 bytes)
     * Devuelve calibración estándar de acelerómetro (0x0016..0x001F) e IR cuando la Wii la solicita.
     */
    fun buildReadMemoryReport0x21(
        buttons: Set<WiiButton>,
        offsetAddress: Int,
        requestedSize: Int
    ): ByteArray {
        val (b0, b1) = encodeButtonMask(buttons)
        val size = requestedSize.coerceIn(1, 16)
        val payload = ByteArray(21)
        payload[0] = b0
        payload[1] = b1
        payload[2] = (((size - 1) shl 4) and 0xF0).toByte() // error = 0x0, size - 1 en nibble alto
        payload[3] = ((offsetAddress shr 8) and 0xFF).toByte()
        payload[4] = (offsetAddress and 0xFF).toByte()

        // Datos de calibración neutra (0x80 para cero G, 0x99 para +1G)
        val calibrationBytes = byteArrayOf(
            0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x00,
            0x99.toByte(), 0x99.toByte(), 0x99.toByte(), 0x00,
            0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x00,
            0x99.toByte(), 0x99.toByte(), 0x99.toByte(), 0x00
        )
        for (i in 0 until size) {
            payload[5 + i] = calibrationBytes[i % calibrationBytes.size]
        }
        return payload
    }
}
