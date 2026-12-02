# CarDash - Android car dashboard

Landscape dashboard for an Android head unit (Android 5.0+).

| Feature | How it works |
|---|---|
| Digital speedometer | OBD speed when the adapter is connected, otherwise GPS speed (source shown under the number) |
| RPM gauge | Animated analog gauge with red zone from 6500 rpm (edit `MainActivity.onCreate` for your engine) |
| Engine temperature | Coolant temp (PID 0105), colour coded: blue < 60, green, amber > 105, red > 115 C |
| Battery voltage | ECU voltage (PID 0142), falls back to the adapter's own reading (ATRV) |
| Fuel level and consumption | Fuel level (PID 012F). Consumption (L/100 km) from the fuel-rate PID 015E, or estimated from the MAF sensor (petrol) |
| Date, time, weather | Clock from the device. Weather from Open-Meteo (free, no key) using your GPS position. Needs internet (phone hotspot) |
| GPS location | Coordinates plus place name (if the head unit has a geocoder) |
| Bluetooth / OBD / GPS status | Three status chips at the top. Tap the OBD chip to choose the adapter |
| Quick app shortcuts | 6 tiles at the bottom. Long-press a tile to assign any installed app. "All apps" opens a full app list |

## Get the APK (pick one)

### A. GitHub Actions (no installs on your side)
1. Create a free GitHub account and a new empty repository.
2. Upload the contents of this folder (drag and drop in the browser works, keep the `.github` folder).
3. Open the **Actions** tab, wait for "Build APK" to finish (about 3-5 minutes).
4. Open the finished run and download the **CarDash-debug-apk** artifact. It contains `app-debug.apk`.

### B. Android Studio
1. Install Android Studio, choose **Open** and select this folder.
2. Let Gradle sync, then **Build > Build APK(s)**.
3. The file is at `app/build/outputs/apk/debug/app-debug.apk`.

### C. Command line
Needs JDK 17+ and the Android SDK (`ANDROID_HOME` set):
```
./gradlew assembleDebug
```

## Install on the head unit
- Copy `app-debug.apk` to a USB stick, open it with the head unit's file manager and allow "install from unknown sources", or
- `adb install app-debug.apk` over USB/Wi-Fi.

## First run
1. Pair your ELM327 adapter in the head unit's Bluetooth settings first (PIN usually 1234 or 0000).
2. Start CarDash and allow Location and Bluetooth permissions.
3. The app auto-selects a paired device named OBD / ELM / V-LINK / VGATE / iCar / Veepeak / Viecar. Otherwise tap the **OBD** chip and choose it.
4. Ignition must be on for OBD data. The app reconnects automatically every few seconds.
5. Optional: set CarDash as the Home app in the head unit's settings.

## Notes and limits
- Supported adapters: classic Bluetooth ELM327 (SPP). Bluetooth LE-only adapters are not supported.
- Not every car answers every PID. Fuel level (012F) and fuel-rate (015E) are missing on many cars; the card then shows "--" or a MAF-based estimate. The estimate assumes petrol (air-fuel ratio 14.7, 745 g/L). Change `AFR_PETROL` / `PETROL_G_PER_L` in `ObdManager.kt` for other fuels.
- Speed is in km/h. Temperature in C.
- This is a debug-signed build, fine for personal use. This code was written without access to the Android SDK, so it has not been test-compiled or run on a vehicle yet. If the build reports an error, send me the message and I will fix it.
