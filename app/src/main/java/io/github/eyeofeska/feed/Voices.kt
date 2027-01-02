package io.github.eyeofeska.feed

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import kotlin.concurrent.thread

/** Something that reads a track aloud from any time on. All calls and answers are on the main thread. */
interface Voice {
    val track: Track
    fun read(from: Long)
    fun stop()
    fun close()

    /** The time by now, while it reads. */
    fun ms(): Long
}

/** What a voice says back: it has come to another piece, to the end, or cannot go on. */
class Answers(val moved: () -> Unit, val end: () -> Unit, val fail: (String) -> Unit)

/** The briefing as it was recorded on GitHub, a file for each story. */
class Recording(private val ctx: Context, override val track: Track, private val files: List<String>, private val sound: AudioAttributes, private val main: Handler, private val answers: Answers) : Voice {
    private var player: MediaPlayer? = null
    private var story = 0
    private var from = 0L       // stands until the player runs
    private var running = false
    private var go = 0

    init { thread { files.forEach { Net.loadVoice(ctx, it) } } }   // the next story is there before its turn

    override fun read(from: Long) {
        stop()
        this.from = from
        story = track.story(from)
        val run = go
        thread {
            val there = Net.loadVoice(ctx, files[story])
            main.post { if (run == go) { if (there) begin() else answers.fail("no recording") } }
        }
    }

    private fun begin() {
        val run = go
        val p = MediaPlayer()
        player = p
        try {
            p.setAudioAttributes(sound)
            p.setDataSource(Net.voice(ctx, files[story]).path)
            p.setOnErrorListener { _, what, extra -> if (run == go) answers.fail("player $what $extra"); true }
            p.setOnCompletionListener { if (run == go) { if (story + 1 < track.stories) { read(track.start(story + 1)); answers.moved() } else answers.end() } }
            p.setOnSeekCompleteListener { if (run == go && !running) { p.start(); running = true; answers.moved() } }
            p.prepare()
            p.seekTo(from - track.start(story), MediaPlayer.SEEK_CLOSEST)
        } catch (e: Exception) {
            Log.w("Feed", "recording", e)
            Net.voice(ctx, files[story]).delete()   // a damaged file is fetched anew next time
            answers.fail("damaged recording")
        }
    }

    override fun stop() {
        go++
        player?.release()
        player = null
        running = false
    }

    override fun ms() = player?.takeIf { running }?.let { track.start(story) + it.currentPosition } ?: from

    override fun close() = stop()
}

/** The phone's own voice, for a briefing without recordings. */
class PhoneVoice(private val ctx: Context, private val pieces: List<Pair<Int, String>>, private var pace: Double, private val sound: AudioAttributes, private val main: Handler, private val answers: Answers) : Voice {
    override val track = Track.reckoned(pieces, pace)
    private var ready = false
    private var wanted = false
    private var go = 0            // counts the starts, so that the end of a piece that was cut off says nothing
    private var piece = 0         // the place: this piece
    private var letter = 0        // from this letter on
    private var since = 0L        // when that letter was spoken, 0 while the voice has not begun
    private var exact = false     // whether the voice tells each word. Else the place is reckoned from the time
    private var read = 0          // letters and time of whole pieces, which give the pace of this voice
    private var took = 0L
    private val voice: TextToSpeech = TextToSpeech(ctx) { ok -> main.post { if (ok == TextToSpeech.SUCCESS) prepare() else answers.fail("no engine: $ok") } }

    private fun prepare() {
        val own = Locale.getDefault()
        val can = listOfNotNull(own.takeIf { it.language == "en" }, Locale.US, Locale.UK).any { voice.setLanguage(it) >= TextToSpeech.LANG_AVAILABLE }   // the briefing is in English
        if (!can) return answers.fail("no English")
        voice.setAudioAttributes(sound)
        voice.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = heard(id) { n, from -> piece = n; letter = from; since = SystemClock.elapsedRealtime(); exact = false; answers.moved() }
            override fun onRangeStart(id: String, start: Int, end: Int, frame: Int) = heard(id) { n, from -> exact = true; piece = n; letter = from + start }
            override fun onDone(id: String) = heard(id) { n, from ->
                if (from == 0) { read += pieces[n].second.length; took += SystemClock.elapsedRealtime() - since }
                if (n == pieces.size - 1) answers.end()
            }
            @Deprecated("") override fun onError(id: String) = onError(id, 0)
            override fun onError(id: String, code: Int) = heard(id) { _, _ -> answers.fail("error $code") }
        })
        ready = true
        if (wanted) speak()
    }

    /** What the voice reports of the run that is on, on the main thread. */
    private fun heard(id: String, then: (Int, Int) -> Unit) {
        main.post { val (run, n, from) = id.split(":").map { it.toInt() }; if (run == go && n >= 0) then(n, from) }
    }

    override fun read(from: Long) {
        track.spot(from).let { piece = it.first; letter = it.second }
        wanted = true
        if (ready) speak()
    }

    private fun speak() {
        go++
        since = 0
        exact = false
        voice.stop()
        for (n in piece until pieces.size) {
            val from = if (n == piece) letter else 0
            if (n > piece) voice.playSilentUtterance(Track.pause(pieces, n), TextToSpeech.QUEUE_ADD, "$go:-1:0")
            voice.speak(pieces[n].second.substring(from), TextToSpeech.QUEUE_ADD, null, "$go:$n:$from")
        }
    }

    override fun stop() {
        go++
        wanted = false
        voice.stop()
    }

    override fun ms(): Long {
        val start = track.ms(piece, letter)
        return if (exact || since == 0L) start else (start + SystemClock.elapsedRealtime() - since).coerceAtMost(track.ms(piece, pieces[piece].second.length))
    }

    override fun close() {
        stop()
        voice.shutdown()
        if (read > 600 && took > 0) Store.edit(ctx) { it.pace = (read * 1000.0 / took).coerceIn(8.0, 30.0) }
    }
}
