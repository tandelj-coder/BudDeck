package dev.jigar.buddeck

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.view.KeyEvent

enum class CallAction(val label: String) { NOTHING("Do nothing"), ANSWER("Answer"), DECLINE("Decline") }

/** What a tap can look like to the phone. Which ones arrive during a call depends on the buds' firmware. */
enum class Signal(val label: String, val default: CallAction) {
    PLAY("Play / pause tap", CallAction.ANSWER),
    NEXT("Next track tap", CallAction.DECLINE),
    PREVIOUS("Previous track tap", CallAction.DECLINE),
    VOLUME_UP("Volume up tap", CallAction.NOTHING),
    VOLUME_DOWN("Volume down tap", CallAction.NOTHING);

    companion object {
        fun of(key: Int) = when (key) {
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> PLAY
            KeyEvent.KEYCODE_MEDIA_NEXT -> NEXT
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> PREVIOUS
            else -> null
        }
    }
}

/** An incoming WhatsApp-style call, controlled through the buttons on its notification. */
class AppCall(val key: String, val title: String?, val answer: PendingIntent?, val decline: PendingIntent?)

class Calls(private val c: Context) {
    private val prefs = Prefs(c)
    private val telephony = c.getSystemService(TelephonyManager::class.java)
    private val audio = c.getSystemService(AudioManager::class.java)
    private var budsConnected = false
    private var phoneRinging = false
    private var ringing = false
    private var done = false
    private var session: MediaSession? = null
    private var silence: AudioTrack? = null
    private var tts: TextToSpeech? = null
    private var callback: Any? = null
    private val autoAnswer = Runnable { act(CallAction.ANSWER, "auto answer") }

    private val volume = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, i: Intent) {
            val now = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
            val old = i.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1)
            if (now >= 0 && old >= 0 && now != old) signal(if (now > old) Signal.VOLUME_UP else Signal.VOLUME_DOWN)
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        AppCalls.onChange = { Hub.main.post(::refresh) }
        if (callback != null || !Access.calls(c)) return
        if (Build.VERSION.SDK_INT >= 31) {
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener { override fun onCallStateChanged(state: Int) = phone(state) }
            telephony.registerTelephonyCallback(c.mainExecutor, cb); callback = cb
        } else @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION") {
            val l = object : PhoneStateListener() { override fun onCallStateChanged(state: Int, number: String?) = phone(state) }
            telephony.listen(l, PhoneStateListener.LISTEN_CALL_STATE); callback = l
        }
    }

    fun stop() {
        AppCalls.onChange = null
        val cb = callback
        if (Build.VERSION.SDK_INT >= 31 && cb is TelephonyCallback) telephony.unregisterTelephonyCallback(cb)
        else @Suppress("DEPRECATION") if (cb is PhoneStateListener) telephony.listen(cb, PhoneStateListener.LISTEN_NONE)
        callback = null
        phoneRinging = false
        end()
    }

    fun setConnected(on: Boolean) { budsConnected = on; refresh() }
    private fun phone(state: Int) { phoneRinging = state == TelephonyManager.CALL_STATE_RINGING; refresh() }

    private fun refresh() {
        val now = budsConnected && (phoneRinging || AppCalls.current != null)
        if (now && !ringing) begin() else if (!now && ringing) end()
    }

    private fun begin() {
        ringing = true; done = false
        Hub.log(if (phoneRinging) "phone call ringing" else "app call ringing: ${AppCalls.current?.title ?: "unknown"}")
        if (prefs.bool("callTaps", true)) listenForTaps()
        val delay = prefs.int("autoAnswer")
        if (delay > 0) Hub.main.postDelayed(autoAnswer, delay * 1000L)
        if (prefs.bool("announce")) Hub.main.postDelayed(::announce, 1200) // the caller's name reaches the notification a moment later
    }

    private fun end() {
        if (!ringing) return
        ringing = false
        Hub.main.removeCallbacks(autoAnswer)
        try { c.unregisterReceiver(volume) } catch (_: IllegalArgumentException) {}
        session?.release(); session = null
        silence?.release(); silence = null
        tts?.shutdown(); tts = null
    }

    /** Android sends headset buttons to whichever app played audio last, so play silence and take them. */
    private fun listenForTaps() {
        val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(volume, filter, Context.RECEIVER_EXPORTED) else c.registerReceiver(volume, filter)
        session = MediaSession(c, "BudDeck calls").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(i: Intent): Boolean {
                    @Suppress("DEPRECATION") val e = i.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                    if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                        val s = Signal.of(e.keyCode)
                        if (s != null) signal(s) else Hub.log("call tap: key ${e.keyCode}")
                    }
                    return true
                }
            })
            setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f)
                .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS).build())
            isActive = true
        }
        try {
            val rate = 8000
            silence = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(rate * 2).build().apply {
                    write(ShortArray(rate), 0, rate); setLoopPoints(0, rate, -1); play()
                }
        } catch (e: RuntimeException) { Hub.log("tap listener: ${e.message}") }
    }

    private fun signal(s: Signal) {
        if (!ringing) return
        val a = prefs.callAction(s)
        Hub.log("call tap: ${s.label} -> ${a.label}")
        act(a, s.label)
    }

    @Suppress("DEPRECATION") @SuppressLint("MissingPermission")
    private fun act(a: CallAction, why: String) {
        if (!ringing || done || a == CallAction.NOTHING) return
        done = true
        try {
            if (phoneRinging) {
                val telecom = c.getSystemService(TelecomManager::class.java)
                if (a == CallAction.ANSWER) telecom.acceptRingingCall() else telecom.endCall()
            } else {
                val call = AppCalls.current ?: return
                val intent = if (a == CallAction.ANSWER) call.answer else call.decline
                if (intent == null) { Hub.log("that app has no ${a.label.lowercase()} button"); done = false; return }
                fire(intent)
            }
            Hub.log("${a.label.lowercase()} sent ($why)")
        } catch (e: Exception) { done = false; Hub.log("${a.label.lowercase()} failed: ${e.message}") }
    }

    private fun fire(p: PendingIntent) {
        if (Build.VERSION.SDK_INT >= 34) {
            val o = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            p.send(c, 0, null, null, null, null, o.toBundle())
        } else p.send()
    }

    private fun announce() {
        if (!ringing) return
        val who = AppCalls.current?.title ?: AppCalls.lastPhoneTitle ?: "someone"
        tts = TextToSpeech(c) { ok ->
            if (ok == TextToSpeech.SUCCESS && ringing) tts?.apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                speak("Call from $who", TextToSpeech.QUEUE_FLUSH, null, "caller")
            }
        }
    }
    fun isRinging() = ringing
}

/** Calls found in notifications. */
object AppCalls {
    @Volatile var current: AppCall? = null
    @Volatile var lastPhoneTitle: String? = null
    @Volatile var onChange: (() -> Unit)? = null
    fun set(call: AppCall?) { current = call; onChange?.invoke() }

    private val YES = Regex("answer|accept", RegexOption.IGNORE_CASE)
    private val NO = Regex("decline|reject|ignore|dismiss", RegexOption.IGNORE_CASE)

    /** Null unless this notification is a call that is still waiting to be picked up. */
    @Suppress("DEPRECATION")
    fun read(key: String, n: Notification): AppCall? {
        if (n.category != Notification.CATEGORY_CALL) return null
        fun button(r: Regex) = n.actions?.firstOrNull { r.containsMatchIn(it.title ?: "") }?.actionIntent
        val answer = n.extras.getParcelable<PendingIntent>("android.answerIntent") ?: button(YES) ?: return null
        val decline = n.extras.getParcelable<PendingIntent>("android.declineIntent") ?: button(NO)
        return AppCall(key, n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(), answer, decline)
    }
}

class CallNotifications : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val call = AppCalls.read(sbn.key, sbn.notification)
        val dialer = getSystemService(TelecomManager::class.java)?.defaultDialerPackage
        // The phone's own calls are answered through the phone system; only borrow the caller's name.
        if (sbn.packageName == dialer) { AppCalls.lastPhoneTitle = call?.title; return }
        if (call != null) AppCalls.set(call) else if (AppCalls.current?.key == sbn.key) AppCalls.set(null)
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification) { if (AppCalls.current?.key == sbn.key) AppCalls.set(null) }
    override fun onListenerDisconnected() { if (AppCalls.current != null) AppCalls.set(null) }
}
