package dev.jigar.buddeck

import org.json.JSONArray
import org.json.JSONObject

/*
 * Nothing and CMF earbuds and headphones.
 * Message: 55 60 01 | type(2, little-endian) | length(2) | seq | data | crc16(2).
 * Commands and the model list come from BudsLink (GPL-3.0), which credits ear-web and earctl.
 */

class NothingAction(val name: String, val codes: List<Int>) { val label get() = Nothing.label(name) }
class NothingSlot(val side: String, val device: Int, val button: Int, val gesture: String, val type: Int, val actions: List<NothingAction>) {
    val key get() = "g:$device:$button:$type"
    val label get() = Nothing.label(gesture)
}

class NothingModel(o: JSONObject) {
    val id: String = o.getString("id")
    val name: String = o.getString("name")
    val pattern = Regex(o.getString("pattern"), RegexOption.IGNORE_CASE)
    val single = o.optBoolean("single")
    val hasCase = o.optBoolean("hasCase")
    val eq = o.getJSONObject("eq").let { e -> e.keys().asSequence().associateWithTo(LinkedHashMap()) { e.getInt(it) } }
    val bass = o.optInt("bass")
    val listening = o.optBoolean("listening")
    val noiseOff: Int?
    val noiseClear: Int?
    val noiseLevels = LinkedHashMap<String, Int>()
    val latency = o.optBoolean("latency")
    val ring = o.optBoolean("ring")
    val ringLegacy = o.optBoolean("ringLegacy")
    val dual = o.optBoolean("dual")
    val spatial = o.optBoolean("spatial")
    val inEar = o.optBoolean("inEar")
    val slots: List<NothingSlot>
    val hasNoise get() = noiseLevels.isNotEmpty() || noiseClear != null

    init {
        val n = o.optJSONObject("noise")
        noiseOff = n?.let { if (it.isNull("off")) null else it.getInt("off") }
        noiseClear = n?.let { if (it.isNull("transparency")) null else it.getInt("transparency") }
        n?.optJSONObject("levels")?.let { l -> l.keys().forEach { noiseLevels[it] = l.getInt(it) } }
        val s = o.optJSONArray("slots") ?: JSONArray()
        slots = (0 until s.length()).map { i ->
            val x = s.getJSONObject(i)
            val a = x.getJSONArray("actions")
            NothingSlot(x.getString("side"), x.getInt("device"), x.getInt("button"), x.getString("gesture"), x.getInt("type"),
                (0 until a.length()).map { j -> a.getJSONObject(j).let { y -> NothingAction(y.getString("name"), y.getJSONArray("codes").let { c -> (0 until c.length()).map(c::getInt) }) } })
        }
    }
}

object Nothing {
    val models: List<NothingModel> by lazy { JSONArray(NOTHING_MODELS).let { a -> (0 until a.length()).map { NothingModel(a.getJSONObject(it)) } } }

    /** Used when the buds are Nothing or CMF but not in the list yet: the controls nearly every model shares. */
    val generic: NothingModel by lazy {
        NothingModel(JSONObject("""{"id":"?","name":"Nothing or CMF","pattern":"^$","eq":{},"bass":0,
            "noise":{"off":5,"transparency":7,"levels":{"on":4}},"latency":true,"ring":true,"slots":[]}"""))
    }

    /** No Nothing or CMF pair has been tried with BudDeck yet. */
    const val UNTESTED = "Connected. Nothing and CMF support is new and untested, so tell us if a control does nothing."

    fun isNothing(name: String?): Boolean {
        val n = name.orEmpty()
        return n.contains("nothing", true) || n.contains("cmf", true) || models.any { it.pattern.containsMatchIn(n) }
    }
    fun byId(id: String) = models.firstOrNull { it.id.equals(id, true) }
    fun byName(name: String?) = name?.let { n -> models.firstOrNull { it.pattern.containsMatchIn(n) } }

    private val LABELS = mapOf(
        "dirac" to "Dirac OPTEO", "pop" to "Pop", "rock" to "Rock", "electronic" to "Electronic", "enhance_vocals" to "Vocals",
        "classical" to "Classical", "custom" to "Custom", "balanced" to "Balanced", "more_bass" to "More bass",
        "more_treble" to "More treble", "voice" to "Voice", "advance" to "Advanced",
        "low" to "Low", "mid" to "Mid", "high" to "High", "adaptive" to "Adaptive", "on" to "On",
        "single" to "Tap", "double" to "Double tap", "triple" to "Triple tap", "hold" to "Hold", "action-hold" to "Press and hold",
        "double-action-hold" to "Double tap and hold", "pinch" to "Pinch", "double-pinch" to "Double pinch", "triple-pinch" to "Triple pinch",
        "pinch-hold" to "Pinch and hold", "double-pinch-hold" to "Double pinch and hold",
        "no-action" to "Nothing", "play-pause" to "Play or pause", "skip-back" to "Previous track", "skip-forward" to "Next track",
        "voice-assistant" to "Voice assistant", "volume-up" to "Volume up", "volume-down" to "Volume down",
        "noise-control" to "Noise control", "spatial-audio" to "Spatial audio", "ultra-bass" to "Bass boost",
    )
    fun label(key: String) = LABELS[key] ?: key.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }

    fun crc(data: ByteArray): Int {
        var c = 0xFFFF
        for (b in data) {
            c = c xor (b.toInt() and 255)
            repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xA001 else c ushr 1 }
        }
        return c and 0xFFFF
    }

    fun encode(type: Int, seq: Int, data: ByteArray): ByteArray {
        val head = bytes(0x55, 0x60, 0x01, type and 255, type shr 8, data.size, 0, seq) + data
        val c = crc(head)
        return head + bytes(c and 255, c shr 8)
    }

    // What the buds understand. Asks start with C, sets with F, replies with 4, 7 or E.
    const val MODEL_GET = 0xC01C; const val MODEL_RET = 0x401C
    const val PROTOCOL_GET = 0xC001; const val PROTOCOL_SET = 0xF001
    const val FIRMWARE_GET = 0xC042; const val FIRMWARE_RET = 0x4042
    const val TIME_SET = 0xF00A
    const val BATTERY_GET = 0xC007; const val BATTERY_RET = 0x4007; const val BATTERY_EVT = 0xE001
    const val GESTURE_GET = 0xC018; const val GESTURE_SET = 0xF003; const val GESTURE_RET = 0x4018
    const val NOISE_GET = 0xC01E; const val NOISE_SET = 0xF00F; const val NOISE_RET = 0x401E; const val NOISE_EVT = 0xE003
    const val EQ_GET = 0xC01F; const val EQ_SET = 0xF010; const val EQ_RET = 0x401F
    const val MODE_GET = 0xC050; const val MODE_SET = 0xF01D; const val MODE_RET = 0x4050
    const val BASS_GET = 0xC04E; const val BASS_SET = 0xF051; const val BASS_RET = 0x404E; const val BASS_EVT = 0x7051
    const val SPATIAL_GET = 0xC04F; const val SPATIAL_SET = 0xF052; const val SPATIAL_RET = 0x404F
    const val IN_EAR_GET = 0xC00E; const val IN_EAR_SET = 0xF004; const val IN_EAR_RET = 0x400E
    const val LATENCY_GET = 0xC041; const val LATENCY_SET = 0xF040; const val LATENCY_RET = 0x4041; const val LATENCY_EVT = 0x7040
    const val RING_SET = 0xF002
    const val DUAL_GET = 0xC027; const val DUAL_SET = 0xF01A; const val DUAL_RET = 0x4027; const val DUAL_EVT = 0xE006
}

class NothingFrame(val type: Int, val seq: Int, val data: ByteArray)

class NothingParser {
    private var buf = ByteArray(0)
    private fun u(i: Int) = buf[i].toInt() and 255

    fun feed(chunk: ByteArray): List<NothingFrame> {
        buf += chunk
        val out = ArrayList<NothingFrame>()
        while (true) {
            var s = 0
            while (s < buf.size && u(s) != 0x55) s++
            if (s > 0) buf = buf.copyOfRange(s, buf.size)
            if (buf.size < 8) return out
            val crc = (u(1) or (u(2) shl 8)) and 0x20 != 0
            val len = u(5) or (u(6) shl 8)
            val total = 8 + len + if (crc) 2 else 0
            if (len > 1024) { buf = buf.copyOfRange(1, buf.size); continue }
            if (buf.size < total) return out
            out += NothingFrame(u(3) or (u(4) shl 8), u(7), buf.copyOfRange(8, 8 + len))
            buf = buf.copyOfRange(total, buf.size)
        }
    }
}

class NothingSession(
    private val send: (ByteArray) -> Unit,
    private val now: () -> Long,
    private val onState: (BudsState) -> Unit,
    private val onLog: (String) -> Unit = {},
    private val deviceName: String? = null,
) : Remote {
    private class Cmd(val type: Int, val data: ByteArray, var seq: Int = 0, var sentAt: Long = 0)
    private val parser = NothingParser()
    private val queue = ArrayDeque<Cmd>()
    private var pending: Cmd? = null
    private var seq = 0
    private var startedAt = 0L
    private var polledAt = 0L
    override var state = BudsState(Phase.CONNECTING, model = Model.NOTHING); private set
    val model get() = state.nothing

    private fun update(s: BudsState) { if (s != state) { state = s; onState(s) } }
    private fun put(key: String, v: Int) = update(state.copy(values = state.values + (key to v)))
    private fun ask(type: Int, vararg data: Int) { queue.addLast(Cmd(type, bytes(*data))); pump() }
    private fun pump() {
        if (pending != null) return
        val c = queue.removeFirstOrNull() ?: return
        seq = if (seq >= 250) 1 else seq + 1
        c.seq = seq; c.sentAt = now(); pending = c
        send(Nothing.encode(c.type, c.seq, c.data))
    }

    @Synchronized override fun start() {
        startedAt = now()
        ask(Nothing.PROTOCOL_GET); ask(Nothing.PROTOCOL_SET); ask(Nothing.MODEL_GET)
    }

    @Synchronized override fun tick() {
        val t = now()
        pending?.let { if (t - it.sentAt > 600) { pending = null; pump() } }
        if (model == null && t - startedAt > 2500) {
            val m = Nothing.byName(deviceName)
            if (m != null) ready(m) else {
                onLog("nothing: model not in the list, using the shared controls")
                ready(Nothing.generic, "BudDeck doesn't know this exact model yet, so it shows the controls most Nothing and CMF buds share.")
            }
        }
        if (model != null && t - polledAt > 60_000) { polledAt = t; ask(Nothing.BATTERY_GET) }
    }

    private fun ready(m: NothingModel, note: String? = null) {
        if (model != null) return
        onLog("nothing: ${m.name} (${m.id})")
        update(state.copy(phase = Phase.READY, nothing = m, message = note ?: Nothing.UNTESTED))
        polledAt = now()
        ask(Nothing.BATTERY_GET); ask(Nothing.FIRMWARE_GET)
        val s = System.currentTimeMillis() / 1000
        ask(Nothing.TIME_SET, (s shr 24).toInt() and 255, (s shr 16).toInt() and 255, (s shr 8).toInt() and 255, s.toInt() and 255)
        if (m.eq.isNotEmpty()) { ask(Nothing.EQ_GET); ask(Nothing.MODE_GET) }
        if (m.hasNoise) ask(Nothing.NOISE_GET)
        if (m.bass > 0) ask(Nothing.BASS_GET)
        if (m.latency) ask(Nothing.LATENCY_GET)
        if (m.inEar) ask(Nothing.IN_EAR_GET)
        if (m.spatial) ask(Nothing.SPATIAL_GET)
        if (m.dual) ask(Nothing.DUAL_GET)
        if (m.slots.isNotEmpty()) ask(Nothing.GESTURE_GET)
    }

    @Synchronized override fun feed(chunk: ByteArray) {
        for (f in parser.feed(chunk)) {
            if (pending?.seq == f.seq) { pending = null }
            handle(f)
            pump()
        }
    }

    private fun u(d: ByteArray, i: Int) = d[i].toInt() and 255

    private fun handle(f: NothingFrame) {
        val d = f.data
        val m = model
        when (f.type) {
            Nothing.MODEL_RET -> if (m == null && d.size >= 2) {
                val id = "%X".format(u(d, 0) or (u(d, 1) shl 8))
                Nothing.byId(id)?.let { ready(it) } ?: onLog("nothing: model $id not in the list")
            }
            Nothing.FIRMWARE_RET -> update(state.copy(firmware = String(d, Charsets.US_ASCII).trim()))
            Nothing.BATTERY_RET, Nothing.BATTERY_EVT -> battery(d)
            Nothing.NOISE_RET, Nothing.NOISE_EVT -> if (d.size >= 2 && m != null) {
                val b = u(d, 1)
                val noise = when (b) { m.noiseOff -> Noise.OFF; m.noiseClear -> Noise.AMBIENT; in m.noiseLevels.values -> Noise.ANC; else -> null }
                if (noise != null) update(state.copy(noise = noise, values = state.values + ("noise" to b)))
            }
            Nothing.EQ_RET, Nothing.MODE_RET -> if (d.isNotEmpty() && m != null && u(d, 0) in m.eq.values) {
                update(state.copy(eq = u(d, 0), values = state.values + ("eq" to u(d, 0))))
            }
            Nothing.BASS_RET, Nothing.BASS_EVT -> if (d.size >= 2 && u(d, 0) <= 1) {
                update(state.copy(values = state.values + ("bass" to u(d, 0)) + ("bassLevel" to u(d, 1) / 2)))
            }
            Nothing.LATENCY_RET, Nothing.LATENCY_EVT -> if (d.isNotEmpty()) update(state.copy(lowLatency = u(d, 0) == 1))
            Nothing.IN_EAR_RET -> if (d.size >= 3 && u(d, 2) <= 1) put("inEar", u(d, 2))
            Nothing.SPATIAL_RET -> if (d.isNotEmpty()) put("spatial", if (u(d, 0) == 1) 1 else 0)
            Nothing.DUAL_RET, Nothing.DUAL_EVT -> if (d.isNotEmpty()) put("dual", if (u(d, 0) == 1) 1 else 0)
            Nothing.GESTURE_RET -> if (d.isNotEmpty()) {
                val v = HashMap(state.values)
                var i = 1
                repeat(u(d, 0)) { if (i + 3 < d.size) { v["g:${u(d, i)}:${u(d, i + 1)}:${u(d, i + 2)}"] = u(d, i + 3); i += 4 } }
                update(state.copy(values = v))
            }
        }
    }

    private fun battery(d: ByteArray) {
        if (d.isEmpty()) return
        var s = state
        for (k in 0 until u(d, 0)) {
            val i = 1 + k * 2
            if (i + 1 >= d.size) break
            val b = Battery(u(d, i + 1) and 0x7F, u(d, i + 1) and 0x80 != 0)
            s = when (u(d, i)) { 2, 6 -> s.copy(left = b); 3 -> s.copy(right = b); 4 -> s.copy(case = b); else -> s }
        }
        update(s)
    }

    // Changes. Each one also updates the screen straight away; the buds' reply confirms it.
    @Synchronized override fun setLowLatency(on: Boolean) { ask(Nothing.LATENCY_SET, if (on) 1 else 2, 0); update(state.copy(lowLatency = on)) }

    @Synchronized override fun setEq(id: Int) {
        val m = model ?: return
        if (id !in m.eq.values) return
        ask(if (m.listening) Nothing.MODE_SET else Nothing.EQ_SET, id, 0)
        update(state.copy(eq = id, values = state.values + ("eq" to id)))
    }

    @Synchronized override fun setNoise(n: Noise) {
        val m = model ?: return
        val b = when (n) {
            Noise.OFF -> m.noiseOff
            Noise.AMBIENT, Noise.TALK -> m.noiseClear
            Noise.ANC -> m.noiseLevels["adaptive"] ?: m.noiseLevels["on"] ?: m.noiseLevels.values.firstOrNull()
        } ?: return
        setNoiseByte(b)
    }

    private fun setNoiseByte(b: Int) {
        ask(Nothing.NOISE_SET, 1, b, 0)
        val m = model
        val n = when (b) { m?.noiseOff -> Noise.OFF; m?.noiseClear -> Noise.AMBIENT; else -> Noise.ANC }
        update(state.copy(noise = n, values = state.values + ("noise" to b)))
    }

    /** Left is 1, right is 2, anything else is both, as for the Xiaomi buds. */
    @Synchronized override fun find(target: Int, on: Boolean) {
        val m = model ?: return
        val v = if (on) 1 else 0
        when {
            m.ringLegacy -> ask(Nothing.RING_SET, v)
            m.single -> ask(Nothing.RING_SET, 6, v)
            target == 1 || target == 2 -> ask(Nothing.RING_SET, target + 1, v)
            else -> { ask(Nothing.RING_SET, 2, v); ask(Nothing.RING_SET, 3, v) }
        }
    }

    @Synchronized override fun set(key: String, value: Int) {
        val m = model ?: return
        when {
            key == "noise" -> setNoiseByte(value)
            key == "bass" || key == "bassLevel" -> {
                val on = if (key == "bass") value else 1
                val level = (if (key == "bassLevel") value else state.values["bassLevel"] ?: 1).coerceIn(1, maxOf(1, m.bass))
                ask(Nothing.BASS_SET, on, level * 2)
                update(state.copy(values = state.values + ("bass" to on) + ("bassLevel" to level)))
            }
            key == "spatial" -> { ask(Nothing.SPATIAL_SET, value); put(key, value) }
            key == "dual" -> { ask(Nothing.DUAL_SET, value); put(key, value) }
            key == "inEar" -> { ask(Nothing.IN_EAR_SET, 1, 1, value); put(key, value) }
            key.startsWith("g:") -> {
                val slot = m.slots.firstOrNull { it.key == key } ?: return
                ask(Nothing.GESTURE_SET, 1, slot.device, slot.button, slot.type, value)
                put(key, value)
            }
        }
    }
}
