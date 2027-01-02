package io.github.eyeofeska.feed

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.widget.Toast
import java.util.Locale
import kotlin.concurrent.thread

/** Reads the briefing aloud with the phone's own voice. Pausing ends it and keeps the place, so that nothing stays behind. */
class Listen : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(sound).setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ if (it < 0) stopSelf() }, main).build()
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) = stopSelf()
    }
    private var voice: TextToSpeech? = null
    private var session: MediaSession? = null
    private var pieces: List<Pair<Int, String>> = emptyList()
    private var titles: List<String> = emptyList()
    private var at = 0
    private var go = 0      // counts the starts, so that the end of a piece that was cut off says nothing

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        if (session == null) begin()
        else if (intent?.action == NEXT) next()
        else stopSelf()
        show()   // due after every start, even the one that ends it
        if (pieces.isEmpty()) stopSelf()
        return START_NOT_STICKY
    }

    private fun begin() {
        session = MediaSession(this, "Feed").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPause() = stopSelf()
                override fun onStop() = stopSelf()
                override fun onSkipToNext() = next()
            }, main)
            setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .setActions(PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT).build())
            isActive = true
        }
        registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        val stories = Store.look(this) { s -> Store.briefing(this).filter { x -> s.votes.none { it.url == x.url && it.v < 0 } } }
        titles = stories.map { it.title }
        pieces = Logic.spoken(stories, getString(R.string.watch))
        at = pieces.indexOf(left).coerceAtLeast(0)
        if (pieces.isEmpty()) return
        tell()
        voice = TextToSpeech(this) { ok -> main.post { if (ok == TextToSpeech.SUCCESS) ready() else mute("no engine: $ok") } }
    }

    private fun ready() {
        val voice = voice ?: return
        val own = Locale.getDefault()
        val can = listOfNotNull(own.takeIf { it.language == "en" }, Locale.US, Locale.UK).any { voice.setLanguage(it) >= TextToSpeech.LANG_AVAILABLE }   // the briefing is in English
        if (!can) return mute("no English")
        voice.setAudioAttributes(sound)
        voice.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = heard(id) { n -> val story = pieces[n].first != pieces[at].first; at = n; if (story) tell() }
            override fun onDone(id: String) = heard(id) { n -> if (n == pieces.size - 1) { at = 0; stopSelf() } }
            @Deprecated("") override fun onError(id: String) = onError(id, 0)
            override fun onError(id: String, code: Int) = heard(id) { mute("error $code") }
        })
        if (getSystemService(AudioManager::class.java).requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return stopSelf()
        speak(at)
    }

    private fun heard(id: String, then: (Int) -> Unit) {
        main.post { val (run, n) = id.split(":").map { it.toInt() }; if (run == go && n >= 0 && voice != null) then(n) }
    }

    private fun speak(from: Int) {
        val voice = voice ?: return
        go++
        voice.stop()
        for (n in from until pieces.size) {
            if (n > from) voice.playSilentUtterance(if (pieces[n].first != pieces[n - 1].first) 900 else 250, TextToSpeech.QUEUE_ADD, "$go:-1")
            voice.speak(pieces[n].second, TextToSpeech.QUEUE_ADD, null, "$go:$n")
        }
    }

    private fun next() {
        val n = (at until pieces.size).firstOrNull { pieces[it].first != pieces[at].first }
        if (n == null) { at = 0; return stopSelf() }
        at = n
        tell()
        speak(n)
    }

    private fun mute(why: String) {
        Log.w("Feed", "voice: $why")
        Toast.makeText(this, R.string.no_voice, Toast.LENGTH_LONG).show()
        stopSelf()
    }

    /** Says on the widget and in the phone's player which story it is. */
    private fun tell() {
        val story = pieces[at].first
        now = story + 1 to titles.size
        session?.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, titles[story]).putString(MediaMetadata.METADATA_KEY_ARTIST, getString(R.string.briefing)).build())
        show()
        draw()
    }

    private fun show() = startForeground(1, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)

    private fun draw() { applicationContext.let { thread { Render.all(it) } } }

    private fun note(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("listen", getString(R.string.listen), NotificationManager.IMPORTANCE_LOW))
        fun key(icon: Int, name: Int, what: String) = Notification.Action.Builder(Icon.createWithResource(this, icon), getString(name), tap(this, what)).build()
        return Notification.Builder(this, "listen").setSmallIcon(R.drawable.listen).setContentTitle(pieces.getOrNull(at)?.let { titles[it.first] } ?: getString(R.string.briefing))
            .setContentText(getString(R.string.briefing)).setOngoing(true).setVisibility(Notification.VISIBILITY_PUBLIC).setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(key(R.drawable.pause, R.string.pause, TOGGLE)).addAction(key(R.drawable.next, R.string.next, NEXT))
            .setStyle(Notification.MediaStyle().setMediaSession(session?.sessionToken).setShowActionsInCompactView(0, 1)).build()
    }

    override fun onDestroy() {
        left = if (at == 0) null else pieces.getOrNull(at)
        now = null
        voice?.run { stop(); shutdown() }
        voice = null
        getSystemService(AudioManager::class.java).abandonAudioFocusRequest(focus)
        if (session != null) unregisterReceiver(unplugged)
        session?.release()
        draw()
    }

    companion object {
        const val TOGGLE = "toggle"
        const val NEXT = "next"
        private var left: Pair<Int, String>? = null                   // where it was paused
        @Volatile var now: Pair<Int, Int>? = null; private set        // the story being read, of how many

        fun tap(ctx: Context, what: String): PendingIntent = PendingIntent.getForegroundService(ctx, 0, Intent(ctx, Listen::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE)
    }
}
