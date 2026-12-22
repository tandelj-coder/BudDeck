package dev.jigar.buddeck

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Shared state between the service, the screens, the widget and the tile. */
object Hub {
    val main = Handler(Looper.getMainLooper())
    @Volatile var state = BudsState(); private set
    /** Address of the pair in use, so each one keeps its own EQ. */
    @Volatile var address: String? = null
    /** The app whose EQ rule applies right now. */
    @Volatile var ruleApp: String? = null
    private val listeners = LinkedHashSet<() -> Unit>()
    private val log = ArrayDeque<String>()

    fun set(s: BudsState) { state = s; changed() }
    fun changed() { main.post { listeners.toList().forEach { it() } } }
    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }

    fun log(line: String) {
        synchronized(log) {
            log.addLast(SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "  " + line)
            while (log.size > 80) log.removeFirst()
        }
        changed()
    }
    fun logText() = synchronized(log) { log.joinToString("\n") }
}

/** Saved choices. */
class Prefs(c: Context) {
    val sp: SharedPreferences = c.getSharedPreferences("buddeck", Context.MODE_PRIVATE)
    private fun edit(b: SharedPreferences.Editor.() -> Unit) = sp.edit().apply(b).apply()
    fun bool(k: String, d: Boolean = false) = sp.getBoolean(k, d)
    fun int(k: String, d: Int = 0) = sp.getInt(k, d)
    fun str(k: String) = sp.getString(k, null)
    fun put(k: String, v: Boolean) = edit { putBoolean(k, v) }
    fun put(k: String, v: Int) = edit { putInt(k, v) }
    fun put(k: String, v: String?) = edit { putString(k, v) }

    var eqBands: FloatArray
        get() = (str("eqBands_${Hub.address}") ?: str("eqBands"))?.let(EqShare::bands) ?: FloatArray(Sound.FREQS.size)
        set(v) { put("eqBands", v.joinToString(",")); if (Hub.address != null) put("eqBands_${Hub.address}", v.joinToString(",")) }
    var bass: Int
        get() = int("bass_${Hub.address}", int("bass"))
        set(v) { put("bass", v); if (Hub.address != null) put("bass_${Hub.address}", v) }

    /** Presets saved by the user. */
    var own: Map<String, FloatArray>
        get() = map("eqOwn").mapNotNull { (k, v) -> EqShare.bands(v)?.let { k to it } }.toMap()
        set(v) = putMap("eqOwn", v.mapValues { it.value.joinToString(",") })
    /** App package to preset name. */
    var rules: Map<String, String> get() = map("eqRules"); set(v) = putMap("eqRules", v)

    fun presets(model: Model = Hub.state.model) = Sound.PRESETS + (if (model == Model.JBL) mapOf(Sound.JBL_NAME to Sound.JBL) else emptyMap()) + own
    private fun map(k: String): Map<String, String> = str(k)?.let { s -> JSONObject(s).let { o -> o.keys().asSequence().associateWith { o.getString(it) } } } ?: emptyMap()
    private fun putMap(k: String, v: Map<String, String>) = put(k, JSONObject(v).toString())
    var games: Set<String>
        get() = sp.getStringSet("games", null)?.toSet() ?: emptySet()
        set(v) = edit { putStringSet("games", v) }

    fun callAction(signal: Signal) = CallAction.entries[int("call_${signal.name}", signal.default.ordinal)]
}

/** One line of text that carries an EQ between the phone and the Mac. */
object EqShare {
    fun bands(s: String): FloatArray? = s.split(",").map { it.trim().toFloatOrNull() ?: return null }
        .takeIf { l -> l.size == Sound.FREQS.size && l.all { it in -Sound.RANGE.toFloat()..Sound.RANGE.toFloat() } }?.toFloatArray()
    fun write(name: String, b: FloatArray) = "buddeck-eq|${name.replace("|", " ")}|${b.joinToString(",") { it.toInt().toString() }}"
    fun read(s: String): Pair<String, FloatArray>? {
        val p = s.trim().split("|")
        if (p.size != 3 || p[0] != "buddeck-eq" || p[1].isBlank() || p[1].length > 40) return null
        return bands(p[2])?.let { p[1].trim() to it }
    }
}

object Access {
    fun has(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    fun bluetooth(c: Context) = Build.VERSION.SDK_INT < 31 || has(c, Manifest.permission.BLUETOOTH_CONNECT)
    fun notify(c: Context) = Build.VERSION.SDK_INT < 33 || has(c, Manifest.permission.POST_NOTIFICATIONS)
    fun calls(c: Context) = has(c, Manifest.permission.ANSWER_PHONE_CALLS) && has(c, Manifest.permission.READ_PHONE_STATE)
    fun usage(c: Context) = c.getSystemService(AppOpsManager::class.java)
        .unsafeCheckOpNoThrowCompat(Process.myUid(), c.packageName) == AppOpsManager.MODE_ALLOWED
    fun notificationListener(c: Context) = Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners")
        ?.split(":")?.any { ComponentName.unflattenFromString(it)?.packageName == c.packageName } == true

    @Suppress("DEPRECATION")
    private fun AppOpsManager.unsafeCheckOpNoThrowCompat(uid: Int, pkg: String) =
        if (Build.VERSION.SDK_INT >= 29) unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, uid, pkg)
        else checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, uid, pkg)

    @Suppress("DEPRECATION") fun adapter0(): BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    fun adapter(c: Context): BluetoothAdapter? = c.getSystemService(BluetoothManager::class.java)?.adapter

    @SuppressLint("MissingPermission")
    fun paired(c: Context): List<BluetoothDevice> =
        if (!bluetooth(c)) emptyList() else adapter(c)?.bondedDevices?.toList().orEmpty()

    /** Headphones only: cars and speakers are left alone unless the user picks them. */
    @SuppressLint("MissingPermission")
    fun isHeadphones(c: Context, d: BluetoothDevice): Boolean {
        val kind = d.bluetoothClass?.deviceClass
        return d.address == Prefs(c).str("address") || Model.of(d.name) != Model.OTHER ||
            kind == BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES || kind == BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET
    }

    /** From what is connected: the pair the user picked, then a model with controls, then any headphones. */
    @SuppressLint("MissingPermission")
    fun choose(c: Context, connected: Collection<BluetoothDevice>): BluetoothDevice? {
        val ok = connected.filter { isHeadphones(c, it) }
        val saved = Prefs(c).str("address")
        return ok.firstOrNull { it.address == saved } ?: ok.firstOrNull { Model.of(it.name) != Model.OTHER } ?: ok.firstOrNull()
    }
}
