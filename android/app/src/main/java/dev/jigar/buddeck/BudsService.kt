package dev.jigar.buddeck

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.view.KeyEvent

/** Runs only while the buds are connected (plus a minute), and holds everything together. */
@SuppressLint("MissingPermission")
class BudsService : Service() {
    private lateinit var prefs: Prefs
    private lateinit var sound: Sound
    private lateinit var games: Games
    private lateinit var calls: Calls
    private var link: BudsLink? = null
    private var linked: String? = null
    private var connected = false
    private val profiles = HashMap<Int, BluetoothProfile>()
    private var warned = false
    private val quit = Runnable { if (!connected) stopSelf() }
    private val onState = { pauseForTalk(); notifyState(); Widget.update(this); LatencyTile.refresh(this); checkBattery() }

    private val proxies = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { profiles[profile] = proxy; recheck() }
        override fun onServiceDisconnected(profile: Int) { profiles.remove(profile) }
    }
    private val bluetooth = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { if (i.action == BATTERY_CHANGED) battery(i) else recheck() }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this); sound = Sound(this); calls = Calls(this)
        games = Games(this, { on -> command { setLowLatency(on) } }, { sound.apply() })
        getSystemService(NotificationManager::class.java).apply {
            createNotificationChannel(NotificationChannel("status", "Buds status", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
            createNotificationChannel(NotificationChannel("battery", "Low battery", NotificationManager.IMPORTANCE_DEFAULT))
        }
        sound.start(); games.start()
        Hub.listen(onState)
        val f = IntentFilter(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        f.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        f.addAction(BATTERY_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(bluetooth, f, RECEIVER_EXPORTED) else registerReceiver(bluetooth, f)
        Access.adapter(this)?.let { a -> listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET).forEach { a.getProfileProxy(this, proxies, it) } }
        instance = this
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(1, notification())
        } catch (e: Exception) { Hub.log("service: ${e.message}"); stopSelf(); return START_NOT_STICKY }
        when (i?.action) {
            TOGGLE_LATENCY -> toggleLatency()
            NEXT_EQ -> nextEq()
            NEXT_NOISE -> nextNoise()
            RECONNECT -> { link?.close(); link = null; linked = null }
        }
        calls.start()
        recheck()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        instance = null
        Hub.unlisten(onState); Hub.main.removeCallbacks(quit)
        link?.close(); games.stop(); calls.stop(); sound.stop()
        unregisterReceiver(bluetooth)
        Access.adapter(this)?.let { a -> profiles.toList().forEach { (k, v) -> a.closeProfileProxy(k, v) } }
        Hub.set(BudsState(name = Hub.state.name, model = Hub.state.model))
        Widget.update(this)
        super.onDestroy()
    }

    /** Compares what is connected now with what we were doing, and starts or stops accordingly. */
    private fun recheck() {
        val device = Access.choose(this, profiles.values.flatMap { it.connectedDevices }.distinctBy { it.address })
        val now = device != null
        val switched = linked != null && linked != device?.address
        if (device != null) Hub.address = device.address // stays set after a disconnect, so the EQ screen keeps its values
        if (now != connected || switched) {
            connected = now
            sound.setConnected(now); calls.setConnected(now)
            if (now) startVolume()
        }
        if (!now || switched) { link?.close(); link = null; linked = null; warned = false }
        Hub.main.removeCallbacks(quit)
        if (device != null) {
            if (linked == null) {
                linked = device.address
                val model = Model.of(device.name)
                if (model != Model.OTHER) link = BudsLink(device, model)
                else Hub.set(BudsState(name = device.name, model = model, left = level(device), message = COMMON))
            }
        } else { Hub.set(BudsState(name = Hub.state.name, model = Hub.state.model)); Hub.main.postDelayed(quit, 60_000) }
    }

    private fun startVolume() {
        val pct = prefs.int("startVolume")
        if (pct <= 0) return
        // Wait for Android to move media audio over to the buds first.
        Hub.main.postDelayed({
            val am = getSystemService(AudioManager::class.java)
            if (connected) try { am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * pct / 100, 0) } catch (_: SecurityException) {}
        }, 2_000)
    }

    /** Any headphones: the battery level most of them tell the phone over the standard hands-free link. */
    @SuppressLint("MissingPermission")
    private fun level(d: BluetoothDevice): Battery? = try {
        (BluetoothDevice::class.java.getMethod("getBatteryLevel").invoke(d) as Int).takeIf { it in 0..100 }?.let { Battery(it, false) }
    } catch (_: Exception) { null }

    private fun battery(i: Intent) {
        val d = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            else @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        val v = i.getIntExtra("android.bluetooth.device.extra.BATTERY_LEVEL", -1)
        if (d?.address == linked && Hub.state.model == Model.OTHER && v in 0..100) { Hub.set(Hub.state.copy(left = Battery(v, false))); checkBattery() }
    }

    private fun checkBattery() {
        val s = Hub.state
        val low = (if (BudsService.single(s)) listOf("Headphones" to s.left) else listOf("Left" to s.left, "Right" to s.right)).filter { (_, b) -> b != null && !b.charging && b.percent <= 20 }
        if (low.isEmpty()) { if (s.left != null || s.right != null) warned = false; return }
        if (warned || !prefs.bool("batteryAlert", true)) return
        warned = true
        getSystemService(NotificationManager::class.java).notify(2, Notification.Builder(this, "battery")
            .setSmallIcon(R.drawable.ic_buds).setContentTitle("Headphones are running low")
            .setContentText(low.joinToString("   ") { "${it.first} ${it.second!!.percent}%" }).setAutoCancel(true).build())
    }

    private fun toggleLatency() { val on = Hub.state.lowLatency ?: return; command { setLowLatency(!on) } }
    private fun mediaKey(code: Int) = getSystemService(AudioManager::class.java).run {
        dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private var paused = false
    private var lastNoise: Noise? = null
    private fun pauseForTalk() {
        val now = Hub.state.noise
        if (now == lastNoise) return
        val was = lastNoise
        lastNoise = now
        if (now == Noise.TALK && was != null && prefs.bool("talkPause") && getSystemService(AudioManager::class.java).isMusicActive) { paused = true; mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE) }
        else if (was == Noise.TALK && paused) { paused = false; if (now != null) mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY) }
    }

    private fun nextNoise() { val n = Hub.state.noise ?: return; command { setNoise(Noise.entries[(n.ordinal + 1) % Noise.entries.size]) } }
    private fun nextEq() {
        if (Hub.state.model == Model.BUDS && !prefs.bool("eqOn")) return nextBudsEq()
        val all = prefs.presets().entries.toList()
        val next = all[(all.indexOfFirst { it.value.contentEquals(prefs.eqBands) } + 1) % all.size]
        prefs.eqBands = next.value; prefs.put("eqOn", true); sound.apply()
    }
    private fun nextBudsEq() { val ids = Buds.EQ.keys.toList(); val i = ids.indexOf(Hub.state.eq ?: return); command { setEq(ids[(i + 1) % ids.size]) } }

    private var shown: String? = null
    private fun notifyState() {
        val s = Hub.state
        val key = "${s.phase}${s.name}${s.left}${s.right}${s.case}${s.lowLatency}${s.noise}${eqName(this)}"
        if (key == shown) return
        shown = key
        getSystemService(NotificationManager::class.java).notify(1, notification())
    }

    private fun notification(): Notification {
        val s = Hub.state
        val b = Notification.Builder(this, "status").setSmallIcon(R.drawable.ic_buds).setOngoing(true).setOnlyAlertOnce(true)
            .setContentTitle(if (s.phase == Phase.READY && s.left != null) batteryLine(s) else s.name ?: "BudDeck")
            .setContentText(when (s.phase) {
                Phase.READY -> listOfNotNull("EQ: ${eqName(this)}", s.noise?.label, "Low latency".takeIf { s.lowLatency == true }).joinToString(", ")
                Phase.CONNECTING -> "Connecting to the controls"
                Phase.OFF -> if (connected) "EQ: ${eqName(this)}" else "Waiting for your headphones"
            })
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        if (s.phase == Phase.READY) {
            b.addAction(Notification.Action.Builder(null, if (s.lowLatency == true) "Low latency off" else "Low latency on", pending(this, TOGGLE_LATENCY)).build())
            if (s.noise != null) b.addAction(Notification.Action.Builder(null, "Noise mode", pending(this, NEXT_NOISE)).build())
        }
        if (connected) b.addAction(Notification.Action.Builder(null, "Next EQ", pending(this, NEXT_EQ)).build())
        return b.build()
    }

    companion object {
        const val TOGGLE_LATENCY = "latency"; const val NEXT_EQ = "eq"; const val NEXT_NOISE = "noise"; const val RECONNECT = "reconnect"
        @SuppressLint("StaticFieldLeak") private var instance: BudsService? = null

        fun start(c: Context, action: String? = null) {
            if (!Access.bluetooth(c)) return
            try { c.startForegroundService(Intent(c, BudsService::class.java).setAction(action)) } catch (e: IllegalStateException) { Hub.log("start: ${e.message}") }
        }
        fun command(block: Remote.() -> Unit): Boolean = instance?.link?.run(block) ?: false
        /** Call after changing a saved setting. */
        fun settingsChanged() { instance?.sound?.apply() }
        fun pending(c: Context, action: String): PendingIntent = PendingIntent.getForegroundService(c, action.hashCode(),
            Intent(c, BudsService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        /** The EQ in use, for the notification, widget and tile. */
        fun eqName(c: Context): String {
            val p = Prefs(c); val s = Hub.state
            if (!p.bool("eqOn")) return if (s.model == Model.BUDS) Buds.EQ[s.eq] ?: "Off" else "Off"
            val bands = Sound.effective(p).first
            return p.presets().entries.firstOrNull { it.value.contentEquals(bands) }?.key ?: "Custom"
        }
        const val BATTERY_CHANGED = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
        const val COMMON = "Custom EQ, EQ per app, calls, game mode and shortcuts work with these"
        fun single(s: BudsState) = s.model == Model.JBL || s.model == Model.OTHER || s.nothing?.single == true
        fun batteryLine(s: BudsState) = if (single(s)) "Battery ${s.left?.percent}%" else listOf("L" to s.left, "R" to s.right, "Case" to s.case)
            .filter { it.second != null }.joinToString("   ") { "${it.first} ${it.second!!.percent}%" }.ifEmpty { "Connected" }
    }
}

/** Wakes the app when the buds connect. */
class ConnectReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != BluetoothDevice.ACTION_ACL_CONNECTED || !Access.bluetooth(c)) return
        @Suppress("DEPRECATION") val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
        if (Access.isHeadphones(c, d)) BudsService.start(c)
    }
}
