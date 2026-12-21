package dev.jigar.buddeck

import org.junit.Assert.*
import org.junit.Test

private fun unhex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

/** Behaves like the earbuds: does its half of the handshake and stores settings. */
class FakeBuds(val chunk: Int = Int.MAX_VALUE) {
    lateinit var session: Session
    val config = mutableMapOf(7 to bytes(1), 0x2F to bytes(0), 2 to bytes(4, 8, 8, 1, 1, 1, 2, 2, 3, 3, 0, 0))
    val out = ArrayDeque<ByteArray>()
    val seen = ArrayList<Frame>()
    var ignore = 0
    var badResult = false
    private val parser = FrameParser()
    private val mine = ByteArray(16) { (it * 7).toByte() }

    fun receive(b: ByteArray) {
        if (ignore > 0) { ignore--; return }
        for (f in parser.feed(b)) {
            seen += f
            fun reply(d: ByteArray, status: Int = 0) = push(Frame(0x04, f.op, f.seq, d, status))
            when {
                f.op == 0x50 && f.isRequest -> reply(bytes(1) + Auth.answer(f.data.copyOfRange(1, 17)))
                f.op == 0x51 && f.isRequest -> { reply(bytes(1)); push(Frame(0xC0, 0x50, 9, bytes(1) + mine)) }
                f.op == 0x50 -> {
                    assertArrayEquals(Auth.answer(mine), f.data.copyOfRange(1, 17))
                    push(Frame(0xC0, 0x51, 10, bytes(1, if (badResult) 1 else 0)))
                }
                f.op == 0x02 -> reply(bytes(5, 1, 0x10, 0x51, 0x10, 0x51, 4, 7, 80, 0x80 or 75, 255))
                f.op == 0xF3 -> { val id = f.data[1].toInt() and 255; val v = config.getValue(id); reply(bytes(2 + v.size, 0, id) + v) }
                f.op == 0xF2 -> {
                    val id = f.data[2].toInt() and 255; val v = f.data.copyOfRange(3, f.data.size)
                    if (id == 2) { // FF leaves that side alone
                        val g = config.getValue(2)
                        for (i in g.indices step 3) if (g[i] == v[0]) for (k in 1..2) if (v[k] != (-1).toByte()) g[i + k] = v[k]
                    } else if (id != 9) config[id] = v
                    reply(ByteArray(0))
                }
            }
        }
    }
    fun push(f: Frame) = f.encode().toList().chunked(chunk).forEach { out.addLast(it.toByteArray()) }
    fun pump() { while (out.isNotEmpty()) session.feed(out.removeFirst()) }
}

class SessionTest {
    var clock = 0L
    private fun open(buds: FakeBuds = FakeBuds()): Session {
        val s = Session(buds::receive, { clock }, {})
        buds.session = s
        s.start(); buds.pump()
        return s
    }

    @Test fun cipherMatchesCapturedPairs() {
        mapOf("9762e8a1836d32cc4b7b8605c553545f" to "f7fe2d0211bab715efe4c33ac740574d",
            "9ddc4d55a9f74b1c2df9d11a2762b281" to "ac0512878403a24c87d1b6cb974061c9",
            "a979ae189a0c36bf973de72297ed1595" to "7b09a3799fa3005472c2673c9c45e82b",
            "57990d37d3dad961ee7e6a092ba4f2ef" to "6b21b2bdd693d3147ee9e6f41e46eb87",
            "60c881a805416aeeaa3a1e079d879568" to "787748b987ecf34ab33464eaa78f44ba",
        ).forEach { (c, a) -> assertEquals(unhex(a).hex(), Auth.answer(unhex(c)).hex()) }
    }

    @Test fun framesMatchDocumentedBytes() {
        val buds = FakeBuds(); val s = open(buds); buds.seen.clear()
        s.setLowLatency(true); buds.pump()
        val f = buds.seen.first()
        assertEquals("FE DC BA C4 F2 00 05 %02X 03 00 2F 01 EF".format(f.seq), f.encode().hex())
    }

    @Test fun connectsAndReadsEverything() {
        val s = open().state
        assertEquals(Phase.READY, s.phase)
        assertEquals(Battery(80, false), s.left); assertEquals(Battery(75, true), s.right); assertNull(s.case)
        assertEquals("1.0.5.1", s.firmware); assertEquals(1, s.eq); assertEquals(false, s.lowLatency)
        assertEquals(2 to 3, s.gestures[2])
    }

    @Test fun survivesOneByteChunks() = assertEquals(Phase.READY, open(FakeBuds(1)).state.phase)

    @Test fun settingsAreReadBack() {
        val buds = FakeBuds(); val s = open(buds)
        s.setEq(5); s.setLowLatency(true); s.setGesture(1, 4, null); buds.pump()
        assertEquals(5, s.state.eq); assertEquals(true, s.state.lowLatency); assertEquals(4 to 1, s.state.gestures[1])
    }

    @Test fun oneBudModeAndBack() {
        val buds = FakeBuds(); val s = open(buds); val old = s.state.gestures
        assertFalse(Buds.isOneBud(old)); assertFalse(Buds.isOneBud(emptyMap()))
        Buds.ONE_BUD.forEach { (id, a) -> s.setGesture(id, a, a) }; buds.pump()
        assertTrue(Buds.isOneBud(s.state.gestures))
        Buds.loadTaps(Buds.saveTaps(old)).forEach { (id, v) -> s.setGesture(id, v.first, v.second) }; buds.pump()
        assertEquals(old, s.state.gestures); assertTrue(Buds.loadTaps(null).isEmpty())
    }
    @Test fun lostMessageIsResent() {
        val buds = FakeBuds(); val s = open(buds)
        buds.ignore = 1
        s.setEq(6); buds.pump(); assertEquals(1, s.state.eq)
        clock += 3000; s.tick(); buds.pump()
        assertEquals(6, s.state.eq)
    }

    @Test fun deadCommandDoesNotBlockTheNext() {
        val buds = FakeBuds(); val s = open(buds)
        buds.ignore = 3
        s.setEq(6)
        repeat(3) { clock += 3000; s.tick() }
        assertNotNull(s.state.message)
        buds.pump(); s.setLowLatency(true); buds.pump()
        assertEquals(true, s.state.lowLatency); assertNull(s.state.message)
    }

    @Test fun statusEventsAreAcknowledged() {
        val buds = FakeBuds(); val s = open(buds); buds.seen.clear()
        buds.push(Frame(0xC7, 0x0E, 77, bytes(4, 0, 50, 51, 0x80 or 90))); buds.pump()
        assertEquals(Battery(50, false), s.state.left); assertEquals(Battery(90, true), s.state.case)
        assertEquals(77, buds.seen.single().seq); assertFalse(buds.seen.single().isRequest)
    }

    @Test fun garbageAndOversizeAreSkipped() {
        val good = Frame(0xC7, 0x0E, 1, bytes(1, 2)).encode()
        assertEquals(1, FrameParser().feed(bytes(1, 2, 0xFE, 0xDC, 0xBA, 0, 0, 0xFF, 0xFF) + good).size)
        assertEquals(1, FrameParser().feed(good.copyOf().also { it[it.size - 1] = 0 } + good).size)
    }

    @Test(expected = Session.Failed::class) fun rejectionFails() { open(FakeBuds().apply { badResult = true }) }
    @Test(expected = Session.Failed::class) fun silenceTimesOut() {
        val s = open(FakeBuds().apply { ignore = 99 }); repeat(20) { clock += 2600; s.tick() }
    }
}
