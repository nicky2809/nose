# Pepomote Puntero Real — Proyecto Android Studio (OpenCV + BluetoothHidDevice)

Proyecto Android nativo (Android 9+ / API 28+) en **Kotlin + Jetpack Compose + Camera2 + OpenCV 4.10.0 + BluetoothHidDevice** listo para abrir en Android Studio y compilar un APK.

## Estructura del proyecto

```text
android-app/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
└── app/
    ├── build.gradle.kts                     # minSdk 28 + org.opencv:opencv:4.10.0 (Maven Central)
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml              # CAMERA, VIBRATE, HIGH_SAMPLING_RATE_SENSORS y BLUETOOTH_*
        └── java/com/pepomote/realpointer/
            ├── MainActivity.kt              # Permisos en runtime, visibilidad Bluetooth, OpenCV y Compose
            ├── bluetooth/
            │   ├── WiiHidDescriptor.kt      # Descriptor SDP Nintendo RVL-CNT-01 + reportes 0x20-0x37 + IR 12B/10B
            │   └── WiiBluetoothHidService.kt # BluetoothHidDevice, BroadcastReceiver SYNC y envío 60 Hz dedicado
            ├── camera/
            │   └── Camera60FpsManager.kt    # Camera2 API con 60 FPS [60,60] y respaldo [30,30]
            ├── vision/
            │   └── OpticalTrackerOpenCV.kt  # Espejo Core.flip, THRESH_BINARY (245), findContours, X/Y/Z/Roll
            ├── sensors/
            │   └── ComplementarySensorFusion.kt # Fusión IMU (giroscopio + acelerómetro) + anclaje OpenCV sin drift
            └── ui/
                └── PepomoteRealScreen.kt    # Botón SYNC, estado HID, LEDs 0x11, visor OpenCV y mando press-and-hold
```

## Cómo compilar el APK en Android Studio

1. Abre la carpeta `android-app/` en **Android Studio** (**File > Open...**).
2. Espera la sincronización de Gradle (`org.opencv:opencv:4.10.0` se descarga automáticamente).
3. Genera el APK con **Build > Build Bundle(s) / APK(s) > Build APK(s)** (`android-app/app/build/outputs/apk/debug/app-debug.apk`).

## Uso con la consola

1. Pulsa **Sincronizar con Wii (SYNC)** y acepta la visibilidad Bluetooth.
2. Presiona el botón rojo **SYNC** en tu consola Wii.
3. Pulsa **Puntero Real** para activar la cámara trasera a 60 FPS y apuntar hacia la barra sensora (o dos velas).
