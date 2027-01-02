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
import android.util.Log
import android.widget.Toast
import kotlin.concurrent.thread

/** The player of the briefing: on the widget, in the notifications, on the lock screen and for the keys of a headset. */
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
    private val answers = Answers({ tell() }, { finish() }, { why -> Log.w("Feed", "voice: $why"); if (voice is Recording) spare() else mute() })
    private val awake by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "feed:listen").apply { setReferenceCounted(false) } }
    private var voice: Voice? = null
    private var silence: AudioTrack? = null
    private var session: MediaSession? = null
    private var pieces: List<Pair<Int, String>> = emptyList()
    private var titles: List<String> = emptyList()
    private var playing = false
    private var yielded = false
    private var at = 0L           // the place while nothing is read, in ms
    private val track get() = voice?.track

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        val what = intent?.action ?: TOGGLE
        val fresh = session == null
        if (fresh && what != CLOSE) begin()
        show()   // due after every start, even one that ends it
        if (what == CLOSE || voice == null) stopSelf()
        else when {
            what.startsWith(STORY) -> { what.removePrefix(STORY).toInt().let { n -> track?.let { if (n < it.stories) seek(it.start(n)) } }; if (!playing) play() }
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
                override fun onSeekTo(ms: Long) = seek(ms)
                override fun onFastForward() = skip(SKIP)
                override fun onRewind() = skip(-SKIP)
                override fun onCustomAction(what: String, extras: Bundle?) = skip(if (what == BACK) -SKIP else SKIP)
            }, main)
            isActive = true
        }
        registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        val stories = Store.look(this) { s -> Store.briefing(this).filter { x -> s.votes.none { it.url == x.url && it.v < 0 } } }
        if (stories.isEmpty()) return
        titles = stories.map { it.title }
        pieces = Logic.spoken(stories, getString(R.string.watch))
        val known = Store.records(this)
        val records = titles.map { known[it] }
        voice = Track.recorded(pieces, records)?.let { Recording(applicationContext, it, records.mapNotNull { r -> r?.file }, sound, main, answers) } ?: phone()
        Log.i("Feed", "read by " + if (voice is Recording) "the recording" else "the phone")
        Store.look(this) { s -> place(s.place, s.letter) }
    }

    private fun phone() = PhoneVoice(applicationContext, pieces, Store.look(this) { it.pace }, sound, main, answers)

    private fun place(text: String, letter: Int) {
        val n = pieces.indexOfFirst { it.second == text }
        at = if (n < 0) 0 else track!!.ms(n, letter.coerceIn(0, text.length))
    }

    /** The recording does not come, so the phone's voice goes on from the same words. */
    private fun spare() {
        val (n, letter) = track!!.spot(ms())
        voice?.close()
        voice = phone()
        at = track!!.ms(n, letter)
        if (playing) voice?.read(at)
        tell()
    }

    private fun ms() = if (playing) voice?.ms() ?: at else at

    private fun play() {
        if (voice == null || playing) return
        if (getSystemService(AudioManager::class.java).requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return tell()
        playing = true
        yielded = false
        claim()
        awake.acquire(2 * 3600_000L)
        main.removeCallbacks(close)
        voice?.read(at)
        tell()
        main.removeCallbacks(tick)
        main.postDelayed(tick, TICK)
    }

    /** The phone's voice sounds from an app of its own. Android sends the keys of a headset to the app that sounded last, so this one plays a moment of silence. */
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
        at = ms()
        playing = false
        voice?.stop()
        awake.release()
        keep()
        main.postDelayed(close, 10 * 60_000L)
        tell()
    }

    private val close = Runnable { stopSelf() }

    private fun finish() {
        playing = false
        at = 0
        stopSelf()
    }

    private fun seek(to: Long) {
        at = to.coerceIn(0, track?.length ?: 0)
        if (playing) voice?.read(at) else keep()
        tell()
    }

    private fun skip(by: Long) = (ms() + by).let { if (it >= (track?.length ?: 0)) finish() else seek(it) }

    private fun next() { track?.let { t -> (t.story(ms()) + 1).let { if (it == t.stories) finish() else seek(t.start(it)) } } }

    /** To the start of this story, or of the one before if this one has just begun. */
    private fun previous() { track?.let { t -> t.story(ms()).let { seek(t.start(if (ms() - t.start(it) > 3000) it else (it - 1).coerceAtLeast(0))) } } }

    private fun mute() {
        Toast.makeText(this, R.string.no_voice, Toast.LENGTH_LONG).show()
        stopSelf()
    }

    /** Remembers the place by its words, which hold for any voice. */
    private fun keep() = track?.spot(at)?.let { (n, letter) -> Store.edit(this) { it.place = if (at == 0L) "" else pieces[n].second; it.letter = letter } }

    private val tick = object : Runnable {
        override fun run() {
            if (!playing) return
            if (getSystemService(PowerManager::class.java).isInteractive) draw()
            main.postDelayed(this, TICK)
        }
    }

    private fun draw() {
        val track = track ?: return
        val ms = ms()
        val story = track.story(ms)
        val first = now == null
        now = Now(track, story, titles[story], ms, playing)
        applicationContext.let { thread { if (first) Render.all(it) else Render.tick(it) } }
    }

    /** Says on the widget and in the phone's player where it is. */
    private fun tell() {
        val track = track ?: return
        val ms = ms()
        session?.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, titles[track.story(ms)]).putString(MediaMetadata.METADATA_KEY_ARTIST, getString(R.string.briefing))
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
        return Notification.Builder(this, "listen").setSmallIcon(R.drawable.listen).setContentTitle(track?.let { titles[it.story(ms())] } ?: getString(R.string.briefing))
            .setContentText(getString(R.string.briefing)).setVisibility(Notification.VISIBILITY_PUBLIC).setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(key(R.drawable.previous, R.string.previous, PREVIOUS)).addAction(key(R.drawable.back, R.string.back, BACK))
            .addAction(if (playing) key(R.drawable.pause, R.string.pause, TOGGLE) else key(R.drawable.play, R.string.play, TOGGLE))
            .addAction(key(R.drawable.ahead, R.string.ahead, AHEAD)).addAction(key(R.drawable.next, R.string.next, NEXT))
            .setStyle(Notification.MediaStyle().setMediaSession(session?.sessionToken).setShowActionsInCompactView(1, 2, 3)).build()
    }

    override fun onDestroy() {
        at = ms()
        playing = false
        keep()
        main.removeCallbacksAndMessages(null)
        now = null
        voice?.close()
        voice = null
        awake.release()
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
