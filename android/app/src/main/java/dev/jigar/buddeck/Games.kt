package dev.jigar.buddeck

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.PowerManager

/** Watches which app is in use: low latency for games, and a different EQ for each app. */
class Games(private val c: Context, private val setLowLatency: (Boolean) -> Unit, private val onRule: () -> Unit) {
    private val prefs = Prefs(c)
    private var front: String? = null
    private var since = 0L
    private var gone = 0
    private var switchedOn = false
    private val tick = object : Runnable { override fun run() { check(); Hub.main.postDelayed(this, 2_500) } }

    fun start() { stop(); Hub.main.post(tick) }
    fun stop() { Hub.main.removeCallbacks(tick); switchedOn = false; front = null; since = 0; Hub.ruleApp = null }

    private fun check() {
        val rules = prefs.rules
        val gameAuto = prefs.bool("gameAuto")
        if ((gameAuto || rules.isNotEmpty()) && Access.usage(c) && c.getSystemService(PowerManager::class.java).isInteractive) readFrontApp()
        // The app on screen wins, then whatever is playing in the background.
        val app = front?.takeIf { it in rules } ?: if (rules.isEmpty()) null else playing().firstOrNull { it in rules }
        if (app != Hub.ruleApp) { Hub.ruleApp = app; onRule() }
        if (gameAuto) latency()
    }

    private fun latency() {
        val s = Hub.state
        if (s.phase != Phase.READY) return
        if (front?.let { isGame(c, it, prefs.games) } == true) {
            gone = 0
            if (!switchedOn && s.lowLatency == false) { switchedOn = true; setLowLatency(true); Hub.log("game: $front, low latency on") }
        } else if (switchedOn && ++gone >= 4) { // about ten seconds, so a quick look at a message does not flip it
            switchedOn = false; gone = 0; setLowLatency(false); Hub.log("game closed, low latency off")
        }
    }

    private fun playing(): List<String> = if (!Access.notificationListener(c)) emptyList() else try {
        c.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(c, CallNotifications::class.java))
            .filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }.map { it.packageName }
    } catch (_: SecurityException) { emptyList() }

    private fun readFrontApp() {
        val now = System.currentTimeMillis()
        val events = c.getSystemService(UsageStatsManager::class.java)
            .queryEvents(if (since == 0L) now - 3_600_000 else since - 1_000, now) ?: return
        since = now
        val e = UsageEvents.Event()
        while (events.getNextEvent(e)) {
            @Suppress("DEPRECATION")
            if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) front = e.packageName
        }
    }

    companion object {
        @Suppress("DEPRECATION")
        fun isGame(c: Context, pkg: String, extra: Set<String>): Boolean = pkg in extra || try {
            val a = c.packageManager.getApplicationInfo(pkg, 0)
            a.category == ApplicationInfo.CATEGORY_GAME || a.flags and ApplicationInfo.FLAG_IS_GAME != 0
        } catch (_: PackageManager.NameNotFoundException) { false }
    }
}
