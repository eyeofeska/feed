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
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.widget.Toast
import java.util.Locale
import kotlin.concurrent.thread

/** Reads the briefing aloud with the phone's own voice, and is its player: on the widget, in the notifications, on the lock screen and for the keys of a headset. */
class Listen : Service() {
    /** What the widget shows. */
    class Now(val track: Track, val story: Int, val title: String, val ms: Long, val playing: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(sound).setWillPauseWhenDucked(true).setOnAudioFocusChangeListener({ change ->
        if (change > 0) { if (yielded) play() }
        else if (playing) { halt(); yielded = change != AudioManager.AUDIOFOCUS_LOSS }   // after a call or a word from the navigation it goes on by itself
    }, main).build()
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) = pause()
    }
    private var voice: TextToSpeech? = null
    private var silence: AudioTrack? = null
    private var ready = false
    private var session: MediaSession? = null
    private var track = Track(emptyList(), 15.0)
    private var titles: List<String> = emptyList()
    private var playing = false
    private var yielded = false
    private var go = 0            // counts the starts, so that the end of a piece that was cut off says nothing
    private var piece = 0         // the place: this piece
    private var letter = 0        // from this letter on
    private var since = 0L        // when that letter was spoken, 0 while the voice has not begun
    private var exact = false     // whether the voice tells each word. Else the place is reckoned from the time
    private var pace = 15.0
    private var read = 0          // letters and time of whole pieces, which give the pace of this voice
    private var took = 0L

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        val what = intent?.action ?: TOGGLE
        val fresh = session == null
        if (fresh && what != CLOSE) begin()
        show()   // due after every start, even one that ends it
        if (what == CLOSE || track.pieces.isEmpty()) stopSelf()
        else when {
            what.startsWith(STORY) -> { what.removePrefix(STORY).toInt().let { if (it < track.stories) seek(track.first(it) to 0) }; if (!playing) play() }
            fresh -> play()
            what == TOGGLE -> if (playing) pause() else play()
            what == NEXT -> next()
            what == PREVIOUS -> previous()
            what == BACK -> skip(-SKIP)
            what == AHEAD -> skip(SKIP)
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        session = MediaSession(this, "Feed").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = play()
                override fun onPause() = pause()
                override fun onStop() = stopSelf()
                override fun onSkipToNext() = next()
                override fun onSkipToPrevious() = previous()
                override fun onSeekTo(ms: Long) = seek(track.spot(ms))
                override fun onFastForward() = skip(SKIP)
                override fun onRewind() = skip(-SKIP)
                override fun onCustomAction(what: String, extras: Bundle?) = skip(if (what == BACK) -SKIP else SKIP)
            }, main)
            isActive = true
        }
        registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        val stories = Store.look(this) { s ->
            pace = s.pace
            Store.briefing(this).filter { x -> s.votes.none { it.url == x.url && it.v < 0 } }
        }
        titles = stories.map { it.title }
        track = Track(Logic.spoken(stories, getString(R.string.watch)), pace)
        if (track.pieces.isEmpty()) return
        Store.look(this) { s ->
            piece = track.pieces.indexOfFirst { it.second == s.place }.coerceAtLeast(0)
            if (track.pieces[piece].second == s.place) letter = track.word(piece, s.letter)
        }
        voice = TextToSpeech(this) { ok -> main.post { if (ok == TextToSpeech.SUCCESS) prepare() else mute("no engine: $ok") } }
    }

    private fun prepare() {
        val voice = voice ?: return
        val own = Locale.getDefault()
        val can = listOfNotNull(own.takeIf { it.language == "en" }, Locale.US, Locale.UK).any { voice.setLanguage(it) >= TextToSpeech.LANG_AVAILABLE }   // the briefing is in English
        if (!can) return mute("no English")
        voice.setAudioAttributes(sound)
        voice.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = heard(id) { n, from -> moved(n, from) }
            override fun onRangeStart(id: String, start: Int, end: Int, frame: Int) = heard(id) { n, from -> exact = true; piece = n; letter = from + start }
            override fun onDone(id: String) = heard(id) { n, from ->
                if (from == 0) { read += track.pieces[n].second.length; took += SystemClock.elapsedRealtime() - since }
                if (n == track.pieces.size - 1) finish()
            }
            @Deprecated("") override fun onError(id: String) = onError(id, 0)
            override fun onError(id: String, code: Int) = heard(id) { _, _ -> mute("error $code") }
        })
        ready = true
        if (playing) speak()
    }

    /** What the voice reports of the run that is on, on the main thread. */
    private fun heard(id: String, then: (Int, Int) -> Unit) {
        main.post { val (run, n, from) = id.split(":").map { it.toInt() }; if (run == go && n >= 0 && voice != null) then(n, from) }
    }

    private fun moved(n: Int, from: Int) {
        piece = n
        letter = from
        since = SystemClock.elapsedRealtime()
        exact = false
        tell()
    }

    /** The place by now. */
    private fun spot(): Pair<Int, Int> = if (!playing || exact || since == 0L) piece to letter
        else piece to track.word(piece, letter + ((SystemClock.elapsedRealtime() - since) * pace / 1000).toInt())

    private fun play() {
        if (track.pieces.isEmpty() || playing) return
        if (getSystemService(AudioManager::class.java).requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return tell()
        playing = true
        yielded = false
        claim()
        main.removeCallbacks(close)
        speak()
        tell()
        main.removeCallbacks(tick)
        main.postDelayed(tick, TICK)
    }

    /** The voice sounds from an app of its own. Android sends the keys of a headset to the app that sounded last, so this one plays a moment of silence. */
    private fun claim() {
        runCatching {
            silence?.release()
            val quiet = ShortArray(4000)   // half a second
            silence = AudioTrack.Builder().setAudioAttributes(sound).setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(quiet.size * 2)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(8000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).build().apply { write(quiet, 0, quiet.size); play() }
        }.onFailure { Log.w("Feed", "silence", it) }
    }

    private fun pause() {
        halt()
        getSystemService(AudioManager::class.java).abandonAudioFocusRequest(focus)
    }

    /** Silence, but the place stays, here and for later. The player goes after a while, so that it is not in the way for ever. */
    private fun halt() {
        yielded = false
        if (!playing) return
        spot().let { piece = it.first; letter = track.word(it.first, it.second) }
        playing = false
        go++
        voice?.stop()
        keep()
        main.postDelayed(close, 10 * 60_000L)
        tell()
    }

    private val close = Runnable { stopSelf() }

    private fun finish() {
        piece = 0
        letter = 0
        stopSelf()
    }

    private fun speak() {
        go++
        since = 0
        exact = false
        val voice = voice?.takeIf { ready } ?: return
        voice.stop()
        for (n in piece until track.pieces.size) {
            val from = if (n == piece) letter else 0
            if (n > piece) voice.playSilentUtterance(track.pause(n), TextToSpeech.QUEUE_ADD, "$go:-1:0")
            voice.speak(track.pieces[n].second.substring(from), TextToSpeech.QUEUE_ADD, null, "$go:$n:$from")
        }
    }

    private fun seek(to: Pair<Int, Int>) {
        piece = to.first
        letter = to.second
        if (playing) speak() else keep()
        tell()
    }

    private fun ms() = spot().let { track.ms(it.first, it.second) }

    private fun skip(by: Long) = (ms() + by).let { if (it >= track.length) finish() else seek(track.spot(it)) }

    private fun next() = (track.pieces[piece].first + 1).let { if (it == track.stories) finish() else seek(track.first(it) to 0) }

    /** To the start of this story, or of the one before if this one has just begun. */
    private fun previous() {
        val story = track.pieces[piece].first
        seek(track.first(if (ms() - track.ms(track.first(story), 0) > 3000) story else (story - 1).coerceAtLeast(0)) to 0)
    }

    private fun mute(why: String) {
        Log.w("Feed", "voice: $why")
        Toast.makeText(this, R.string.no_voice, Toast.LENGTH_LONG).show()
        stopSelf()
    }

    private fun keep() = Store.edit(this) { s ->
        val start = piece == 0 && letter == 0
        s.place = if (start) "" else track.pieces[piece].second
        s.letter = letter
        if (read > 600 && took > 0) s.pace = (read * 1000.0 / took).coerceIn(8.0, 30.0)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!playing) return
            if (getSystemService(PowerManager::class.java).isInteractive) draw()
            main.postDelayed(this, TICK)
        }
    }

    private fun draw() {
        val story = track.pieces[piece].first
        val first = now == null
        now = Now(track, story, titles[story], ms(), playing)
        applicationContext.let { thread { if (first) Render.all(it) else Render.tick(it) } }
    }

    /** Says on the widget and in the phone's player where it is. */
    private fun tell() {
        val ms = ms()
        session?.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, titles[track.pieces[piece].first]).putString(MediaMetadata.METADATA_KEY_ARTIST, getString(R.string.briefing))
            .putLong(MediaMetadata.METADATA_KEY_DURATION, track.length).build())
        session?.setPlaybackState(PlaybackState.Builder().setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, ms, if (playing) 1f else 0f)
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND)
            .addCustomAction(BACK, getString(R.string.back), R.drawable.back).addCustomAction(AHEAD, getString(R.string.ahead), R.drawable.ahead).build())
        show()
        draw()
    }

    private fun show() = startForeground(1, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)

    private fun note(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("listen", getString(R.string.listen), NotificationManager.IMPORTANCE_LOW))
        fun key(icon: Int, name: Int, what: String) = Notification.Action.Builder(Icon.createWithResource(this, icon), getString(name), tap(this, what)).build()
        return Notification.Builder(this, "listen").setSmallIcon(R.drawable.listen).setContentTitle(track.pieces.getOrNull(piece)?.let { titles[it.first] } ?: getString(R.string.briefing))
            .setContentText(getString(R.string.briefing)).setVisibility(Notification.VISIBILITY_PUBLIC).setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(key(R.drawable.previous, R.string.previous, PREVIOUS)).addAction(key(R.drawable.back, R.string.back, BACK))
            .addAction(if (playing) key(R.drawable.pause, R.string.pause, TOGGLE) else key(R.drawable.play, R.string.play, TOGGLE))
            .addAction(key(R.drawable.ahead, R.string.ahead, AHEAD)).addAction(key(R.drawable.next, R.string.next, NEXT))
            .setStyle(Notification.MediaStyle().setMediaSession(session?.sessionToken).setShowActionsInCompactView(1, 2, 3)).build()
    }

    override fun onDestroy() {
        if (track.pieces.isNotEmpty()) {
            spot().let { piece = it.first; letter = it.second }
            keep()
        }
        playing = false
        go++
        main.removeCallbacksAndMessages(null)
        now = null
        voice?.run { stop(); shutdown() }
        voice = null
        silence?.release()
        getSystemService(AudioManager::class.java).abandonAudioFocusRequest(focus)
        if (session != null) unregisterReceiver(unplugged)
        session?.release()
        applicationContext.let { thread { Render.all(it) } }
    }

    companion object {
        const val TOGGLE = "toggle"
        const val PREVIOUS = "previous"
        const val NEXT = "next"
        const val BACK = "back"
        const val AHEAD = "ahead"
        const val CLOSE = "close"
        const val STORY = "story:"
        private const val SKIP = 15_000L
        private const val TICK = 2000L
        @Volatile var now: Now? = null; private set        // null: no player

        fun tap(ctx: Context, what: String): PendingIntent = PendingIntent.getForegroundService(ctx, 0, Intent(ctx, Listen::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE)
    }
}
