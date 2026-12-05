package com.pepomote.realpointer

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.pepomote.realpointer.bluetooth.WiiBluetoothHidService
import com.pepomote.realpointer.bluetooth.WiiButton
import com.pepomote.realpointer.bluetooth.WiiHidConnectionState
import com.pepomote.realpointer.camera.Camera60FpsManager
import com.pepomote.realpointer.sensors.ComplementarySensorFusion
import com.pepomote.realpointer.ui.PepomoteRealScreen
import com.pepomote.realpointer.vision.OpticalTrackerOpenCV
import org.opencv.android.OpenCVLoader

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val openCvReady = OpenCVLoader.initLocal()

        setContent {
            val context = LocalContext.current

            var hidConnectionState by remember { mutableStateOf(WiiHidConnectionState.UNREGISTERED) }
            var connectedHostName by remember { mutableStateOf<String?>(null) }
            var wiiLedMask by remember { mutableIntStateOf(0x10) }
            var pressedButtons by remember { mutableStateOf<Set<WiiButton>>(emptySet()) }
            var trackingActive by remember { mutableStateOf(false) }
            var errorMessage by remember {
                mutableStateOf(if (!openCvReady) "No se pudo inicializar OpenCV." else null)
            }

            val tracker = remember { OpticalTrackerOpenCV() }
            val fusion = remember { ComplementarySensorFusion(context) }

            val hidService = remember {
                WiiBluetoothHidService(
                    context = context,
                    onConnectionStateChanged = { state, host ->
                        hidConnectionState = state
                        connectedHostName = host
                        // Activar seguimiento cámara + IMU automáticamente al conectar o esperar SYNC
                        trackingActive = state != WiiHidConnectionState.UNREGISTERED
                    },
                    onRumbleChanged = { rumbleOn ->
                        setContinuousRumble(context, rumbleOn)
                    },
                    onLedMaskChanged = { mask ->
                        wiiLedMask = mask
                    },
                    onLogError = { msg ->
                        errorMessage = msg
                    }
                )
            }

            LaunchedEffect(pressedButtons) {
                hidService.updateButtons(pressedButtons)
            }

            val cameraManager = remember {
                Camera60FpsManager(
                    context = context,
                    onFrame = { image, sensorOrientation ->
                        val result = tracker.processImage(
                            image = image,
                            sensorOrientationDeg = sensorOrientation,
                            thresholdValue = 245.0,
                            minContourArea = 4.0,
                            sensitivity = 1.25f,
                            mirrorHorizontal = true,
                            renderDebugBitmap = false
                        )
                        fusion.applyOpticalCorrection(result)
                    },
                    onFpsNegotiated = { },
                    onError = { msg ->
                        runOnUiThread { errorMessage = msg }
                    }
                )
            }

            val discoverableLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult()
            ) {
                hidService.startSyncRegistration()
            }

            val launchDiscoverableAndSync = {
                errorMessage = null
                val discoverIntent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                    putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
                }
                discoverableLauncher.launch(discoverIntent)
            }

            val permissionsLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestMultiplePermissions()
            ) { results ->
                val allGranted = results.values.all { it }
                if (allGranted) {
                    launchDiscoverableAndSync()
                } else {
                    errorMessage = "Se requieren permisos de cámara y Bluetooth para conectar a la Wii."
                }
            }

            val requestWiiSync = {
                if (hidConnectionState != WiiHidConnectionState.UNREGISTERED) {
                    hidService.stop()
                    trackingActive = false
                } else {
                    val required = mutableListOf(Manifest.permission.CAMERA)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        required.add(Manifest.permission.BLUETOOTH_CONNECT)
                        required.add(Manifest.permission.BLUETOOTH_SCAN)
                        required.add(Manifest.permission.BLUETOOTH_ADVERTISE)
                    }

                    val missing = required.filter { perm ->
                        ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
                    }

                    if (missing.isEmpty()) {
                        launchDiscoverableAndSync()
                    } else {
                        permissionsLauncher.launch(missing.toTypedArray())
                    }
                }
            }

            LaunchedEffect(trackingActive) {
                val hasCam = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED

                if (trackingActive && hasCam && openCvReady) {
                    fusion.start { updated ->
                        hidService.updatePointerState(updated)
                    }
                    cameraManager.start()
                } else {
                    cameraManager.stop()
                    fusion.stop()
                }
            }

            DisposableEffect(Unit) {
                onDispose {
                    cameraManager.stop()
                    fusion.stop()
                    tracker.release()
                    hidService.stop()
                }
            }

            val scheme = lightColorScheme(
                primary = Color(0xFF009AC7),
                background = Color(0xFFF4F6F9),
                surface = Color(0xFFFFFFFF)
            )

            MaterialTheme(colorScheme = scheme) {
                PepomoteRealScreen(
                    hidConnectionState = hidConnectionState,
                    connectedHostName = connectedHostName,
                    wiiLedMask = wiiLedMask,
                    onSyncWithWiiClick = requestWiiSync,
                    pressedButtons = pressedButtons,
                    onButtonChange = { btn, isPressed ->
                        pressedButtons = if (isPressed) {
                            triggerHaptic(context, 16L)
                            pressedButtons + btn
                        } else {
                            pressedButtons - btn
                        }
                    },
                    errorMessage = errorMessage
                )
            }
        }
    }

    private fun triggerHaptic(context: Context, ms: Long) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(
                    VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                @Suppress("DEPRECATION")
                val v = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Exception) {
        }
    }

    private fun setContinuousRumble(context: Context, enabled: Boolean) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (enabled) {
                vibrator.vibrate(VibrationEffect.createOneShot(180L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                vibrator.cancel()
            }
        } catch (_: Exception) {
        }
    }
}
