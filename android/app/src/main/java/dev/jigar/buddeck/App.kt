package dev.jigar.buddeck

import android.app.Application
import android.os.Build
import java.io.File

/** Keeps the reason for a crash on the phone, so it can be shown the next time the app opens. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val system = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { file(this).writeText("BudDeck ${packageManager.getPackageInfo(packageName, 0).versionName}, Android ${Build.VERSION.RELEASE}, ${Build.MODEL}\n${e.stackTraceToString().take(6_000)}\n${Hub.logText()}") } catch (_: Exception) {}
            system?.uncaughtException(t, e)
        }
    }
    companion object { fun file(c: android.content.Context) = File(c.filesDir, "crash.txt") }
}
