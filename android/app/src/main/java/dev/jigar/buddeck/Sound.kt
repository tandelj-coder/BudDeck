package dev.jigar.buddeck

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.os.Build

/** The custom equalizer. It runs on the phone, so it works with any headphones. */
class Sound(private val c: Context) {
    private val prefs = Prefs(c)
    private val effects = HashMap<Int, DynamicsProcessing>()
    private val appSessions = HashSet<Int>()
    private var budsConnected = false

    // Players such as Spotify announce their audio session; used when the phone rejects a system-wide effect.
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, i: Intent) {
            val id = i.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0)
            if (id <= 0) return
            if (i.action == AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION) appSessions += id else appSessions -= id
            apply()
        }
    }

    fun start() {
        val f = IntentFilter(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
        f.addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED) else c.registerReceiver(receiver, f)
    }
    fun stop() { c.unregisterReceiver(receiver); release(effects.keys.toList()) }
    fun setConnected(on: Boolean) { budsConnected = on; apply() }

    fun apply() {
        val perApp = prefs.bool("eqPerApp")
        val wanted = if (!budsConnected || !prefs.bool("eqOn")) emptySet() else if (perApp) appSessions.toSet() else setOf(0)
        release(effects.keys.filter { it !in wanted })
        val gains = effective(prefs).let { (b, bass) -> gains(b, bass) }
        problem = null
        for (id in wanted) try {
            val fx = effects.getOrPut(id) { DynamicsProcessing(0, id, config()) }
            val balance = prefs.int("balance") // -10 left to 10 right
            for (ch in 0 until fx.channelCount) {
                val cut = if (ch == 0) maxOf(0, balance) else maxOf(0, -balance)
                fx.setInputGainbyChannel(ch, headroom(gains) - cut * 2f)
                gains.forEachIndexed { i, g -> fx.setPreEqBandByChannelIndex(ch, i, DynamicsProcessing.EqBand(true, CUTOFFS[i], g)) }
            }
            fx.enabled = true
        } catch (e: RuntimeException) {
            effects.remove(id)?.release()
            problem = if (perApp) "This player rejected the equalizer." else "This phone rejected a system-wide equalizer. Turn on compatibility mode below."
        }
        Hub.changed()
    }

    private fun release(ids: List<Int>) = ids.forEach { id -> effects.remove(id)?.let { try { it.enabled = false } catch (_: RuntimeException) {}; it.release() } }

    private fun config() = DynamicsProcessing.Config.Builder(
        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, true, FREQS.size, false, 0, false, 0, true,
    ).setPreferredFrameDuration(10f)
        .setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f)).build()

    companion object {
        var problem: String? = null; private set
        val FREQS = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
        private val CUTOFFS = floatArrayOf(44f, 88f, 177f, 354f, 707f, 1414f, 2828f, 5657f, 11314f, 20000f)
        private val BASS_SHAPE = floatArrayOf(1f, 1f, .7f, .3f)
        const val RANGE = 12

        /** The rule for the app in use, otherwise this pair's own settings. */
        fun effective(p: Prefs): Pair<FloatArray, Int> {
            val rule = Hub.ruleApp?.let { p.rules[it] }?.let { p.presets()[it] }
            return if (rule != null) rule to 0 else p.eqBands to p.bass
        }

        /** Slider values plus bass boost, kept inside the range. */
        fun gains(bands: FloatArray, bass: Int) = FloatArray(bands.size) {
            (bands[it] + bass * (BASS_SHAPE.getOrNull(it) ?: 0f)).coerceIn(-RANGE.toFloat(), RANGE + 6f)
        }
        /** Turned down by half of the biggest boost; the limiter catches the rest so it does not crackle. */
        fun headroom(g: FloatArray) = -maxOf(0f, g.max()) / 2

        /** Evens out the 770NC, from AutoEq's measurement with noise cancelling on (MIT), rounded. */
        const val JBL_NAME = "770NC natural"
        val JBL = floatArrayOf(-5f, -2f, 2f, 1f, -2f, 1f, 1f, -2f, 1f, -12f)
        val PRESETS = linkedMapOf(
            "Flat" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            "Deep bass" to floatArrayOf(7f, 6f, 4f, 1f, -1f, -1f, 0f, 1f, 2f, 2f),
            "Punch" to floatArrayOf(2f, 5f, 5f, 1f, -2f, 0f, 2f, 3f, 1f, 0f),
            "Vocals" to floatArrayOf(-4f, -3f, -1f, 1f, 3f, 4f, 4f, 2f, 0f, -1f),
            "Podcast" to floatArrayOf(-8f, -6f, -2f, 1f, 3f, 4f, 3f, 1f, -2f, -4f),
            "Bright" to floatArrayOf(0f, 0f, -1f, -1f, 0f, 1f, 3f, 5f, 5f, 4f),
            "Footsteps" to floatArrayOf(-6f, -5f, -2f, 1f, 2f, 2f, 5f, 6f, 3f, 0f),
            "Night" to floatArrayOf(-3f, -2f, 0f, 1f, 2f, 2f, 1f, 0f, -2f, -3f),
            "Rock" to floatArrayOf(4f, 3f, 1f, -1f, -1f, 0f, 2f, 3f, 3f, 3f),
        )
    }
}
