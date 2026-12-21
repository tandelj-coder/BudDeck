package dev.jigar.buddeck

/** One message to or from the JBL: 05 | type | length(2) | command(2) | data, numbers little-endian. */
class Race(val type: Int, val cmd: Int, val data: ByteArray) {
    fun encode() = bytes(5, type, (data.size + 2) and 255, (data.size + 2) shr 8, cmd and 255, cmd shr 8) + data
    override fun toString() = "JBL %02X %04X %s".format(type, cmd, data.hex())
}

class RaceParser {
    private var buf = ByteArray(0)
    private fun u(i: Int) = buf[i].toInt() and 255

    fun feed(chunk: ByteArray): List<Race> {
        buf += chunk
        val out = ArrayList<Race>()
        while (true) {
            var s = 0
            while (s + 1 < buf.size && !(u(s) == 5 && u(s + 1) in 0x5A..0x5D)) s++
            if (s > 0) buf = buf.copyOfRange(s, buf.size)
            if (buf.size < 6) return out
            val len = u(2) or (u(3) shl 8)
            if (len < 2 || len > 2048) { buf = buf.copyOfRange(1, buf.size); continue }
            if (buf.size < 4 + len) return out
            out += Race(u(1), u(4) or (u(5) shl 8), buf.copyOfRange(6, 4 + len))
            buf = buf.copyOfRange(4 + len, buf.size)
        }
    }
}

/**
 * JBL Tune 770NC. There is no handshake: the first valid answer means it is ready.
 * Command numbers come from the JBL-Headphones-Linux protocol notes (MIT). See THIRD_PARTY.md.
 */
class JblSession(
    private val send: (ByteArray) -> Unit,
    private val now: () -> Long,
    private val onState: (BudsState) -> Unit,
    private val onLog: (String) -> Unit = {},
) : Remote {
    private class Cmd(val id: Int, val data: ByteArray, val limit: Int = 3, var sentAt: Long = 0, var tries: Int = 0)

    private val parser = RaceParser()
    private val queue = ArrayDeque<Cmd>()
    private var pending: Cmd? = null
    private var polledAt = 0L
    private var wanted: Noise? = null
    private var tries = emptyList<ByteArray>()
    private var checkAt = 0L
    private var lastReply = "none"
    private var voiceOn: Int? = null
    private var voiceLevel: Int? = null
    override var state = BudsState(Phase.CONNECTING, model = Model.JBL); private set

    private fun update(s: BudsState) { if (s != state) { state = s; onState(s) } }
    private fun ask(id: Int, vararg data: Int) { queue.addLast(Cmd(id, bytes(*data))); pump() }
    private fun pump() {
        if (pending != null) return
        val c = queue.removeFirstOrNull() ?: return
        pending = c
        transmit(c)
    }
    private fun transmit(c: Cmd) { c.sentAt = now(); c.tries++; send(Race(0x5A, c.id, c.data).encode()) }

    @Synchronized override fun start() { readNoise(); readBattery(); readLatency(); Extra.entries.forEach(::readExtra) }
    private fun readNoise() = ask(NOISE_GET, 5, 0)
    private fun readBattery() { polledAt = now(); ask(BATTERY, 0) }
    private fun readLatency() = ask(MEDIA, 0xA9, 0)

    /** Extras are asked for once, so an older firmware that ignores them does not hold up the rest. */
    private fun once(id: Int, vararg data: Int) { queue.addLast(Cmd(id, bytes(*data), limit = 1)); pump() }
    private fun readExtra(e: Extra) = when (e) {
        Extra.VOICE -> { once(CFG_GET, 6, 0); once(CFG_GET, 7, 0) }
        Extra.LIMIT -> once(LIMIT_GET)
        Extra.AUTO_OFF -> once(CFG_GET, 1, 0)
        Extra.PROMPTS -> once(CFG_GET, 9, 0)
    }
    @Synchronized override fun setExtra(e: Extra, value: Int) {
        when (e) {
            Extra.VOICE -> { if (value > 0) once(CFG_SET, 6, 0, value, 0); once(CFG_SET, 7, 0, if (value > 0) 1 else 0) }
            Extra.LIMIT -> once(LIMIT_SET, value)
            Extra.AUTO_OFF -> { val s = if (value > 0) value * 60 else 1800; once(CFG_SET, 1, 0, if (value > 0) 1 else 0, 0, s and 255, s shr 8) }
            Extra.PROMPTS -> once(CFG_SET, 9, 0, if (value == 1) 0 else 255)
        }
        readExtra(e)
    }
    @Synchronized override fun powerOff() = once(MEDIA, 0x18, 0)

    @Synchronized override fun setNoise(n: Noise) { wanted = n; tries = commands(n); tryNoise() }
    /** Firmware versions differ in what they accept, so there is more than one way to ask. */
    private fun commands(n: Noise) = when (n) {
        Noise.OFF -> listOf(bytes(0, 0x0B), bytes(0, 0x0B))
        Noise.ANC -> listOf(bytes(0, 0x0A, 1, 0), bytes(0, 0x0A, 1))
        Noise.AMBIENT -> listOf(bytes(0, 0x0A, 0x0A, 4), bytes(0, 0x0A, 0x0A))
        Noise.TALK -> listOf(bytes(0, 0x0A, 0x09, 4), bytes(0, 0x0A, 0x0B, 4), bytes(0, 0x0A, 0x0B), bytes(0, 0x0A, 0x09))
    }
    private fun tryNoise() {
        val c = tries.firstOrNull() ?: return
        tries = tries.drop(1)
        lastReply = "none"
        queue.addLast(Cmd(NOISE_SET, c)); checkAt = now() + 600 // switching takes a moment
        pump()
    }
    /** Called with each mode the headphones report. */
    private fun checkNoise(asked: Boolean) {
        val w = wanted ?: return
        if (state.noise == w) { wanted = null; checkAt = 0 }
        else if (!asked) return
        else if (tries.isNotEmpty()) tryNoise()
        else { wanted = null; update(state.copy(message = "The headphones stayed on ${state.noise?.label ?: "their mode"} (reply $lastReply).")) }
    }
    /** JBL calls these Video mode and Audio mode. */
    @Synchronized override fun setLowLatency(on: Boolean) {
        if (on) ask(MEDIA, 0xA8, 0, 0xC5, 0, 0x2E, 0, 0x64, 0, 0, 0, 0xFA, 0, 0, 0)
        else ask(MEDIA, 0xA8, 0, 0, 1, 0x35, 0, 0x96, 0, 0, 0, 0xFA, 0, 0, 0)
        readLatency()
    }

    @Synchronized override fun tick() {
        if (checkAt != 0L && now() >= checkAt && pending?.id != NOISE_SET) { checkAt = 0; readNoise() }
        val c = pending
        if (c != null) {
            if (now() - c.sentAt < 2_500) return
            if (c.tries < c.limit) return transmit(c)
            if (state.phase != Phase.READY) throw Session.Failed("The headphones did not answer. Close the JBL Headphones app and try again.")
            onLog("no reply to ${Race(0x5A, c.id, c.data)}")
            pending = null
            // Not every firmware has every feature, so an unanswered read just stays unknown.
            pump()
        } else if (state.phase == Phase.READY && now() - polledAt > 120_000) readBattery()
    }

    @Synchronized override fun feed(chunk: ByteArray) = parser.feed(chunk).forEach(::handle)

    private fun handle(f: Race) {
        val d = f.data
        fun b(i: Int) = d[i].toInt() and 255
        var answered = f.type == 0x5B && f.cmd == pending?.id
        var s = state
        when (f.cmd) {
            // Also sent by itself when the button on the ear cup is pressed.
            NOISE_GET -> if (d.size >= 4 && b(0) == 5 && b(1) == 0) {
                if (b(2) == 0) s = s.copy(noise = when (b(3)) { 0 -> Noise.OFF; 1 -> Noise.ANC; 0x0A -> Noise.AMBIENT; 0x09, 0x0B -> Noise.TALK; else -> s.noise }, message = null)
            } else answered = false
            BATTERY -> if (d.size >= 3) {
                answered = pending?.id == BATTERY
                if (b(0) == 0 && b(2) <= 100) s = s.copy(left = Battery(b(2), false))
            } else answered = false // only an acknowledgement; the level follows
            MEDIA -> if (d.size >= 11 && b(0) == 0) s = s.copy(lowLatency = (b(7) or (b(8) shl 8)) <= 100)
            CFG_GET -> if (answered && d.size >= 4 && b(0) == 0) {
              when (b(1)) {
                6 -> voiceLevel = b(3).coerceIn(1, 3)
                7 -> voiceOn = b(3)
                1 -> if (d.size >= 7) s = s.with(Extra.AUTO_OFF, if (b(3) == 0) 0 else (b(5) or (b(6) shl 8)) / 60)
                9 -> s = s.with(Extra.PROMPTS, if (b(3) == 255) 0 else 1)
              }
              voiceOn?.let { on -> s = s.with(Extra.VOICE, if (on == 0) 0 else voiceLevel ?: 2) }
            }
            LIMIT_GET -> if (answered && d.size >= 2 && b(0) == 0) s = s.with(Extra.LIMIT, b(1))
            CFG_SET, LIMIT_SET -> Unit
            NOISE_SET -> if (answered) { lastReply = d.hex(); onLog(f.toString()) }
            else -> onLog(f.toString())
        }
        val first = answered && s.phase != Phase.READY
        update(if (first) s.copy(phase = Phase.READY) else s)
        val done = if (answered) pending else null
        if (answered) pending = null
        if (f.cmd == NOISE_GET) checkNoise(asked = done?.id == NOISE_GET && checkAt == 0L)
        pump()
    }

    private fun BudsState.with(e: Extra, v: Int) = copy(extras = extras + (e to v))

    private companion object {
        const val NOISE_GET = 0x0901; const val NOISE_SET = 0x0E06; const val BATTERY = 0x0CD6; const val MEDIA = 0x1101
        const val CFG_GET = 0x2C83; const val CFG_SET = 0x2C82; const val LIMIT_GET = 0x0014; const val LIMIT_SET = 0x0015
    }
}
