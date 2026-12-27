package dev.jigar.buddeck

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

private const val PRIVACY = "https://www.termsfeed.com/live/03e26106-6bb7-49c7-8c26-c198f5d8fe9e"

class MainActivity : Activity() {
    private lateinit var k: Kit
    private lateinit var prefs: Prefs
    private lateinit var body: FrameLayout
    private lateinit var tabs: List<TextView>
    private var tab = 0
    private val binders = ArrayList<(BudsState) -> Unit>()
    private val onChange = { binders.toList().forEach { it(Hub.state) } }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        k = Kit(this); prefs = Prefs(this)
        tab = saved?.getInt("tab") ?: 0
        body = FrameLayout(this)
        tabs = listOf("Home", "Sound", "Taps", "Calls", "Auto").mapIndexed { i, name ->
            k.button(name) { show(i) }.apply { setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f); maxLines = 1; setPadding(0, 0, 0, 0) }
        }
        val bar = k.row(*tabs.toTypedArray()).apply { setPadding(k.dp(12), k.dp(8), k.dp(12), k.dp(10)) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(k.bg); fitsSystemWindows = true
            addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bar, k.wide())
        })
        show(tab)
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putInt("tab", tab) }
    // Coming back from a settings page may have granted something, so the screen is rebuilt.
    override fun onStart() { super.onStart(); Hub.listen(onChange); BudsService.start(this); show(tab) }
    override fun onStop() { super.onStop(); Hub.unlisten(onChange) }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) { BudsService.start(this); show(tab) }

    fun show(i: Int) {
        val keep = if (i == tab) (body.getChildAt(0) as? ScrollView)?.scrollY ?: 0 else 0
        tab = i
        tabs.forEachIndexed { n, t -> k.choose(t, n == i) }
        binders.clear()
        val page = k.column().apply { setPadding(k.dp(16), k.dp(16), k.dp(16), k.dp(16)) }
        when (i) { 0 -> home(page); 1 -> sound(page); 2 -> taps(page); 3 -> calls(page); else -> auto(page) }
        page.add(k.button("Privacy Policy") { openPrivacy() }, 20)
        body.removeAllViews()
        body.addView(ScrollView(this).apply { addView(page); post { scrollTo(0, keep) } })
        onChange()
    }

    /** Opens in the browser, so it is always the current version. */
    private fun openPrivacy() = try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY))) }
        catch (_: ActivityNotFoundException) { toast("No browser found") }

    private fun bind(b: (BudsState) -> Unit) { binders += b }
    private fun LinearLayout.add(v: View, top: Int = 12) = addView(v, k.wide(top))
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun send(block: Remote.() -> Unit) { if (!BudsService.command(block)) toast("Your headphones are not connected") }
    private fun saved() { BudsService.settingsChanged() }

    private fun pick(title: String, options: List<String>, current: Int, done: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(options.toTypedArray(), current) { d, i -> d.dismiss(); done(i) }
            .setNegativeButton("Cancel", null).show()
    }

    // Home

    @SuppressLint("MissingPermission", "SetTextI18n")
    private fun home(p: LinearLayout) {
        val title = k.label("", 26f, bold = true).apply { isAccessibilityHeading = true }
        val status = k.label("", 14f, k.muted)
        p.add(title, 0); p.add(status, 2)
        val crash = App.file(this)
        if (crash.exists()) p.add(k.card("BudDeck stopped last time", "The details can help fix it. They stay on this phone unless you send them.") {
            add(k.row(
                k.button("Copy details", true) { clipboard().setPrimaryClip(ClipData.newPlainText("BudDeck crash", crash.readText())); toast("Copied") },
                k.button("Dismiss") { crash.delete(); show(tab) }))
        })
        if (!Access.bluetooth(this)) p.add(ask("Allow Bluetooth", "BudDeck needs the Nearby devices permission to talk to your headphones.") {
            val want = arrayListOf(Manifest.permission.BLUETOOTH_CONNECT); if (Build.VERSION.SDK_INT >= 33) want += Manifest.permission.POST_NOTIFICATIONS
            requestPermissions(want.toTypedArray(), 1)
        })

        val battery = BatteryView(this, k)
        p.add(battery, 16)
        val retry = k.button("Reconnect", true) { BudsService.start(this, BudsService.RECONNECT) }
        p.add(retry)
        val built = Hub.state.nothing
        built?.let { nothingHome(p, it) }

        val (latency, setLatency) = k.switch("Low latency", "Less audio delay in games and videos", false) { on -> send { setLowLatency(on) } }
        val latencyCard = k.card(null) { add(latency, 0) }
        p.add(latencyCard)

        val noise = Noise.entries.map { n -> n to k.button(n.label) { send { setNoise(n) } } }
        val noiseCard = k.card("Noise control", "Ambient lets sound in. TalkThru lowers music so you can talk.") { add(k.grid(noise.map { it.second }, 2)) }
        p.add(noiseCard)

        val eq = Buds.EQ.map { (id, name) -> id to k.button(name) { send { setEq(id) } } }
        val eqCard = k.card("Buds EQ", "Stored in the buds, so it also applies on other devices.") { add(k.grid(eq.map { it.second })) }
        p.add(eqCard)

        val findCard = k.card("Find my buds", "Plays a loud sound. Works while they are connected.") {
            add(k.row(k.button("Left") { find(1) }, k.button("Right") { find(2) }, k.button("Stop") { send { find(3, false) } }))
        }
        p.add(findCard)
        p.add(k.button("Use a different pair") { pickBuds() })

        bind { s ->
            title.text = s.name ?: "BudDeck"
            status.text = when (s.phase) {
                Phase.READY -> s.message ?: ("Connected" + (s.firmware?.let { ", firmware $it" } ?: ""))
                Phase.CONNECTING -> "Connecting to the controls"
                Phase.OFF -> s.message ?: "Connect your headphones to this phone to start"
            }
            battery.state = s
            retry.visibility = if (s.phase == Phase.OFF && s.name != null && s.model != Model.OTHER) View.VISIBLE else View.GONE
            fun show(v: View, on: Boolean) { v.visibility = if (on) View.VISIBLE else View.GONE }
            if (s.nothing != built) { Hub.main.post { if (tab == 0) show(0) }; return@bind }
            val n = s.nothing
            show(battery, s.model != Model.OTHER || s.left != null)
            show(latencyCard, s.model == Model.BUDS || s.model == Model.JBL || n?.latency == true)
            show(noiseCard, s.model == Model.JBL); show(eqCard, s.model == Model.BUDS); show(findCard, s.model == Model.BUDS || n?.ring == true)
            noise.forEach { (n, b) -> k.choose(b, s.noise == n) }
            setLatency(s.lowLatency == true)
            eq.forEach { (id, b) -> k.choose(b, s.eq == id) }
        }
    }

    /** Nothing and CMF: only the controls this model has. */
    private fun nothingHome(p: LinearLayout, m: NothingModel) {
        if (m.hasNoise) {
            val modes = listOfNotNull(m.noiseOff?.let { "Off" to it }, m.noiseClear?.let { "Transparency" to it },
                m.noiseLevels.values.firstOrNull()?.let { "Noise cancellation" to (m.noiseLevels["adaptive"] ?: it) })
            val modeButtons = modes.map { (name, b) -> b to k.button(name) { send { set("noise", b) } } }
            val levels = if (m.noiseLevels.size > 1) m.noiseLevels.map { (key, b) -> b to k.button(Nothing.label(key)) { send { set("noise", b) } } } else emptyList()
            val levelRow = k.row(*levels.map { it.second }.toTypedArray())
            p.add(k.card("Noise control", "Transparency lets outside sound in.") {
                add(k.grid(modeButtons.map { it.second }, 3))
                if (levels.isNotEmpty()) add(levelRow, 10)
            })
            bind { s ->
                val now = s.values["noise"]
                val anc = now != null && now in m.noiseLevels.values
                modeButtons.forEach { (b, v) -> k.choose(v, if (b in m.noiseLevels.values) anc else now == b) }
                levels.forEach { (b, v) -> k.choose(v, now == b) }
                levelRow.visibility = if (anc) View.VISIBLE else View.GONE
            }
        }
        if (m.eq.isNotEmpty() || m.bass > 0) p.add(k.card("Sound in the buds", "Stored in the buds, so it also applies on other devices.") {
            if (m.eq.isNotEmpty()) {
                val eq = m.eq.map { (key, id) -> id to k.button(Nothing.label(key)) { send { setEq(id) } } }
                add(k.grid(eq.map { it.second }), 0)
                bind { s -> eq.forEach { (id, b) -> k.choose(b, s.eq == id) } }
            }
            if (m.bass > 0) {
                val (bass, setBass) = k.switch("Bass enhancement", null, false) { on -> send { set("bass", if (on) 1 else 0) } }
                val lv = (1..m.bass).map { i -> i to k.button("$i") { send { set("bassLevel", i) } } }
                val row = k.row(*lv.map { it.second }.toTypedArray())
                add(bass, 12); add(row, 8)
                bind { s ->
                    setBass(s.values["bass"] == 1)
                    row.visibility = if (s.values["bass"] == 1) View.VISIBLE else View.GONE
                    lv.forEach { (i, b) -> k.choose(b, s.values["bassLevel"] == i) }
                }
            }
        })
        val toggles = listOfNotNull(
            ("spatial" to ("Spatial audio" to "Sound that seems to come from around you")).takeIf { m.spatial },
            ("dual" to ("Dual connection" to "Stay connected to two devices at once")).takeIf { m.dual },
            ("inEar" to ("In-ear detection" to "Pause when you take a bud out")).takeIf { m.inEar },
        )
        if (toggles.isNotEmpty()) p.add(k.card(null) {
            toggles.forEachIndexed { i, (key, t) ->
                val (v, set) = k.switch(t.first, t.second, false) { on -> send { set(key, if (on) 1 else 0) } }
                add(v, if (i == 0) 0 else 12)
                bind { s -> set(s.values[key] == 1) }
            }
        })
        if (m.slots.isNotEmpty()) p.add(k.button("Change gestures") { show(2) })
    }

    private fun find(target: Int) {
        AlertDialog.Builder(this).setTitle("Take the buds out of your ears first")
            .setMessage("The sound is loud enough to hurt.")
            .setPositiveButton("Play sound") { _, _ -> send { find(target, true) } }.setNegativeButton("Cancel", null).show()
    }

    @SuppressLint("MissingPermission")
    private fun pickBuds() {
        val all = Access.paired(this)
        if (all.isEmpty()) { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); return }
        pick("Which device?", all.map { it.name ?: it.address }, all.indexOfFirst { it.address == Hub.address }) {
            prefs.put("address", all[it].address); BudsService.start(this, BudsService.RECONNECT); show(tab)
        }
    }

    private fun ask(title: String, why: String, button: String = "Allow", go: () -> Unit) =
        k.card(title, why) { add(k.button(button, true) { go() }) }

    // Sound

    private fun sound(p: LinearLayout) {
        val curve = CurveView(this, k)
        val problem = k.label("", 14f, k.warn)
        fun draw() { curve.gains = Sound.gains(prefs.eqBands, prefs.bass); curve.active = prefs.bool("eqOn") }
        fun changed() { draw(); saved() }
        val ruleText = k.label("", 14f, k.warn)
        val ruleOff = k.button("Remove that rule") { Hub.ruleApp?.let { prefs.rules -= it; Hub.ruleApp = null; saved(); show(tab) } }
        val (on, _) = k.switch("Custom EQ", "Works with any headphones. Each pair keeps its own.", prefs.bool("eqOn")) { prefs.put("eqOn", it); changed() }
        p.add(k.card(null) { add(on, 0); add(curve); add(problem, 0); add(ruleText, 0); add(ruleOff, 8) }, 0)

        lateinit var bars: List<Pair<View, (Int) -> Unit>>
        val presets = prefs.presets().map { (name, g) -> k.button(name) {
            prefs.eqBands = g; if (!prefs.bool("eqOn")) prefs.put("eqOn", true)
            saved(); show(tab)
        }.also { b -> k.choose(b, prefs.eqBands.contentEquals(g)) } }
        val own = prefs.own.entries.firstOrNull { it.value.contentEquals(prefs.eqBands) }?.key
        p.add(k.card("Presets") {
            add(k.grid(presets))
            add(k.row(k.button("Save") { saveEq() }, k.button("Copy") { copyEq() }, k.button("Paste") { pasteEq() }))
            if (own != null) add(k.button("Delete $own") { prefs.own -= own; saved(); show(tab) }, 8)
            add(k.label("Copy gives you a line of text you can paste into BudDeck on your Mac.", 14f, k.muted))
        })
        eqRules(p)

        val (bass, _) = k.slider("Bass boost", 0, 10, prefs.bass, { "+$it dB" }) { prefs.bass = it; changed() }
        val (balance, _) = k.slider("Balance", -10, 10, prefs.int("balance"), { if (it == 0) "Center" else if (it < 0) "Left ${-it}" else "Right $it" }) { prefs.put("balance", it); changed() }
        p.add(k.card("Boost and balance") { add(bass, 6); add(balance, 0) })

        bars = Sound.FREQS.mapIndexed { i, f ->
            k.slider(if (f < 1000) "$f Hz" else "${f / 1000} kHz", -Sound.RANGE, Sound.RANGE, prefs.eqBands[i].toInt(), { (if (it > 0) "+" else "") + "$it dB" }) { v ->
                prefs.eqBands = prefs.eqBands.also { it[i] = v.toFloat() }; changed()
            }
        }
        p.add(k.card("Bands") { bars.forEach { add(it.first, 0) } })
        val (compat, _) = k.switch("Compatibility mode", "Use this if the EQ does nothing. It only works in players that support it, such as Spotify. Restart the song after turning it on.", prefs.bool("eqPerApp")) { prefs.put("eqPerApp", it); saved() }
        p.add(k.card(null) { add(compat, 0) })
        draw()
        bind {
            val app = Hub.ruleApp; val preset = app?.let { prefs.rules[it] }
            ruleText.text = if (preset == null) "" else "${appName(app)} is using its own preset, $preset, so changes here are not heard in it."
            for (v in listOf(ruleText, ruleOff)) v.visibility = if (preset == null) View.GONE else View.VISIBLE
        }
        bind { problem.text = Sound.problem ?: ""; problem.visibility = if (Sound.problem == null || !prefs.bool("eqOn")) View.GONE else View.VISIBLE }
    }

    private fun saveEq() {
        val name = EditText(this).apply { hint = "Name"; setSingleLine(); filters = arrayOf(InputFilter.LengthFilter(30)) }
        AlertDialog.Builder(this).setTitle("Save this EQ").setView(FrameLayout(this).apply { setPadding(k.dp(20), k.dp(8), k.dp(20), 0); addView(name) })
            .setPositiveButton("Save") { _, _ -> addPreset(name.text.toString().trim(), prefs.eqBands) }.setNegativeButton("Cancel", null).show()
    }
    private fun addPreset(name: String, g: FloatArray) {
        if (name.isEmpty() || name in Sound.PRESETS || name == Sound.JBL_NAME) { toast("Choose a different name"); return }
        prefs.own += name to g; prefs.eqBands = g; saved(); show(tab)
    }
    private fun clipboard() = getSystemService(ClipboardManager::class.java)
    private fun copyEq() {
        val name = prefs.presets().entries.firstOrNull { it.value.contentEquals(prefs.eqBands) }?.key ?: "My EQ"
        clipboard().setPrimaryClip(ClipData.newPlainText("BudDeck EQ", EqShare.write(name, prefs.eqBands))); toast("Copied")
    }
    private fun pasteEq() {
        val got = clipboard().primaryClip?.getItemAt(0)?.coerceToText(this)?.let { EqShare.read(it.toString()) }
        if (got == null) { toast("Copy an EQ from BudDeck first"); return }
        val (name, g) = got
        if (name in Sound.PRESETS || name == Sound.JBL_NAME) { prefs.eqBands = g; saved(); show(tab) } else addPreset(name, g)
    }

    private fun appName(pkg: String) = try { packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString() } catch (_: PackageManager.NameNotFoundException) { pkg }

    private fun eqRules(p: LinearLayout) {
        val names = prefs.presets().keys.toList()
        p.add(k.card("EQ per app", "Switches by itself when you open an app, then goes back.") {
            for ((pkg, preset) in prefs.rules) add(k.button("${appName(pkg)}: $preset") {
                pick(appName(pkg), names + "Remove", names.indexOf(preset)) { i ->
                    prefs.rules = if (i == names.size) prefs.rules - pkg else prefs.rules + (pkg to names[i]); show(tab)
                }
            }, 8)
            add(k.button("Add an app") {
                val apps = launcherApps()
                pick("Which app?", apps.map { it.second }, -1) { a -> pick(apps[a].second, names, -1) { i ->
                    prefs.rules += apps[a].first to names[i]; prefs.put("eqOn", true); saved(); show(tab)
                } }
            })
        })
        if (prefs.rules.isNotEmpty() && !Access.usage(this)) p.add(ask("Allow usage access", "This is how BudDeck knows which app is open. Nothing leaves your phone.", "Open settings") { open(Settings.ACTION_USAGE_ACCESS_SETTINGS) })
    }

    // Taps

    private fun nothingTaps(p: LinearLayout, m: NothingModel) {
        p.add(k.label("Saved in the buds, so they work on every device.", 14f, k.muted), 2)
        for ((gesture, slots) in m.slots.groupBy { it.gesture }) {
            val sides = slots.map { slot ->
                val name = slot.side.replaceFirstChar { it.uppercase() }
                val b = k.button("") {
                    val now = Hub.state.values[slot.key]
                    pick("${slot.label}, ${name.lowercase()}", slot.actions.map { it.label }, slot.actions.indexOfFirst { now in it.codes }) { i ->
                        send { set(slot.key, slot.actions[i].codes.first()) }
                    }
                }
                bind { s -> val v = s.values[slot.key]; b.text = "$name\n${slot.actions.firstOrNull { v in it.codes }?.label ?: "Unknown"}" }
                b
            }
            p.add(k.card(Nothing.label(gesture)) { add(k.row(*sides.toTypedArray())) })
        }
    }


    private fun taps(p: LinearLayout) {
        p.add(k.label("Taps", 26f, bold = true).apply { isAccessibilityHeading = true }, 0)
        if (Hub.state.model != Model.BUDS) {
            if (Hub.state.model == Model.JBL) return jbl(p)
            Hub.state.nothing?.let { if (it.slots.isNotEmpty()) return nothingTaps(p, it) }
            p.add(k.label("Tap settings need headphones whose controls BudDeck knows: Redmi Buds 6 Play, JBL Tune 770NC, or Nothing and CMF buds.", 14f, k.muted), 2)
            return
        }
        p.add(k.label("Saved in the buds, so they work on every device.", 14f, k.muted), 2)
        val one = k.button("", true) {
            val now = Hub.state.gestures
            val old = Buds.loadTaps(prefs.str("tapsBefore"))
            if (now.isEmpty()) toast("Your buds are not connected")
            else if (!Buds.isOneBud(now)) {
                prefs.put("tapsBefore", Buds.saveTaps(now))
                send { Buds.ONE_BUD.forEach { (id, a) -> setGesture(id, a, a) } }
            } else if (old.isEmpty()) toast("No earlier taps were saved. Set them below.")
            else send { old.forEach { (id, v) -> setGesture(id, v.first, v.second) } }
        }
        val oneHint = k.label("", 14f, k.muted)
        p.add(k.card("One-bud mode", "Either bud can do everything: tap to play, twice for next, three times for previous, hold for the assistant.") { add(one); add(oneHint, 8) })
        bind { s ->
            val on = Buds.isOneBud(s.gestures)
            one.text = if (on) "Bring back my old taps" else "Turn on"
            oneHint.text = if (on) "On" else "Keep both buds out of the case while you change this."
        }
        for (g in Buds.GESTURES) {
            fun side(name: String, left: Boolean): TextView {
                val b = k.button("") {
                    val now = Hub.state.gestures[g.id]?.let { if (left) it.first else it.second }
                    pick("${g.label}, ${name.lowercase()}", g.actions.map(Buds::action), g.actions.indexOf(now)) { i ->
                        val a = g.actions[i]
                        send { setGesture(g.id, a.takeIf { left }, a.takeIf { !left }) }
                    }
                }
                bind { s -> val v = s.gestures[g.id]?.let { if (left) it.first else it.second }; b.text = "$name\n${Buds.action(v)}" }
                return b
            }
            p.add(k.card(g.label) { add(k.row(side("Left", true), side("Right", false))) })
        }
        p.add(k.card("Call-friendly taps", "Sets double tap to play / pause and triple tap to previous and next, on both sides. BudDeck can read these while the phone rings.") {
            add(k.button("Apply") { send { setGesture(1, 1, 1); setGesture(2, 2, 3) } })
        })
    }

    private fun jbl(p: LinearLayout) {
        val (talk, _) = k.switch("Pause for TalkThru", "Music pauses while TalkThru is on, then carries on", prefs.bool("talkPause")) { prefs.put("talkPause", it) }
        p.add(k.card(null) { add(talk, 0) })

        fun choice(e: Extra, title: String, hint: String, options: List<Pair<Int, String>>, per: Int = 2) {
            val b = options.map { (v, name) -> v to k.button(name) { send { setExtra(e, v) } } }
            val card = k.card(title, hint) { add(k.grid(b.map { it.second }, per)) }
            p.add(card)
            bind { s -> card.visibility = if (e in s.extras) View.VISIBLE else View.GONE; b.forEach { (v, x) -> k.choose(x, s.extras[e] == v) } }
        }
        choice(Extra.VOICE, "Hear yourself in calls", "JBL calls this VoiceAware.", listOf(0 to "Off", 1 to "Low", 2 to "Mid", 3 to "High"))
        choice(Extra.AUTO_OFF, "Switch off by itself", "After this long without use.", listOf(0 to "Never", 30 to "30 min", 60 to "1 hour", 120 to "2 hours"))
        choice(Extra.LIMIT, "Volume limit", "Protects your hearing on long days.", listOf(0 to "Off", 1 to "On"))
        choice(Extra.PROMPTS, "Prompts", "What you hear when a mode changes.", listOf(1 to "Voice", 0 to "Tones"))
        p.add(k.button("Turn headphones off") {
            AlertDialog.Builder(this).setTitle("Turn the headphones off?").setMessage("Use their power button to turn them on again.")
                .setPositiveButton("Turn off") { _, _ -> send { powerOff() } }.setNegativeButton("Cancel", null).show()
        })
    }

    // Calls

    private fun calls(p: LinearLayout) {
        p.add(k.label("Calls", 26f, bold = true).apply { isAccessibilityHeading = true }, 0)
        if (!Access.calls(this)) p.add(ask("Allow phone calls", "Lets BudDeck notice a ringing call and answer or decline it. It cannot see your call history.") {
            requestPermissions(arrayOf(Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_PHONE_STATE), 2)
        })
        if (!Access.notificationListener(this)) p.add(ask("Allow WhatsApp and other app calls", "Those calls can only be controlled through their notification, so this needs notification access. BudDeck reads call notifications only and has no internet permission.", "Open settings") {
            open(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        })

        val delays = listOf(0, 3, 5, 8, 12)
        lateinit var auto: List<TextView>
        fun paint() = auto.forEachIndexed { i, b -> k.choose(b, prefs.int("autoAnswer") == delays[i]) }
        auto = delays.map { d -> k.button(if (d == 0) "Off" else "$d sec") {
            if (d == 0) { prefs.put("autoAnswer", 0); paint() }
            else AlertDialog.Builder(this).setTitle("Answer every call after $d seconds?")
                .setMessage("The caller will hear you as soon as it connects. It only happens while your headphones are connected.")
                .setPositiveButton("Turn on") { _, _ -> prefs.put("autoAnswer", d); paint() }.setNegativeButton("Cancel", null).show()
        } }
        p.add(k.card("Hands-free answer", "Picks up by itself while your headphones are connected.") { add(k.grid(auto)) }); paint()

        val (say, _) = k.switch("Say who is calling", "Needs notification access for the name", prefs.bool("announce")) { prefs.put("announce", it) }
        p.add(k.card(null) { add(say, 0) })

        val (listen, _) = k.switch("Use taps while ringing", null, prefs.bool("callTaps", true)) { prefs.put("callTaps", it) }
        p.add(k.card("Tap to answer or decline", "Your headphones decide which taps and buttons reach the phone during a call. Ring yourself, try each one, then check the log below to see what arrived.") {
            add(listen)
            for (s in Signal.entries) {
                lateinit var b: TextView
                b = k.button("") { pick(s.label, CallAction.entries.map { it.label }, prefs.callAction(s).ordinal) { i ->
                    prefs.put("call_${s.name}", i); b.text = "${s.label}: ${CallAction.entries[i].label}"
                } }
                b.text = "${s.label}: ${prefs.callAction(s).label}"
                b.gravity = Gravity.CENTER_VERTICAL; b.setPadding(k.dp(14), k.dp(10), k.dp(14), k.dp(10))
                add(b, 8)
            }
        })

        val log = k.label("", 12f, k.muted).apply { typeface = android.graphics.Typeface.MONOSPACE; setTextIsSelectable(true) }
        p.add(k.card("Log", "Newest at the bottom. Stays on this phone.") {
            add(log)
            add(k.button("Copy log") {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("BudDeck log", Hub.logText())); toast("Copied")
            })
        })
        bind { log.text = Hub.logText().ifEmpty { "Nothing yet" } }
    }

    // Automations

    private fun auto(p: LinearLayout) {
        p.add(k.label("Automations", 26f, bold = true).apply { isAccessibilityHeading = true }, 0)
        if (!Access.usage(this)) p.add(ask("Allow usage access", "This is how BudDeck knows a game is on screen. Nothing leaves your phone.", "Open settings") { open(Settings.ACTION_USAGE_ACCESS_SETTINGS) })
        val (game, _) = k.switch("Low latency in games", "Turns on when a game opens and off about ten seconds after you leave", prefs.bool("gameAuto")) { prefs.put("gameAuto", it) }
        p.add(k.card(null) {
            add(game, 0)
            add(k.button("Add apps that count as games") { pickGames() })
        })
        val (vol, _) = k.slider("Volume", 0, 100, prefs.int("startVolume"), { if (it == 0) "Off" else "$it%" }) { prefs.put("startVolume", it) }
        p.add(k.card("Volume on connect", "Starts at the same level every time, so a loud last session does not surprise you.") { add(vol, 6) })
        val (low, _) = k.switch("Low battery alert", "When your buds or JBL drop to 20%", prefs.bool("batteryAlert", true)) { prefs.put("batteryAlert", it) }
        p.add(k.card(null) { add(low, 0) })
        p.add(k.label("BudDeck also has a home screen widget and Quick Settings tiles for EQ and low latency.", 14f, k.muted), 16)
    }

    private fun launcherApps() = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }.distinctBy { it.first }
        .filter { it.first != packageName }.sortedBy { it.second.lowercase() }

    private fun pickGames() {
        val apps = launcherApps()
        val chosen = prefs.games.toMutableSet()
        AlertDialog.Builder(this).setTitle("Count as games")
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), BooleanArray(apps.size) { apps[it].first in chosen }) { _, i, on ->
                if (on) chosen += apps[i].first else chosen -= apps[i].first
            }.setPositiveButton("Save") { _, _ -> prefs.games = chosen }.setNegativeButton("Cancel", null).show()
    }

    private fun open(action: String) {
        // Android blocks these switches for apps installed from a file until this is allowed once.
        AlertDialog.Builder(this).setTitle("Find BudDeck in the list and turn it on")
            .setMessage(if (Build.VERSION.SDK_INT >= 33) "If the switch is greyed out: open App info, tap the three dots at the top right, choose Allow restricted settings, then come back here." else "Then come back here.")
            .setPositiveButton("Open settings") { _, _ -> startActivity(Intent(action)) }
            .setNeutralButton("App info") { _, _ -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))) }.show()
    }
}
