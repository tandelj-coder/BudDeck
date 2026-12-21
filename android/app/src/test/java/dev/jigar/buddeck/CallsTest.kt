package dev.jigar.buddeck

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.media.session.MediaSession
import android.os.Looper
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class) @Config(sdk = [34])
class CallsTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private lateinit var calls: Calls
    private fun intent(a: String) = PendingIntent.getBroadcast(app, 0, Intent(a), PendingIntent.FLAG_IMMUTABLE)
    private fun fired() = shadowOf(app).broadcastIntents.mapNotNull { it.action }.filter { it in listOf("yes", "no") }
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun ring() { AppCalls.set(AppCall("k", "Papa", intent("yes"), intent("no"))); idle() }
    private fun Calls.tap(s: Signal) = Calls::class.java.getDeclaredMethod("signal", Signal::class.java).apply { isAccessible = true }.invoke(this, s)

    @Before fun up() { AppCalls.current = null; calls = Calls(app); calls.start() }
    @After fun down() = calls.stop()

    @Test fun tapAnswersOnce() { calls.setConnected(true); ring(); calls.tap(Signal.PLAY); calls.tap(Signal.NEXT); assertEquals(listOf("yes"), fired()) }
    @Test fun nextTrackDeclines() { calls.setConnected(true); ring(); calls.tap(Signal.NEXT); assertEquals(listOf("no"), fired()) }
    @Test fun volumeDoesNothingByDefault() { calls.setConnected(true); ring(); calls.tap(Signal.VOLUME_UP); assertEquals(emptyList<String>(), fired()) }
    @Test fun autoAnswerWaits() {
        Prefs(app).put("autoAnswer", 5); calls.setConnected(true); ring()
        idle(4000); assertEquals(emptyList<String>(), fired()); idle(1500); assertEquals(listOf("yes"), fired())
    }
    @Test fun autoAnswerIsOffByDefault() { calls.setConnected(true); ring(); idle(60_000); assertEquals(emptyList<String>(), fired()) }
    @Test fun autoAnswerStopsWhenCallerHangsUp() {
        Prefs(app).put("autoAnswer", 5); calls.setConnected(true); ring()
        AppCalls.set(null); idle(); ring0(); idle(10_000); assertEquals(emptyList<String>(), fired())
    }
    private fun ring0() = assertFalse(calls.isRinging())
    @Test fun nothingHappensWithoutBuds() { Prefs(app).put("autoAnswer", 3); ring(); idle(10_000); assertFalse(calls.isRinging()); assertEquals(emptyList<String>(), fired()) }
    @Test fun autoAnswerCancelledWhenBudsDisconnect() { Prefs(app).put("autoAnswer", 5); calls.setConnected(true); ring(); calls.setConnected(false); idle(9000); assertEquals(emptyList<String>(), fired()) }

    @Test fun readsCallNotifications() {
        val who = Person.Builder().setName("Papa").build()
        fun n(s: Notification.CallStyle) = Notification.Builder(app, "x").setCategory(Notification.CATEGORY_CALL).setSmallIcon(android.R.drawable.ic_menu_call).setStyle(s).build()
        assertNotNull(AppCalls.read("a", n(Notification.CallStyle.forIncomingCall(who, intent("no"), intent("yes"))))!!.decline)
        assertNull(AppCalls.read("a", n(Notification.CallStyle.forOngoingCall(who, intent("no")))))
        val old = Notification.Builder(app, "x").setCategory(Notification.CATEGORY_CALL).setContentTitle("Papa")
            .addAction(Notification.Action.Builder(null, "Decline", intent("no")).build()).addAction(Notification.Action.Builder(null, "Answer", intent("yes")).build()).build()
        assertEquals("Papa", AppCalls.read("a", old)!!.title)
        assertNull(AppCalls.read("a", Notification.Builder(app, "x").addAction(Notification.Action.Builder(null, "Accept", intent("yes")).build()).build()))
    }

    @Test fun equalizerStaysInRange() {
        val g = Sound.gains(FloatArray(10) { 12f }, 10)
        assertTrue(g.all { it <= 18f }); assertEquals(-9f, Sound.headroom(g)); assertEquals(0f, Sound.headroom(FloatArray(10)), 0.001f)
        assertEquals(10f, Sound.gains(FloatArray(10), 10)[0]); assertEquals(0f, Sound.gains(FloatArray(10), 10)[5])
        assertTrue(Sound.PRESETS.values.all { it.size == Sound.FREQS.size })
    }
}
