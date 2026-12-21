package dev.jigar.buddeck

import org.junit.Assert.*
import org.junit.Test

/** Behaves like a Tune 770NC, following the documented replies. */
class FakeJbl(val talkCode: Int = 0x0B, val chunk: Int = Int.MAX_VALUE, val size: Int? = null, val stuck: Boolean = false) {
    var next: Int? = null
    val cfg = mutableMapOf(6 to listOf(2, 0), 7 to listOf(0), 9 to listOf(0), 1 to listOf(1, 0, 8, 7)); var limit = 0; var extras = true
    lateinit var s: JblSession
    var mode = 1; var latency = 150; var silent = false
    val out = ArrayDeque<ByteArray>(); val seen = ArrayList<String>()
    private val p = RaceParser()
    fun push(type: Int, cmd: Int, vararg d: Int) = Race(type, cmd, bytes(*d)).encode().toList().chunked(chunk).forEach { out.addLast(it.toByteArray()) }
    fun receive(b: ByteArray) {
        if (silent) return
        for (f in p.feed(b)) {
            seen += f.encode().hex()
            val d = f.data.map { it.toInt() and 255 }
            when (f.cmd) {
                0x0901 -> push(0x5B, f.cmd, 5, 0, 0, mode)
                0x0CD6 -> { push(0x5B, f.cmd, 0); push(0x5D, f.cmd, 0, 0, 50) }
                0x0E06 -> {
                    if (stuck) Unit else if (d[1] == 0x0B) next = 0 else if ((size == null || d.size == size) && d[2] in listOf(1, 0x0A, talkCode)) next = d[2]
                    push(0x5B, f.cmd, 0)
                }
                0x2C83 -> if (extras) push(0x5B, f.cmd, *(listOf(0, d[0], 0) + cfg.getValue(d[0])).toIntArray())
                0x2C82 -> { cfg[d[0]] = d.drop(2); push(0x5B, f.cmd, 0, d[0], 0) }
                0x0014 -> if (extras) push(0x5B, f.cmd, 0, limit)
                0x0015 -> { limit = d[0]; push(0x5B, f.cmd, 0, limit) }
                0x1101 -> if (d[0] == 0xA8) { latency = d[6]; push(0x5B, f.cmd, 0) } else push(0x5B, f.cmd, 0, 0xA9, 0, 0, 1, 53, 0, latency, 0, 0, 0, 250, 0, 0, 0)
            }
        }
    }
    fun pump() { while (out.isNotEmpty()) s.feed(out.removeFirst()) }
}

class JblTest {
    var clock = 0L
    private fun open(j: FakeJbl = FakeJbl()): JblSession {
        j.s = JblSession(j::receive, { clock }, {}); j.s.start(); j.pump(); return j.s
    }
    /** Half a second passes at a time; the headphones switch a little after the command. */
    private fun JblSession.settle(j: FakeJbl) = repeat(12) { j.pump(); clock += 400; j.next?.let { j.mode = it; j.next = null }; tick(); j.pump() }
    @Test fun readsModeBatteryAndLatency() {
        val s = open(FakeJbl(chunk = 1)).state
        assertEquals(Phase.READY, s.phase); assertEquals(Noise.ANC, s.noise); assertEquals(Battery(50, false), s.left); assertEquals(false, s.lowLatency); assertEquals(Model.JBL, s.model)
    }
    @Test fun bytesMatchTheNotes() {
        val j = FakeJbl(); val s = open(j); j.seen.clear()
        s.setNoise(Noise.ANC); s.settle(j); assertEquals("05 5A 06 00 06 0E 00 0A 01 00", j.seen.first())
        j.seen.clear(); s.setNoise(Noise.OFF); j.pump(); assertEquals("05 5A 04 00 06 0E 00 0B", j.seen.first())
    }
    @Test fun everyModeWorks() { val j = FakeJbl(); val s = open(j); for (n in Noise.entries) { s.setNoise(n); s.settle(j); assertEquals(n, s.state.noise); assertNull(s.state.message) } }
    @Test fun olderFirmwareTalkThru() { val j = FakeJbl(talkCode = 9); val s = open(j); s.setNoise(Noise.TALK); s.settle(j); assertEquals(Noise.TALK, s.state.noise) }
    @Test fun eitherCommandFormatWorks() {
        for (size in listOf(3, 4)) { val j = FakeJbl(size = size); val s = open(j)
            for (n in listOf(Noise.OFF, Noise.ANC, Noise.AMBIENT, Noise.TALK, Noise.ANC)) { s.setNoise(n); s.settle(j); assertEquals(n, s.state.noise) } }
    }
    @Test fun saysSoWhenItWillNotSwitch() { val j = FakeJbl(stuck = true); val s = open(j); s.setNoise(Noise.AMBIENT); s.settle(j); assertEquals("The headphones stayed on Noise cancelling (reply 00).", s.state.message) }
    @Test fun lastTapWins() { val j = FakeJbl(); val s = open(j); s.setNoise(Noise.AMBIENT); s.setNoise(Noise.OFF); s.settle(j); assertEquals(Noise.OFF, s.state.noise) }
    @Test fun extrasReadAndWrite() {
        val j = FakeJbl(); val s = open(j)
        assertEquals(mapOf(Extra.VOICE to 0, Extra.LIMIT to 0, Extra.AUTO_OFF to 30, Extra.PROMPTS to 1), s.state.extras)
        s.setExtra(Extra.VOICE, 3); s.setExtra(Extra.LIMIT, 1); s.setExtra(Extra.AUTO_OFF, 120); s.setExtra(Extra.PROMPTS, 0); j.pump()
        assertEquals(mapOf(Extra.VOICE to 3, Extra.LIMIT to 1, Extra.AUTO_OFF to 120, Extra.PROMPTS to 0), s.state.extras)
        s.setExtra(Extra.AUTO_OFF, 0); s.setExtra(Extra.VOICE, 0); j.pump(); assertEquals(0, s.state.extras[Extra.AUTO_OFF]); assertEquals(0, s.state.extras[Extra.VOICE])
    }
    @Test fun missingExtrasDoNotBlock() {
        val j = FakeJbl().apply { extras = false }; val s = open(j)
        repeat(8) { clock += 2600; s.tick(); j.pump() }
        assertTrue(s.state.extras.isEmpty()); assertEquals(Phase.READY, s.state.phase)
        s.setNoise(Noise.OFF); s.settle(j); assertEquals(Noise.OFF, s.state.noise)
    }
    @Test fun lowLatencyBothWays() { val j = FakeJbl(); val s = open(j); s.setLowLatency(true); j.pump(); assertEquals(true, s.state.lowLatency); s.setLowLatency(false); j.pump(); assertEquals(false, s.state.lowLatency) }
    @Test fun earcupButtonIsNoticed() { val j = FakeJbl(); val s = open(j); j.push(0x5C, 0x0901, 5, 0, 0, 0x0A); j.pump(); assertEquals(Noise.AMBIENT, s.state.noise) }
    @Test(expected = Session.Failed::class) fun silenceFails() { val s = open(FakeJbl().apply { silent = true }); repeat(5) { clock += 3000; s.tick() } }
    @Test fun batteryIsPolled() { val j = FakeJbl(); val s = open(j); j.seen.clear(); clock += 121_000; s.tick(); assertEquals("05 5A 03 00 D6 0C 00", j.seen.single()) }

    @Test fun modelsAreRecognised() {
        assertEquals(Model.BUDS, Model.of("Redmi Buds 6 Play")); assertEquals(Model.JBL, Model.of("JBL TUNE770NC")); assertEquals(Model.JBL, Model.of("JBL Tune 770NC"))
        for (n in listOf("JBL LIVE770NC", "Redmi Buds 6 Pro", "WH-1000XM5", null)) assertEquals(Model.OTHER, Model.of(n))
    }
    @Test fun sharedEqRoundTrips() {
        val g = Sound.PRESETS["Punch"]!!
        val (n, b) = EqShare.read(EqShare.write("My|EQ", g))!!
        assertEquals("My EQ", n); assertArrayEquals(g, b, 0f)
        for (bad in listOf("", "hello", "buddeck-eq|x|1,2", "buddeck-eq|x|99,0,0,0,0,0,0,0,0,0", "buddeck-eq||0,0,0,0,0,0,0,0,0,0")) assertNull(EqShare.read(bad))
    }
}
