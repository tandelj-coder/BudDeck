package dev.jigar.buddeck

import java.security.SecureRandom

/** One message on the wire: FE DC BA | flags | opcode | length(2) | [status] | seq | data | EF */
class Frame(val flags: Int, val op: Int, val seq: Int, val data: ByteArray, val status: Int = 0) {
    val isRequest get() = flags and 0x80 != 0
    val wantsReply get() = isRequest && flags and 0x40 != 0

    fun encode(): ByteArray {
        val head = if (isRequest) byteArrayOf(seq.toByte()) else byteArrayOf(status.toByte(), seq.toByte())
        val body = head + data
        return bytes(0xFE, 0xDC, 0xBA, flags, op, body.size shr 8, body.size and 255) + body + bytes(0xEF)
    }

    override fun toString() = "%s op=%02X %s".format(if (isRequest) "event" else "reply", op, data.hex())
}

fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
fun ByteArray.hex() = joinToString(" ") { "%02X".format(it) }
private fun ByteArray.u(i: Int) = this[i].toInt() and 255

/** Bluetooth delivers arbitrary chunks, so frames are cut out of a running buffer. */
class FrameParser {
    private var buf = ByteArray(0)

    fun feed(chunk: ByteArray): List<Frame> {
        buf += chunk
        val out = ArrayList<Frame>()
        while (true) {
            var s = 0
            while (s + 2 < buf.size && !(buf.u(s) == 0xFE && buf.u(s + 1) == 0xDC && buf.u(s + 2) == 0xBA)) s++
            if (s > 0) buf = buf.copyOfRange(s, buf.size)
            if (buf.size < 7) return out
            val len = (buf.u(5) shl 8) or buf.u(6)
            val total = 8 + len
            if (len > MAX_BODY) { buf = buf.copyOfRange(3, buf.size); continue }
            if (buf.size < total) return out
            val head = if (buf.u(3) and 0x80 != 0) 1 else 2
            if (buf.u(total - 1) != 0xEF || len < head) { buf = buf.copyOfRange(3, buf.size); continue }
            out += Frame(buf.u(3), buf.u(4), buf.u(6 + head), buf.copyOfRange(7 + head, total - 1), if (head == 2) buf.u(7) else 0)
            buf = buf.copyOfRange(total, buf.size)
        }
    }

    private companion object { const val MAX_BODY = 2048 }
}

data class Battery(val percent: Int, val charging: Boolean)

enum class Phase { OFF, CONNECTING, READY }

/** Which headphones these are. Only the exact models with known controls are ever sent commands. */
enum class Model {
    BUDS, JBL, NOTHING, OTHER;
    companion object {
        fun of(name: String?): Model {
            val n = name.orEmpty().lowercase().filter { it.isLetterOrDigit() }
            return if ("buds6play" in n) BUDS else if ("tune770nc" in n) JBL else if (Nothing.isNothing(name)) NOTHING else OTHER
        }
    }
}

enum class Noise(val label: String) { ANC("Noise cancelling"), AMBIENT("Ambient"), TALK("TalkThru"), OFF("Off") }

/** JBL settings, each kept as a number. Missing from the state means the headphones did not report it. */
enum class Extra {
    /** Hear your own voice in calls: 0 off, 1 low, 2 mid, 3 high. */ VOICE,
    /** Volume limit: 0 or 1. */ LIMIT,
    /** Minutes without use before switching off, 0 for never. */ AUTO_OFF,
    /** 1 for spoken prompts, 0 for tones. */ PROMPTS,
}

/** What the app can ask of a connected pair. Each model answers only what it supports. */
interface Remote {
    val state: BudsState
    fun start()
    fun tick()
    fun feed(chunk: ByteArray)
    fun setLowLatency(on: Boolean)
    fun setEq(id: Int) {}
    fun setGesture(id: Int, left: Int?, right: Int?) {}
    fun find(target: Int, on: Boolean) {}
    fun setNoise(n: Noise) {}
    fun setExtra(e: Extra, value: Int) {}
    fun powerOff() {}
    /** Brand settings kept by name in [BudsState.values], such as "bass" or a gesture key. */
    fun set(key: String, value: Int) {}
}

data class BudsState(
    val phase: Phase = Phase.OFF,
    val name: String? = null,
    val left: Battery? = null,
    val right: Battery? = null,
    val case: Battery? = null,
    val firmware: String? = null,
    val eq: Int? = null,
    val lowLatency: Boolean? = null,
    val gestures: Map<Int, Pair<Int, Int>> = emptyMap(),
    val message: String? = null,
    val model: Model = Model.BUDS,
    val noise: Noise? = null,
    val extras: Map<Extra, Int> = emptyMap(),
    /** Nothing and CMF: which model, and its settings by name. */
    val nothing: NothingModel? = null,
    val values: Map<String, Int> = emptyMap(),
)

object Buds {
    /** Presets the Buds 6 Play firmware lists, id to label. */
    val EQ = linkedMapOf(0 to "Balanced", 5 to "Bass", 1 to "Voice", 6 to "Treble", 7 to "Volume")

    class Gesture(val id: Int, val label: String, val actions: List<Int>)
    val GESTURES = listOf(
        Gesture(4, "Single tap", listOf(1, 3, 2, 4, 5, 9, 8)),
        Gesture(1, "Double tap", listOf(1, 3, 2, 4, 5, 8)),
        Gesture(2, "Triple tap", listOf(1, 3, 2, 4, 5, 8)),
        Gesture(3, "Press and hold", listOf(0, 9, 8)),
    )
    /** The same taps on both sides, so either bud can do everything: play, next, previous, assistant. */
    val ONE_BUD = mapOf(4 to 1, 1 to 3, 2 to 2, 3 to 0)
    fun isOneBud(g: Map<Int, Pair<Int, Int>>) = ONE_BUD.keys.any { it in g } && ONE_BUD.all { (id, a) -> g[id]?.let { it == a to a } ?: true }
    /** Taps as text, to keep the old ones while one-bud mode is on. */
    fun saveTaps(g: Map<Int, Pair<Int, Int>>) = g.entries.joinToString(";") { "${it.key},${it.value.first},${it.value.second}" }
    fun loadTaps(s: String?): Map<Int, Pair<Int, Int>> = s.orEmpty().split(";").mapNotNull { r ->
        r.split(",").mapNotNull { it.toIntOrNull() }.takeIf { it.size == 3 }?.let { it[0] to (it[1] to it[2]) } }.toMap()

    private val ACTIONS = mapOf(0 to "Voice assistant", 1 to "Play / pause", 2 to "Previous track", 3 to "Next track",
        4 to "Volume up", 5 to "Volume down", 6 to "Noise control", 7 to "Low latency", 8 to "Nothing", 9 to "Take photo")
    fun action(id: Int?) = when (id) { null, 255 -> "Not set"; else -> ACTIONS[id] ?: "Action $id" }
}

/**
 * Everything said over one Bluetooth connection, with no Android code so it can be tested.
 * Commands go out one at a time, and each setting is read back before the UI shows it.
 */
class Session(
    private val send: (ByteArray) -> Unit,
    private val now: () -> Long,
    private val onState: (BudsState) -> Unit,
    private val onLog: (String) -> Unit = {},
) : Remote {
    class Failed(message: String) : Exception(message)
    private class Cmd(val op: Int, val data: ByteArray)
    private class Pending(val frame: ByteArray, val op: Int, val seq: Int, var sentAt: Long, var tries: Int, val auth: Boolean)
    private enum class Step { WAIT_ANSWER, WAIT_CHALLENGE, WAIT_RESULT, READY }

    private val parser = FrameParser()
    private val queue = ArrayDeque<Cmd>()
    private var pending: Pending? = null
    private var seq = 0
    private var step = Step.WAIT_ANSWER
    private var expected = ByteArray(0)
    private var startedAt = 0L
    override var state = BudsState(Phase.CONNECTING); private set

    private fun update(s: BudsState) { if (s != state) { state = s; onState(s) } }
    private fun nextSeq() = seq.also { seq = (seq + 1) and 255 }
    private fun transmit(op: Int, data: ByteArray, auth: Boolean = false) {
        val s = nextSeq()
        val f = Frame(REQUEST, op, s, data).encode()
        pending = Pending(f, op, s, now(), 1, auth)
        send(f)
    }

    @Synchronized override fun start() {
        startedAt = now()
        val challenge = ByteArray(16).also { SecureRandom().nextBytes(it) }
        expected = Auth.answer(challenge)
        transmit(OP_CHALLENGE, bytes(1) + challenge, auth = true)
    }

    @Synchronized override fun setEq(id: Int) { config(bytes(3, 0, CFG_EQ, id)); read(CFG_EQ) }
    @Synchronized override fun setLowLatency(on: Boolean) { config(bytes(3, 0, CFG_LATENCY, if (on) 1 else 0)); read(CFG_LATENCY) }
    @Synchronized override fun setGesture(id: Int, left: Int?, right: Int?) {
        config(bytes(5, 0, CFG_GESTURE, id, left ?: 255, right ?: 255)); read(CFG_GESTURE)
    }
    /** 1 = left, 2 = right, 3 = both. */
    @Synchronized override fun find(target: Int, on: Boolean) = config(bytes(4, 0, CFG_FIND, if (on) 1 else 0, target))
    @Synchronized fun refresh() { enqueue(OP_INFO, bytes(255, 255, 255, 255)); read(CFG_EQ); read(CFG_LATENCY); read(CFG_GESTURE) }

    private fun config(data: ByteArray) = enqueue(OP_SET, data)
    private fun read(id: Int) = enqueue(OP_GET, bytes(0, id))
    private fun enqueue(op: Int, data: ByteArray) { queue.addLast(Cmd(op, data)); pump() }
    private fun pump() {
        if (step != Step.READY || pending != null) return
        val c = queue.removeFirstOrNull() ?: return
        transmit(c.op, c.data)
    }

    /** Call a few times a second: resends lost messages and gives up on dead ones. */
    @Synchronized override fun tick() {
        if (step != Step.READY && now() - startedAt > 25_000) throw Failed("The buds did not finish the handshake")
        val p = pending ?: return
        if (now() - p.sentAt < 2_500) return
        if (p.tries < 3) { p.tries++; p.sentAt = now(); send(p.frame); return }
        if (p.auth) throw Failed("The buds did not answer")
        onLog("no reply to ${p.frame.hex()}")
        pending = null
        update(state.copy(message = "The buds did not reply to that. Try again."))
        pump()
    }

    @Synchronized override fun feed(chunk: ByteArray) = parser.feed(chunk).forEach(::handle)

    private fun handle(f: Frame) {
        if (f.op == OP_CHALLENGE || f.op == OP_CONFIRM) return handshake(f)
        if (step != Step.READY) return
        if (f.isRequest) {
            if (f.wantsReply) send(Frame(RESPONSE, f.op, f.seq, ByteArray(0)).encode())
            onLog(f.toString())
            when (f.op) { OP_STATUS -> readInfo(f.data, 0); OP_NOTIFY -> readConfig(f.data) }
            return
        }
        val p = pending ?: return
        if (p.op != f.op || p.seq != f.seq) return
        pending = null
        if (f.status != 0) update(state.copy(message = "The buds refused that setting (code ${f.status})."))
        else when (f.op) {
            OP_INFO -> readInfo(f.data, 7)
            OP_GET -> { update(state.copy(message = null)); readConfig(f.data) }
        }
        pump()
    }

    private fun handshake(f: Frame) {
        if (step == Step.READY) return
        val p = pending
        if (!f.isRequest) {
            if (p == null || p.op != f.op || p.seq != f.seq) return
            if (f.status != 0) throw Failed("The buds refused the handshake")
            pending = null
            if (f.op == OP_CHALLENGE) {
                if (f.data.size != 17 || !f.data.copyOfRange(1, 17).contentEquals(expected)) throw Failed("Unexpected handshake answer")
                step = Step.WAIT_CHALLENGE
                transmit(OP_CONFIRM, bytes(1, 0), auth = true)
            }
            return
        }
        if (f.op == OP_CHALLENGE) {
            if (step == Step.WAIT_ANSWER || f.data.size != 17) throw Failed("Handshake out of order")
            send(Frame(RESPONSE, OP_CHALLENGE, f.seq, bytes(1) + Auth.answer(f.data.copyOfRange(1, 17))).encode())
            step = Step.WAIT_RESULT
        } else {
            if (step != Step.WAIT_RESULT) throw Failed("Handshake out of order")
            send(Frame(RESPONSE, OP_CONFIRM, f.seq, bytes(1)).encode())
            if (f.data.size > 1 && f.data[1].toInt() != 0) throw Failed("The buds rejected this app")
            step = Step.READY
            pending = null
            update(state.copy(phase = Phase.READY))
            refresh()
        }
    }

    /** Records of [length][id][value], where length counts the id. */
    private fun readInfo(d: ByteArray, batteryId: Int) {
        var i = 0
        var s = state
        while (i + 1 < d.size) {
            val len = d.u(i)
            if (len < 1 || i + 1 + len > d.size) break
            val v = d.copyOfRange(i + 2, i + 1 + len)
            when {
                d.u(i + 1) == batteryId && v.isNotEmpty() -> s = s.copy(
                    left = battery(v, 0, s.left), right = battery(v, 1, s.right), case = battery(v, 2, s.case))
                batteryId == 7 && d.u(i + 1) == 1 && v.size >= 2 ->
                    s = s.copy(firmware = "${v.u(0) shr 4}.${v.u(0) and 15}.${v.u(1) shr 4}.${v.u(1) and 15}")
            }
            i += 1 + len
        }
        update(s)
    }

    private fun battery(v: ByteArray, i: Int, old: Battery?): Battery? {
        if (i >= v.size) return old
        val pct = v.u(i) and 127
        return if (v.u(i) == 255 || pct > 100) null else Battery(pct, v.u(i) and 128 != 0)
    }

    /** Records of [length][id high][id low][value], where length counts the id. */
    private fun readConfig(d: ByteArray) {
        var i = 0
        var s = state
        while (i + 2 < d.size) {
            val len = d.u(i)
            if (len < 2 || i + 1 + len > d.size) break
            val v = d.copyOfRange(i + 3, i + 1 + len)
            when ((d.u(i + 1) shl 8) or d.u(i + 2)) {
                CFG_EQ -> if (v.size == 1) s = s.copy(eq = v.u(0))
                CFG_LATENCY -> if (v.size == 1) s = s.copy(lowLatency = v.u(0) == 1)
                CFG_GESTURE -> if (v.size % 3 == 0) s = s.copy(gestures = s.gestures +
                    (v.indices step 3).associate { v.u(it) to (v.u(it + 1) to v.u(it + 2)) })
            }
            i += 1 + len
        }
        update(s)
    }

    companion object {
        const val REQUEST = 0xC4; const val RESPONSE = 0x04
        const val OP_INFO = 0x02; const val OP_STATUS = 0x0E
        const val OP_CHALLENGE = 0x50; const val OP_CONFIRM = 0x51
        const val OP_SET = 0xF2; const val OP_GET = 0xF3; const val OP_NOTIFY = 0xF4
        const val CFG_GESTURE = 0x02; const val CFG_EQ = 0x07; const val CFG_FIND = 0x09; const val CFG_LATENCY = 0x2F
    }
}
