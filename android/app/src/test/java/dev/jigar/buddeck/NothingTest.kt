package dev.jigar.buddeck

import org.junit.Assert.*
import org.junit.Test

/** Behaves like a CMF Buds Neo, answering the way BudsLink's notes describe. */
class FakeNothing(val id: Int? = 0xB193) {
    val out = ArrayDeque<ByteArray>()
    val seen = ArrayList<Pair<Int, List<Int>>>()
    var noise = 5; var bass = listOf(1, 2); var latency = 2
    private val p = NothingParser()
    private fun reply(type: Int, seq: Int, vararg d: Int) = out.addLast(Nothing.encode(type, seq, bytes(*d)))
    fun receive(b: ByteArray) {
        for (f in p.feed(b)) {
            val d = f.data.map { it.toInt() and 255 }
            seen += f.type to d
            when (f.type) {
                Nothing.MODEL_GET -> id?.let { reply(Nothing.MODEL_RET, f.seq, it and 255, it shr 8) }
                Nothing.BATTERY_GET -> reply(Nothing.BATTERY_RET, f.seq, 3, 2, 70, 3, 0x80 or 75, 4, 50)
                Nothing.NOISE_GET -> reply(Nothing.NOISE_RET, f.seq, 1, noise)
                Nothing.NOISE_SET -> { noise = d[1]; reply(0x700F, f.seq); reply(Nothing.NOISE_EVT, 0, 1, noise) }
                Nothing.BASS_GET -> reply(Nothing.BASS_RET, f.seq, *bass.toIntArray())
                Nothing.LATENCY_GET -> reply(Nothing.LATENCY_RET, f.seq, if (latency == 1) 1 else 0)
                Nothing.GESTURE_GET -> reply(Nothing.GESTURE_RET, f.seq, 2, 2, 1, 2, 2, 3, 1, 2, 9)
                Nothing.FIRMWARE_GET -> out.addLast(Nothing.encode(Nothing.FIRMWARE_RET, f.seq, "1.0.1.38".toByteArray()))
                else -> reply(0x7000 or (f.type and 0xFFF), f.seq)
            }
        }
    }
}

class NothingTest {
    private var t = 0L
    private fun rig(fake: FakeNothing, name: String? = "Jigar's CMF Buds Neo"): NothingSession {
        val s = NothingSession(fake::receive, { t }, {}, {}, name)
        s.start()
        run(s, fake)
        return s
    }
    private fun run(s: NothingSession, fake: FakeNothing) {
        repeat(200) { while (fake.out.isNotEmpty()) s.feed(fake.out.removeFirst()); t += 100; s.tick() }
    }

    @Test fun crcIsModbus() = assertEquals(0x4B37, Nothing.crc("123456789".toByteArray()))

    @Test fun allModelsLoad() {
        assertEquals(22, Nothing.models.size)
        assertEquals("B193", Nothing.byName("Jigar's CMF Buds Neo")?.id)
        assertTrue(Nothing.isNothing("Nothing Ear (a)"))
        assertEquals(Model.NOTHING, Model.of("CMF Buds Neo"))
        assertEquals(Model.OTHER, Model.of("Galaxy Buds2 Pro"))
    }

    @Test fun messageRoundTrip() {
        val f = NothingParser().feed(Nothing.encode(0xC007, 9, bytes(1, 2)) + Nothing.encode(0x4007, 10, bytes()))
        assertEquals(listOf(0xC007, 0x4007), f.map { it.type })
        assertEquals(9, f[0].seq)
        assertEquals(listOf(1, 2), f[0].data.map { it.toInt() })
    }

    @Test fun readsEverythingFromCmfBudsNeo() {
        val fake = FakeNothing()
        val s = rig(fake).state
        assertEquals(Phase.READY, s.phase)
        assertEquals("CMF Buds Neo", s.nothing?.name)
        assertEquals(Battery(70, false), s.left)
        assertEquals(Battery(75, true), s.right)
        assertEquals(Battery(50, false), s.case)
        assertEquals(Noise.OFF, s.noise)
        assertEquals(1, s.values["bass"]); assertEquals(1, s.values["bassLevel"])
        assertEquals(false, s.lowLatency)
        assertEquals("1.0.1.38", s.firmware)
        assertEquals(2, s.values["g:2:1:2"]); assertEquals(9, s.values["g:3:1:2"])
    }

    @Test fun changesNoiseAndHearsItBack() {
        val fake = FakeNothing()
        val s = rig(fake)
        s.set("noise", 3) // low noise cancellation
        run(s, fake)
        assertEquals(listOf(1, 3, 0), fake.seen.last { it.first == Nothing.NOISE_SET }.second)
        assertEquals(Noise.ANC, s.state.noise); assertEquals(3, s.state.values["noise"])
        s.setNoise(Noise.AMBIENT)
        run(s, fake)
        assertEquals(Noise.AMBIENT, s.state.noise); assertEquals(7, fake.noise)
    }

    @Test fun sendsTheRightSettings() {
        val fake = FakeNothing()
        val s = rig(fake)
        s.setEq(1); s.set("bassLevel", 4); s.setLowLatency(true); s.set("g:2:1:2", 9); s.find(1, true)
        run(s, fake)
        fun last(type: Int) = fake.seen.last { it.first == type }.second
        assertEquals(listOf(1, 0), last(Nothing.MODE_SET)) // the Neo uses the listening-mode command for presets
        assertEquals(listOf(1, 8), last(Nothing.BASS_SET))
        assertEquals(listOf(1, 0), last(Nothing.LATENCY_SET))
        assertEquals(listOf(1, 2, 1, 2, 9), last(Nothing.GESTURE_SET))
        assertEquals(listOf(2, 1), last(Nothing.RING_SET))
        assertEquals(1, s.state.eq)
    }

    @Test fun findsTheModelByNameWhenItDoesNotSay() {
        val s = rig(FakeNothing(id = null))
        assertEquals("B193", s.state.nothing?.id)
        assertEquals(Nothing.UNTESTED, s.state.message)
    }

    @Test fun unknownModelStillGetsSharedControls() {
        val s = rig(FakeNothing(id = 0xB999), name = "Nothing Ear (9)")
        assertEquals(Phase.READY, s.state.phase)
        assertSame(Nothing.generic, s.state.nothing)
        assertNotNull(s.state.message)
        assertEquals(Battery(70, false), s.state.left)
    }
}
