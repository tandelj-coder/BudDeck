package dev.jigar.buddeck

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBluetoothDevice
import java.time.Duration

@RunWith(RobolectricTestRunner::class) @Config(sdk = [28, 31, 34])
class ServiceTest {
    @Test fun startsAndQuitsWhenTheBudsAreAway() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions("android.permission.BLUETOOTH_CONNECT", "android.permission.ANSWER_PHONE_CALLS", "android.permission.READ_PHONE_STATE")
        val d = ShadowBluetoothDevice.newInstance("AA:BB:CC:DD:EE:FF")
        shadowOf(d).setName("Redmi Buds 6 Play")
        @Suppress("DEPRECATION") shadowOf(BluetoothAdapter.getDefaultAdapter()).setBondedDevices(setOf(d))
        assertEquals(d.address, Access.choose(app, listOf(d))?.address)
        Prefs(app).put("eqOn", true); Prefs(app).put("gameAuto", true)
        val c = Robolectric.buildService(BudsService::class.java, Intent()).create().startCommand(0, 1)
        for (a in listOf(BudsService.TOGGLE_LATENCY, BudsService.NEXT_EQ, BudsService.RECONNECT)) c.withIntent(Intent(a)).startCommand(0, 2)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
        c.destroy()
        assertFalse(BudsService.command { setEq(1) })
    }
    @Test fun appRuleOverridesTheEq() {
        val p = Prefs(RuntimeEnvironment.getApplication())
        Hub.address = "A"; p.eqBands = Sound.PRESETS["Punch"]!!; p.bass = 3
        Hub.address = "B"; p.eqBands = Sound.PRESETS["Flat"]!!; p.bass = 0
        Hub.address = "A"; assertArrayEquals(Sound.PRESETS["Punch"], p.eqBands, 0f); assertEquals(3, p.bass)
        p.own += "Mine" to FloatArray(10) { 2f }; p.rules = mapOf("com.spotify.music" to "Mine", "x" to "Deleted")
        Hub.ruleApp = "com.spotify.music"; assertEquals(2f, Sound.effective(p).first[0]); assertEquals(0, Sound.effective(p).second)
        Hub.ruleApp = "x"; assertArrayEquals(Sound.PRESETS["Punch"], Sound.effective(p).first, 0f)
        Hub.ruleApp = null; Hub.address = null
    }
    @Test fun equalizerSwitchesOnAndOff() {
        val app = RuntimeEnvironment.getApplication()
        val s = Sound(app); s.start(); Prefs(app).put("eqOn", true)
        s.setConnected(true); s.setConnected(false); s.stop()
    }
}
