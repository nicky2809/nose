package com.pepomote.realpointer.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import com.pepomote.realpointer.sensors.FusedPointerState
import java.util.concurrent.Executors

enum class WiiHidConnectionState {
    UNREGISTERED,
    WAITING_SYNC,
    CONNECTING,
    CONNECTED
}

/**
 * Servicio Bluetooth HID nativo (Android 9+ / BluetoothHidDevice) sin root.
 *
 * - Registra SDP como "Nintendo RVL-CNT-01" / "Nintendo" con el descriptor HID oficial de Wii.
 * - Maneja BroadcastReceiver para ACTION_PAIRING_REQUEST y ACTION_BOND_STATE_CHANGED durante SYNC.
 * - Responde a reportes de salida 0x11, 0x12, 0x13, 0x15, 0x16, 0x17 y 0x1a.
 * - Envía reportes de entrada (0x33 / 0x37 / 0x31 / 0x30) a 60 Hz en un HandlerThread dedicado.
 */
class WiiBluetoothHidService(
    private val context: Context,
    private val onConnectionStateChanged: (WiiHidConnectionState, String?) -> Unit,
    private val onRumbleChanged: (Boolean) -> Unit,
    private val onLedMaskChanged: (Int) -> Unit,
    private val onLogError: (String) -> Unit
) {
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager.adapter
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callbackExecutor = Executors.newSingleThreadExecutor()

    private var hidDevice: BluetoothHidDevice? = null
    private var hostDevice: BluetoothDevice? = null
    private var isAppRegistered = false
    private var receiverRegistered = false

    private var senderThread: HandlerThread? = null
    private var senderHandler: Handler? = null

    @Volatile
    private var currentState = WiiHidConnectionState.UNREGISTERED

    @Volatile
    private var currentReportMode: Int = WiiHidDescriptor.REPORT_ID_BUTTONS_ACCEL_IR12 // 0x33 por defecto

    @Volatile
    private var irEnabled: Boolean = true

    @Volatile
    private var currentLedMask: Int = 0x10 // Jugador 1 por defecto

    @Volatile
    private var latestPointerState: FusedPointerState = FusedPointerState()

    @Volatile
    private var pressedButtons: Set<WiiButton> = emptySet()

    fun updatePointerState(state: FusedPointerState) {
        latestPointerState = state
    }

    fun updateButtons(buttons: Set<WiiButton>) {
        pressedButtons = buttons
    }

    private val pairingReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_PAIRING_REQUEST -> {
                    val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    } ?: return

                    val variant = intent.getIntExtra(
                        BluetoothDevice.EXTRA_PAIRING_VARIANT,
                        BluetoothDevice.ERROR
                    )

                    try {
                        if (variant == BluetoothDevice.PAIRING_VARIANT_PIN) {
                            // Nintendo Wii SYNC usa los 6 bytes de la MAC invertida como PIN
                            val macParts = device.address.split(":")
                            if (macParts.size == 6) {
                                val reversedPin = ByteArray(6) { idx ->
                                    macParts[5 - idx].toInt(16).toByte()
                                }
                                device.setPin(reversedPin)
                                if (isOrderedBroadcast) abortBroadcast()
                            }
                        } else if (variant == BluetoothDevice.PAIRING_VARIANT_PASSKEY_CONFIRMATION) {
                            device.setPairingConfirmation(true)
                            if (isOrderedBroadcast) abortBroadcast()
                        }
                    } catch (se: SecurityException) {
                        onLogError("Emparejamiento automático restringido por el sistema: ${se.message}")
                    } catch (_: Exception) {
                    }
                }

                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    } ?: return

                    val bondState = intent.getIntExtra(
                        BluetoothDevice.EXTRA_BOND_STATE,
                        BluetoothDevice.BOND_NONE
                    )

                    if (bondState == BluetoothDevice.BOND_BONDED) {
                        updateState(WiiHidConnectionState.CONNECTING, device.name)
                        try {
                            hidDevice?.connect(device)
                        } catch (se: SecurityException) {
                            onLogError("Falta permiso BLUETOOTH_CONNECT: ${se.message}")
                        }
                    }
                }
            }
        }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        @SuppressLint("MissingPermission")
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            isAppRegistered = registered
            if (registered) {
                if (pluggedDevice != null) {
                    hostDevice = pluggedDevice
                    try {
                        hidDevice?.connect(pluggedDevice)
                        updateState(WiiHidConnectionState.CONNECTING, pluggedDevice.name)
                    } catch (_: SecurityException) {
                        updateState(WiiHidConnectionState.WAITING_SYNC, null)
                    }
                } else {
                    updateState(WiiHidConnectionState.WAITING_SYNC, null)
                }
            } else {
                stopSenderLoop()
                hostDevice = null
                updateState(WiiHidConnectionState.UNREGISTERED, null)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    hostDevice = device
                    updateState(WiiHidConnectionState.CONNECTED, device.name)
                    startSenderLoop()
                    // Enviar reporte de estado inicial 0x20 requerido por la Wii
                    sendStatusReport(device)
                }
                BluetoothProfile.STATE_CONNECTING -> {
                    updateState(WiiHidConnectionState.CONNECTING, device.name)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    stopSenderLoop()
                    if (hostDevice?.address == device.address) {
                        hostDevice = null
                    }
                    updateState(
                        if (isAppRegistered) WiiHidConnectionState.WAITING_SYNC
                        else WiiHidConnectionState.UNREGISTERED,
                        null
                    )
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            val reportId = id.toInt() and 0xFF
            if (reportId == WiiHidDescriptor.REPORT_ID_STATUS) {
                sendStatusReport(device)
            } else {
                val payload = buildActiveInputReport(currentReportMode)
                safeReplyReport(device, type, id, payload)
            }
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
            handleWiiOutputCommand(device, id.toInt() and 0xFF, data)
        }

        override fun onInterruptData(device: BluetoothDevice, reportId: Byte, data: ByteArray) {
            handleWiiOutputCommand(device, reportId.toInt() and 0xFF, data)
        }
    }

    @SuppressLint("MissingPermission")
    fun startSyncRegistration() {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            onLogError("Activa el Bluetooth del teléfono antes de sincronizar con la Wii.")
            return
        }

        registerPairingReceiver()

        // Intentar fijar el nombre local para reconocimiento de Wii
        try {
            if (adapter.name != WiiHidDescriptor.DEVICE_NAME) {
                adapter.name = WiiHidDescriptor.DEVICE_NAME
            }
        } catch (_: SecurityException) {
        }

        if (hidDevice != null && isAppRegistered) {
            updateState(WiiHidConnectionState.WAITING_SYNC, null)
            return
        }

        adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile != BluetoothProfile.HID_DEVICE) return
                val deviceProxy = proxy as BluetoothHidDevice
                hidDevice = deviceProxy

                val sdpSettings = BluetoothHidDeviceAppSdpSettings(
                    WiiHidDescriptor.DEVICE_NAME,
                    WiiHidDescriptor.DEVICE_NAME,
                    WiiHidDescriptor.PROVIDER_NAME,
                    BluetoothHidDevice.SUBCLASS1_COMBO,
                    WiiHidDescriptor.HID_REPORT_DESCRIPTOR
                )

                try {
                    val ok = deviceProxy.registerApp(
                        sdpSettings,
                        null,
                        null,
                        callbackExecutor,
                        hidCallback
                    )
                    if (!ok) {
                        onLogError("No se pudo registrar el perfil BluetoothHidDevice en este dispositivo.")
                        updateState(WiiHidConnectionState.UNREGISTERED, null)
                    }
                } catch (se: SecurityException) {
                    onLogError("Permisos Bluetooth requeridos: ${se.message}")
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                if (profile == BluetoothProfile.HID_DEVICE) {
                    stopSenderLoop()
                    hidDevice = null
                    isAppRegistered = false
                    updateState(WiiHidConnectionState.UNREGISTERED, null)
                }
            }
        }, BluetoothProfile.HID_DEVICE)
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        stopSenderLoop()
        try {
            hostDevice?.let { hidDevice?.disconnect(it) }
            if (isAppRegistered) {
                hidDevice?.unregisterApp()
            }
            hidDevice?.let { bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it) }
        } catch (_: Exception) {
        }
        hidDevice = null
        hostDevice = null
        isAppRegistered = false
        unregisterPairingReceiver()
        updateState(WiiHidConnectionState.UNREGISTERED, null)
    }

    /**
     * Procesa reportes de salida (Output Reports) enviados por la consola Wii.
     */
    private fun handleWiiOutputCommand(device: BluetoothDevice, rawReportId: Int, data: ByteArray) {
        if (data.isEmpty() && rawReportId == 0) return

        val cmdId: Int
        val payload: ByteArray
        if (rawReportId == 0 && data.isNotEmpty()) {
            cmdId = data[0].toInt() and 0xFF
            payload = if (data.size > 1) data.copyOfRange(1, data.size) else ByteArray(0)
        } else {
            cmdId = rawReportId
            payload = data
        }

        val firstByte = payload.getOrNull(0)?.toInt()?.and(0xFF) ?: 0
        val rumble = (firstByte and 0x01) != 0
        mainHandler.post { onRumbleChanged(rumble) }

        when (cmdId) {
            0x11 -> {
                // LEDs de jugador (bits 4..7) + Vibración (bit 0)
                currentLedMask = firstByte and 0xF0
                mainHandler.post { onLedMaskChanged(currentLedMask) }
            }

            0x12 -> {
                // Cambio de modo de reporte (ej. 0x33 o 0x37)
                val requestedMode = payload.getOrNull(1)?.toInt()?.and(0xFF) ?: 0x33
                if (requestedMode in 0x30..0x3F) {
                    currentReportMode = requestedMode
                }
                sendAckReport(device, 0x12)
            }

            0x13, 0x1A -> {
                // Activación de cámara IR (paso 1 y paso 2)
                irEnabled = (firstByte and 0x04) != 0
                sendAckReport(device, cmdId)
            }

            0x15 -> {
                // Solicitud de estado -> responder con Report 0x20
                sendStatusReport(device)
            }

            0x16 -> {
                // Escritura de registros/memoria (cámara IR, altavoz) -> responder ACK 0x22
                sendAckReport(device, 0x16)
            }

            0x17 -> {
                // Lectura de EEPROM / Calibración -> responder Report 0x21
                val offset = if (payload.size >= 4) {
                    ((payload[2].toInt() and 0xFF) shl 8) or (payload[3].toInt() and 0xFF)
                } else 0x0016
                val size = if (payload.size >= 6) {
                    (((payload[4].toInt() and 0xFF) shl 8) or (payload[5].toInt() and 0xFF)).coerceIn(1, 16)
                } else 16
                val memReport = WiiHidDescriptor.buildReadMemoryReport0x21(pressedButtons, offset, size)
                safeSendReport(device, WiiHidDescriptor.REPORT_ID_READ_DATA, memReport)
            }
        }
    }

    private fun sendStatusReport(device: BluetoothDevice) {
        val status = WiiHidDescriptor.buildStatusReport0x20(
            buttons = pressedButtons,
            ledMask = currentLedMask,
            irEnabled = irEnabled
        )
        safeSendReport(device, WiiHidDescriptor.REPORT_ID_STATUS, status)
    }

    private fun sendAckReport(device: BluetoothDevice, ackCmdId: Int) {
        val ack = WiiHidDescriptor.buildAckReport0x22(pressedButtons, ackCmdId)
        safeSendReport(device, WiiHidDescriptor.REPORT_ID_ACK, ack)
    }

    private fun buildActiveInputReport(mode: Int): ByteArray {
        val ptr = latestPointerState
        val btns = pressedButtons
        return when (mode) {
            WiiHidDescriptor.REPORT_ID_BUTTONS -> WiiHidDescriptor.buildReport0x30(btns)
            WiiHidDescriptor.REPORT_ID_BUTTONS_ACCEL -> WiiHidDescriptor.buildReport0x31(btns, ptr)
            WiiHidDescriptor.REPORT_ID_BUTTONS_ACCEL_IR10_EXT6 -> WiiHidDescriptor.buildReport0x37(btns, ptr)
            else -> WiiHidDescriptor.buildReport0x33(btns, ptr)
        }
    }

    /**
     * Hilo dedicado de envío HID a 60 Hz (~16.67 ms), separado del hilo OpenCV de cámara.
     */
    private fun startSenderLoop() {
        stopSenderLoop()
        val thread = HandlerThread("WiiHidSenderThread", Process.THREAD_PRIORITY_URGENT_DISPLAY).also {
            it.start()
        }
        senderThread = thread
        val handler = Handler(thread.looper)
        senderHandler = handler

        val reportRunnable = object : Runnable {
            override fun run() {
                val host = hostDevice
                if (currentState == WiiHidConnectionState.CONNECTED && host != null) {
                    val mode = currentReportMode
                    val payload = buildActiveInputReport(mode)
                    safeSendReport(host, mode, payload)
                    handler.postDelayed(this, 16L)
                }
            }
        }
        handler.post(reportRunnable)
    }

    private fun stopSenderLoop() {
        senderHandler?.removeCallbacksAndMessages(null)
        senderThread?.quitSafely()
        try {
            senderThread?.join(300)
        } catch (_: InterruptedException) {
        }
        senderThread = null
        senderHandler = null
    }

    @SuppressLint("MissingPermission")
    private fun safeSendReport(device: BluetoothDevice, reportId: Int, data: ByteArray) {
        try {
            hidDevice?.sendReport(device, reportId, data)
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun safeReplyReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
        try {
            hidDevice?.replyReport(device, type, id, data)
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    private fun registerPairingReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_PAIRING_REQUEST)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            priority = IntentFilter.SYSTEM_HIGH_PRIORITY
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(pairingReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(pairingReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun unregisterPairingReceiver() {
        if (!receiverRegistered) return
        try {
            context.unregisterReceiver(pairingReceiver)
        } catch (_: Exception) {
        }
        receiverRegistered = false
    }

    private fun updateState(next: WiiHidConnectionState, hostName: String?) {
        currentState = next
        mainHandler.post { onConnectionStateChanged(next, hostName) }
    }
}
