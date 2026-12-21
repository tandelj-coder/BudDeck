package dev.jigar.buddeck

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.Intent
import android.os.Looper
import android.view.View
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothDevice
import java.time.Duration

/** The whole app with headphones already connected, which is how people open it. */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [31, 34])
class ConnectedTest {
    private var service: ServiceController<BudsService>? = null
    private val app get() = RuntimeEnvironment.getApplication()
    private fun idle(s: Long) { repeat((s * 4).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250)); Thread.sleep(5) } }

    private fun run(name: String, setup: Prefs.() -> Unit = {}) {
        shadowOf(app).grantPermissions("android.permission.BLUETOOTH_CONNECT", "android.permission.ANSWER_PHONE_CALLS", "android.permission.READ_PHONE_STATE", "android.permission.POST_NOTIFICATIONS")
        Prefs(app).setup()
        val d = ShadowBluetoothDevice.newInstance("AA:BB:CC:DD:EE:FF"); shadowOf(d).setName(name)
        val adapter = Access.adapter(app)!!
        shadowOf(adapter).setBondedDevices(setOf(d))
        val a2dp = Shadow.newInstanceOf(BluetoothA2dp::class.java); shadowOf(a2dp).addDevice(d, BluetoothProfile.STATE_CONNECTED)
        val hfp = Shadow.newInstanceOf(BluetoothHeadset::class.java); shadowOf(hfp).addConnectedDevice(d)
        shadowOf(adapter).setProfileProxy(BluetoothProfile.A2DP, a2dp); shadowOf(adapter).setProfileProxy(BluetoothProfile.HEADSET, hfp)
        val a = Robolectric.buildActivity(MainActivity::class.java).setup()
        service = Robolectric.buildService(BudsService::class.java, Intent()).create().startCommand(0, 1)
        idle(4)
        assertEquals(name, Hub.state.name); assertEquals(d.address, Hub.address)
        for (i in 0..4) {
            a.get().show(i); idle(1)
            val found = ArrayList<View>(); a.get().window.decorView.findViewsWithText(found, "Privacy Policy", View.FIND_VIEWS_WITH_TEXT)
            while (shadowOf(app).nextStartedActivity != null) Unit
            found.single().performClick()
            assertEquals("https://www.termsfeed.com/live/03e26106-6bb7-49c7-8c26-c198f5d8fe9e", shadowOf(app).nextStartedActivity.dataString)
        }
        for (x in listOf(BudsService.TOGGLE_LATENCY, BudsService.NEXT_EQ, BudsService.NEXT_NOISE, BudsService.RECONNECT)) { service!!.withIntent(Intent(x)).startCommand(0, 2); idle(1) }
        shadowOf(a2dp).removeDevice(d); shadowOf(hfp).removeDevice(d)
        app.sendBroadcast(Intent(BluetoothDevice.ACTION_ACL_DISCONNECTED)); idle(1)
        a.pause().stop().destroy()
    }
    @After fun down() { service?.destroy() }

    @Test fun buds() = run("Redmi Buds 6 Play")
    @Test fun jbl() = run("JBL TUNE770NC") { put("eqOn", true); put("gameAuto", true); put("startVolume", 40); rules = mapOf("com.spotify.music" to "Punch") }
}
