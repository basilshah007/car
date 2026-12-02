package com.cardash.dashboard

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private val ui = Handler(Looper.getMainLooper())

    // Views
    private lateinit var timeText: TextView
    private lateinit var dateText: TextView
    private lateinit var weatherText: TextView
    private lateinit var btChip: TextView
    private lateinit var obdChip: TextView
    private lateinit var gpsChip: TextView
    private lateinit var rpmGauge: GaugeView
    private lateinit var speedText: TextView
    private lateinit var speedSource: TextView
    private lateinit var tempValue: TextView
    private lateinit var battValue: TextView
    private lateinit var fuelValue: TextView
    private lateinit var fuelBar: ProgressBar
    private lateinit var consLabel: TextView
    private lateinit var consValue: TextView
    private lateinit var locationText: TextView
    private lateinit var shortcutRow: LinearLayout

    // OBD state
    private var obd: ObdManager? = null
    private var obdState = ObdManager.State.DISCONNECTED
    private var obdDetail = "Not started"
    private var lastObd: ObdManager.Data? = null

    // Location state
    private var locationManager: LocationManager? = null
    private var gpsRegistered = false
    private var netRegistered = false
    private var lastLocation: Location? = null
    private var lastGpsFixTime = 0L
    private var lastGpsSpeedKmh = 0f
    private var placeName: String? = null

    // Weather / geocoder throttling
    @Volatile private var weatherBusy = false
    private var lastWeatherTime = 0L
    private var weatherLine = "Weather: waiting for location..."
    @Volatile private var geocodeBusy = false
    private var lastGeocodeTime = 0L

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFmt = SimpleDateFormat("EEE, d MMM yyyy", Locale.getDefault())

    private val defaultSlots = listOf("maps", "music", "phone", "bluetooth", "settings", "apps")

    private val clockTick = object : Runnable {
        override fun run() {
            val now = Date()
            timeText.text = timeFmt.format(now)
            dateText.text = dateFmt.format(now)
            updateChips()
            ui.postDelayed(this, 1000)
        }
    }

    private val locListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleLocation(location)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private val obdListener = object : ObdManager.Listener {
        override fun onState(state: ObdManager.State, detail: String) {
            runOnUiThread {
                obdState = state
                obdDetail = detail
                if (state != ObdManager.State.CONNECTED) lastObd = null
                updateChips()
                renderAll()
            }
        }

        override fun onData(data: ObdManager.Data) {
            runOnUiThread {
                lastObd = data
                renderAll()
            }
        }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = getSharedPreferences("cardash", MODE_PRIVATE)

        timeText = findViewById(R.id.timeText)
        dateText = findViewById(R.id.dateText)
        weatherText = findViewById(R.id.weatherText)
        btChip = findViewById(R.id.btChip)
        obdChip = findViewById(R.id.obdChip)
        gpsChip = findViewById(R.id.gpsChip)
        rpmGauge = findViewById(R.id.rpmGauge)
        speedText = findViewById(R.id.speedText)
        speedSource = findViewById(R.id.speedSource)
        tempValue = findViewById(R.id.tempValue)
        battValue = findViewById(R.id.battValue)
        fuelValue = findViewById(R.id.fuelValue)
        fuelBar = findViewById(R.id.fuelBar)
        consLabel = findViewById(R.id.consLabel)
        consValue = findViewById(R.id.consValue)
        locationText = findViewById(R.id.locationText)
        shortcutRow = findViewById(R.id.shortcutRow)

        rpmGauge.maxValue = 8000f
        rpmGauge.majorStep = 1000f
        rpmGauge.labelDivisor = 1000f
        rpmGauge.redlineFrom = 6500f
        rpmGauge.title = "RPM x1000"

        obdChip.setOnClickListener { showDevicePicker() }
        buildShortcuts()
        renderAll()
        ensurePermissions()
    }

    override fun onResume() {
        super.onResume()
        hideSystemUi()
        ui.removeCallbacks(clockTick)
        ui.post(clockTick)
        startServices()
    }

    override fun onDestroy() {
        ui.removeCallbacks(clockTick)
        obd?.stop()
        obd = null
        if (gpsRegistered || netRegistered) {
            try {
                locationManager?.removeUpdates(locListener)
            } catch (e: SecurityException) {
            }
            gpsRegistered = false
            netRegistered = false
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
    }

    // ---------------------------------------------------------------- permissions

    private fun wantedPermissions(): List<String> {
        val list = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 31) {
            list += Manifest.permission.BLUETOOTH_CONNECT
            list += Manifest.permission.BLUETOOTH_SCAN
        }
        return list
    }

    private fun has(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun hasBtPermission() =
        Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT)

    private fun ensurePermissions() {
        val missing = wantedPermissions().filter { !has(it) }
        if (missing.isEmpty()) {
            startServices()
        } else {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 100)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        startServices()
    }

    private fun startServices() {
        startLocation()
        startObd()
        updateChips()
    }

    // ---------------------------------------------------------------- location

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) return
        val lm = getSystemService(LOCATION_SERVICE) as? LocationManager ?: return
        locationManager = lm
        if (!gpsRegistered) {
            try {
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    lm.requestLocationUpdates(
                        LocationManager.GPS_PROVIDER, 500L, 0f, locListener, Looper.getMainLooper()
                    )
                    gpsRegistered = true
                }
            } catch (e: Exception) {
            }
        }
        if (!netRegistered) {
            try {
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    lm.requestLocationUpdates(
                        LocationManager.NETWORK_PROVIDER, 5000L, 0f, locListener, Looper.getMainLooper()
                    )
                    netRegistered = true
                }
            } catch (e: Exception) {
            }
        }
        if (lastLocation == null) {
            try {
                val last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                if (last != null) {
                    lastLocation = last
                    maybeUpdateWeather(last)
                    maybeGeocode(last)
                    renderLocation()
                }
            } catch (e: Exception) {
            }
        }
    }

    private fun handleLocation(loc: Location) {
        val now = SystemClock.elapsedRealtime()
        if (loc.provider == LocationManager.GPS_PROVIDER) {
            lastGpsFixTime = now
            lastGpsSpeedKmh = if (loc.hasSpeed()) loc.speed * 3.6f else 0f
            lastLocation = loc
        } else if (lastLocation == null || now - lastGpsFixTime > 30000L) {
            lastLocation = loc
        }
        renderLocation()
        renderSpeed()
        maybeUpdateWeather(loc)
        maybeGeocode(loc)
    }

    private fun maybeUpdateWeather(loc: Location) {
        val now = SystemClock.elapsedRealtime()
        if (weatherBusy) return
        if (lastWeatherTime != 0L && now - lastWeatherTime < 15 * 60_000L) return
        weatherBusy = true
        val lat = loc.latitude
        val lon = loc.longitude
        Thread {
            try {
                val w = WeatherClient.fetch(lat, lon)
                val line = String.format(
                    Locale.US, "Weather: %d°C  %s  ·  wind %d km/h",
                    w.tempC.roundToInt(), WeatherClient.describe(w.code), w.windKmh.roundToInt()
                )
                runOnUiThread {
                    weatherLine = line
                    weatherText.text = line
                    lastWeatherTime = SystemClock.elapsedRealtime()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    weatherLine = "Weather: unavailable (no internet?)"
                    weatherText.text = weatherLine
                    // retry in about one minute
                    lastWeatherTime = SystemClock.elapsedRealtime() - 14 * 60_000L
                }
            } finally {
                weatherBusy = false
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun maybeGeocode(loc: Location) {
        val now = SystemClock.elapsedRealtime()
        if (geocodeBusy) return
        if (lastGeocodeTime != 0L && now - lastGeocodeTime < 120_000L) return
        if (!Geocoder.isPresent()) return
        geocodeBusy = true
        lastGeocodeTime = now
        val lat = loc.latitude
        val lon = loc.longitude
        Thread {
            try {
                val list = Geocoder(this, Locale.getDefault()).getFromLocation(lat, lon, 1)
                val a = list?.firstOrNull()
                val name = if (a == null) null else
                    listOfNotNull(a.subLocality ?: a.thoroughfare, a.locality ?: a.adminArea)
                        .distinct().joinToString(", ").ifEmpty { null }
                runOnUiThread {
                    placeName = name
                    renderLocation()
                }
            } catch (e: Exception) {
                // geocoder not available on this head unit: coordinates are still shown
            } finally {
                geocodeBusy = false
            }
        }.start()
    }

    // ---------------------------------------------------------------- OBD

    private fun btAdapter(): BluetoothAdapter? =
        (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    @SuppressLint("MissingPermission")
    private fun startObd() {
        if (obd?.isRunning == true) return
        val adapter = btAdapter() ?: return
        if (!hasBtPermission()) return
        var addr = prefs.getString("obd_addr", null)
        if (addr == null) {
            addr = try {
                adapter.bondedDevices.firstOrNull { d ->
                    val n = (d.name ?: "").lowercase()
                    listOf("obd", "elm", "v-link", "vgate", "icar", "veepeak", "viecar").any { n.contains(it) }
                }?.address
            } catch (e: SecurityException) {
                null
            }
            if (addr != null) prefs.edit().putString("obd_addr", addr).apply()
        }
        if (addr == null) {
            obdDetail = "No OBD adapter selected - tap the OBD button"
            return
        }
        obd = ObdManager(adapter, addr, obdListener).also { it.start() }
    }

    private fun restartObd() {
        obd?.stop()
        obd = null
        lastObd = null
        obdState = ObdManager.State.DISCONNECTED
        startObd()
        updateChips()
        renderAll()
    }

    @SuppressLint("MissingPermission")
    private fun showDevicePicker() {
        val adapter = btAdapter()
        if (adapter == null) {
            toast("Bluetooth is not available on this device")
            return
        }
        if (!hasBtPermission()) {
            ensurePermissions()
            return
        }
        val bonded = try {
            adapter.bondedDevices.toList()
        } catch (e: SecurityException) {
            emptyList()
        }
        if (bonded.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("No paired Bluetooth devices")
                .setMessage("Pair your ELM327 OBD adapter in the Bluetooth settings first (PIN is usually 1234 or 0000), then come back and tap OBD again.")
                .setPositiveButton("Bluetooth settings") { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    } catch (e: ActivityNotFoundException) {
                        toast("Cannot open Bluetooth settings")
                    }
                }
                .setNegativeButton("Close", null)
                .show()
            return
        }
        val labels = bonded.map { "${it.name ?: "Unknown"}  (${it.address})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select your OBD adapter")
            .setItems(labels) { _, i ->
                prefs.edit().putString("obd_addr", bonded[i].address).apply()
                restartObd()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------------------------------------------------------- rendering

    private fun color(id: Int) = ContextCompat.getColor(this, id)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun setChip(tv: TextView, text: String, c: Int) {
        tv.text = text
        tv.setTextColor(c)
        val g = GradientDrawable()
        g.cornerRadius = dp(16).toFloat()
        g.setColor(ColorUtils.setAlphaComponent(c, 0x33))
        g.setStroke(dp(1), c)
        tv.background = g
    }

    private fun updateChips() {
        // Bluetooth
        val bt = btAdapter()
        when {
            bt == null -> setChip(btChip, "BT N/A", color(R.color.muted))
            !bt.isEnabled -> setChip(btChip, "BT OFF", color(R.color.danger))
            else -> setChip(btChip, "BT ON", color(R.color.ok))
        }
        // OBD
        when {
            obd == null -> setChip(obdChip, "OBD: TAP TO SET", color(R.color.warn))
            obdState == ObdManager.State.CONNECTED -> setChip(obdChip, "OBD CONNECTED", color(R.color.ok))
            obdState == ObdManager.State.CONNECTING -> setChip(obdChip, "OBD CONNECTING", color(R.color.warn))
            else -> setChip(obdChip, "OBD OFFLINE", color(R.color.danger))
        }
        // GPS
        val lm = locationManager
        val gpsOn = try {
            lm != null && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        } catch (e: Exception) {
            false
        }
        val age = SystemClock.elapsedRealtime() - lastGpsFixTime
        when {
            !has(Manifest.permission.ACCESS_FINE_LOCATION) || !gpsOn -> setChip(gpsChip, "GPS OFF", color(R.color.danger))
            lastGpsFixTime != 0L && age < 5000L -> setChip(gpsChip, "GPS FIX", color(R.color.ok))
            else -> setChip(gpsChip, "GPS SEARCHING", color(R.color.warn))
        }
    }

    private fun renderAll() {
        renderSpeed()
        renderEngine()
        renderLocation()
        weatherText.text = weatherLine
    }

    private fun renderSpeed() {
        val now = SystemClock.elapsedRealtime()
        val obdSpeed = lastObd?.speedKmh
        val speed: Int
        val source: String
        if (obdSpeed != null && obdState == ObdManager.State.CONNECTED) {
            speed = obdSpeed
            source = "OBD"
        } else if (lastGpsFixTime != 0L && now - lastGpsFixTime < 3000L) {
            speed = if (lastGpsSpeedKmh < 2f) 0 else lastGpsSpeedKmh.roundToInt()
            source = "GPS"
        } else {
            speed = 0
            source = "NO SIGNAL"
        }
        speedText.text = speed.toString()
        speedSource.text = source
    }

    private fun renderEngine() {
        val d = lastObd

        val rpm = d?.rpm
        rpmGauge.setValue(rpm?.toFloat() ?: 0f, rpm?.toString() ?: "--")

        val temp = d?.coolantC
        if (temp == null) {
            tempValue.text = "--"
            tempValue.setTextColor(color(R.color.text))
        } else {
            tempValue.text = "$temp°C"
            tempValue.setTextColor(
                color(
                    when {
                        temp < 60 -> R.color.cold
                        temp <= 105 -> R.color.ok
                        temp <= 115 -> R.color.warn
                        else -> R.color.danger
                    }
                )
            )
        }

        val volts = d?.voltage
        if (volts == null) {
            battValue.text = "--"
            battValue.setTextColor(color(R.color.text))
        } else {
            battValue.text = String.format(Locale.US, "%.1f V", volts)
            battValue.setTextColor(
                color(
                    when {
                        volts < 11.8 -> R.color.danger
                        volts < 12.2 -> R.color.warn
                        volts <= 15.0 -> R.color.ok
                        else -> R.color.warn
                    }
                )
            )
        }

        val fuel = d?.fuelPercent
        if (fuel == null) {
            fuelValue.text = "--"
            fuelBar.progress = 0
        } else {
            val pct = fuel.roundToInt().coerceIn(0, 100)
            fuelValue.text = "$pct%"
            fuelBar.progress = pct
            val c = if (pct < 15) color(R.color.danger) else if (pct < 30) color(R.color.warn) else color(R.color.accent)
            fuelBar.progressTintList = ColorStateList.valueOf(c)
            fuelValue.setTextColor(if (pct < 15) color(R.color.danger) else color(R.color.text))
        }

        val per100 = d?.lPer100
        val lph = d?.fuelRateLph
        when {
            per100 != null -> {
                consLabel.text = "CONSUMPTION L/100KM"
                consValue.text = String.format(Locale.US, "%.1f", per100)
            }
            lph != null -> {
                consLabel.text = "FUEL FLOW L/H"
                consValue.text = String.format(Locale.US, "%.1f", lph)
            }
            else -> {
                consLabel.text = "CONSUMPTION"
                consValue.text = "--"
            }
        }
    }

    private fun renderLocation() {
        val loc = lastLocation
        val base = if (loc == null) {
            "GPS: waiting for location..."
        } else {
            val coords = String.format(Locale.US, "%.5f, %.5f", loc.latitude, loc.longitude)
            val p = placeName
            if (p != null) "$coords  ·  $p" else coords
        }
        locationText.text = if (obdState != ObdManager.State.CONNECTED) "$base   |   OBD: $obdDetail" else base
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // ---------------------------------------------------------------- shortcuts

    private fun slotKey(i: Int): String = prefs.getString("slot$i", defaultSlots[i]) ?: defaultSlots[i]

    private fun intentFor(key: String): Intent? = when {
        key == "maps" -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"))
        key == "music" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC)
        key == "phone" -> Intent(Intent.ACTION_DIAL)
        key == "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        key == "settings" -> Intent(Settings.ACTION_SETTINGS)
        key.startsWith("pkg:") -> packageManager.getLaunchIntentForPackage(key.removePrefix("pkg:"))
        else -> null
    }

    private fun labelFor(key: String): String = when {
        key == "maps" -> "Maps"
        key == "music" -> "Music"
        key == "phone" -> "Phone"
        key == "bluetooth" -> "Bluetooth"
        key == "settings" -> "Settings"
        key == "apps" -> "All apps"
        key.startsWith("pkg:") -> try {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(key.removePrefix("pkg:"), 0)
            ).toString()
        } catch (e: Exception) {
            "App"
        }
        else -> "App"
    }

    private fun iconFor(key: String): Drawable? {
        val fallback = ContextCompat.getDrawable(this, R.drawable.ic_apps)
        return try {
            when {
                key == "apps" -> fallback
                key.startsWith("pkg:") -> packageManager.getApplicationIcon(key.removePrefix("pkg:"))
                else -> {
                    val ri = intentFor(key)?.let { packageManager.resolveActivity(it, 0) }
                    if (ri == null || ri.activityInfo.packageName == "android") fallback
                    else ri.loadIcon(packageManager)
                }
            }
        } catch (e: Exception) {
            fallback
        }
    }

    private fun buildShortcuts() {
        shortcutRow.removeAllViews()
        for (i in defaultSlots.indices) {
            val key = slotKey(i)
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_card)
                isClickable = true
                isFocusable = true
            }
            val icon = ImageView(this).apply {
                setImageDrawable(iconFor(key))
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            }
            val label = TextView(this).apply {
                text = labelFor(key)
                setTextColor(color(R.color.text))
                textSize = 12f
                gravity = Gravity.CENTER
                maxLines = 1
            }
            cell.addView(icon)
            cell.addView(label)
            cell.setOnClickListener { launchShortcut(key) }
            cell.setOnLongClickListener {
                chooseAppForSlot(i)
                true
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            lp.setMargins(dp(4), 0, dp(4), 0)
            shortcutRow.addView(cell, lp)
        }
    }

    private fun launchShortcut(key: String) {
        if (key == "apps") {
            showAppList("All apps", false)
            return
        }
        val intent = intentFor(key)
        if (intent == null) {
            toast("App not found - long-press the tile to choose another app")
            return
        }
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            toast("No app found for ${labelFor(key)} - long-press the tile to choose one")
        }
    }

    private fun launchableApps(): List<ResolveInfo> {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(i, 0)
            .filter { it.activityInfo.packageName != packageName }
            .sortedBy { it.loadLabel(packageManager).toString().lowercase() }
    }

    /** Shows every installed app. In launch mode the tapped app starts, otherwise it is assigned to [slot]. */
    private fun showAppList(title: String, assign: Boolean, slot: Int = -1) {
        val apps = launchableApps()
        val names = apps.map { it.loadLabel(packageManager).toString() }.toMutableList()
        if (assign) names.add(0, "Reset to default")
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(names.toTypedArray()) { _, which ->
                if (assign) {
                    if (which == 0) {
                        prefs.edit().remove("slot$slot").apply()
                    } else {
                        val pkg = apps[which - 1].activityInfo.packageName
                        prefs.edit().putString("slot$slot", "pkg:$pkg").apply()
                    }
                    buildShortcuts()
                } else {
                    val pkg = apps[which].activityInfo.packageName
                    val intent = packageManager.getLaunchIntentForPackage(pkg)
                    if (intent != null) startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseAppForSlot(slot: Int) {
        showAppList("Choose app for this tile", true, slot)
    }
}
