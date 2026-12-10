package lt.strikkz.phevmonitor

import android.app.Application
import android.content.Context
import lt.strikkz.phevmonitor.data.CarSession
import lt.strikkz.phevmonitor.data.SignalDb

class PhevApp : Application() {
    lateinit var session: CarSession
        private set
    lateinit var prefs: Prefs
        private set

    override fun onCreate() {
        super.onCreate()
        val json = assets.open("signals.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        session = CarSession(this, SignalDb.parse(json))
        prefs = Prefs(this)
    }
}

class Prefs(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Nominal new-battery capacity for SoH, Ah. Mitsubishi states 40 Ah for 12 kWh packs (2014–2018). */
    var nominalAh: Float
        get() = p.getFloat("nominal_ah", 40f)
        set(v) = p.edit().putFloat("nominal_ah", v).apply()

    var keepScreenOn: Boolean
        get() = p.getBoolean("keep_screen_on", true)
        set(v) = p.edit().putBoolean("keep_screen_on", v).apply()

    /** "classic:<mac>", "ble:<mac>" or "wifi:<host>:<port>" */
    var lastDevice: String?
        get() = p.getString("last_device", null)
        set(v) = p.edit().putString("last_device", v).apply()

    var lastDeviceName: String?
        get() = p.getString("last_device_name", null)
        set(v) = p.edit().putString("last_device_name", v).apply()

    var wifiHost: String
        get() = p.getString("wifi_host", "192.168.0.10") ?: "192.168.0.10"
        set(v) = p.edit().putString("wifi_host", v).apply()

    var wifiPort: Int
        get() = p.getInt("wifi_port", 35000)
        set(v) = p.edit().putInt("wifi_port", v).apply()
}
