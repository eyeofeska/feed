package io.github.eyeofeska.feed

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** All that the app remembers. Votes live only here, on the phone. */
class State(
    var plan: String = "",                  // which list the 12 came from
    var day: List<Story> = emptyList(),
    var past: List<String> = emptyList(),   // shown on earlier days
    var votes: List<Vote> = emptyList(),    // newest first
    var undo: String? = null,
    var tab: String = "",                   // "" is For you
    var open: String? = null,
    var updated: Long = 0,                  // seconds
    var picksAt: Long = 0,                  // of the list in use, 0 if votes and dates decide
    var trouble: String = "",               // why the last refresh failed: none, saver, wait, github or a status code
    var ground: Int = 35,                   // percent
    var viaActivity: Boolean = false,       // see TapReceiver
    var version: Int = 0,                   // of the app that last refreshed
    var saved: List<Story> = emptyList(),   // newest first, whole, since the lists forget them
    var opened: List<String> = emptyList(), // urls, newest first
    var folded: List<String> = emptyList(), // in the briefing, which is open otherwise
    var place: String = "",                 // the piece of the briefing at which reading aloud was paused,
    var letter: Int = 0,                    // and how far into it
    var pace: Double = 15.0,                // letters a second, as this phone's voice reads
    var leaving: String? = null,            // taken off the Saved list, but still there with its Undo
) {
    /** What was taken off the Saved list goes for good. */
    fun settle() {
        saved = saved.filter { it.url != leaving }
        leaving = null
    }

    fun mark(url: String) { opened = (listOf(url) + (opened - url)).take(300) }

    @Transient var more = 0                 // how often "10 more" was tapped in this tab
    @Transient var loading = false          // not kept: a killed refresh must not spin for ever

    fun json(): JSONObject = JSONObject().put("plan", plan).put("day", JSONArray(day.map { it.json() })).put("past", JSONArray(past)).put("votes", JSONArray(votes.map { it.json() }))
        .put("undo", undo).put("tab", tab).put("open", open).put("updated", updated).put("picksAt", picksAt).put("trouble", trouble).put("ground", ground).put("viaActivity", viaActivity).put("version", version)
        .put("saved", JSONArray(saved.map { it.json() })).put("leaving", leaving).put("place", place).put("letter", letter).put("pace", pace).put("opened", JSONArray(opened)).put("folded", JSONArray(folded))

    companion object {
        fun of(o: JSONObject) = State(o.optString("plan"), o.getJSONArray("day").objects().map(Story::of), o.getJSONArray("past").let { a -> (0 until a.length()).map(a::getString) },
            o.getJSONArray("votes").objects().map(Vote::of), o.optString("undo").ifEmpty { null }, o.optString("tab"), o.optString("open").ifEmpty { null },
            o.optLong("updated"), o.optLong("picksAt"), o.optString("trouble"), o.optInt("ground", 35), o.optBoolean("viaActivity"), o.optInt("version"),
            o.optJSONArray("saved")?.objects().orEmpty().map(Story::of), o.optJSONArray("opened").texts(), o.optJSONArray("folded").texts(), o.optString("place"), o.optInt("letter"), o.optDouble("pace", 15.0), o.optString("leaving").ifEmpty { null })
    }
}

object Store {
    private var state: State? = null
    private var feed: List<Story>? = null
    private var picks: Picks? = null

    @Synchronized
    fun <T> edit(ctx: Context, change: (State) -> T): T {
        val s = read(ctx)
        return change(s).also { save(File(ctx.filesDir, "state.json"), s.json().toString().toByteArray()) }
    }

    @Synchronized
    fun <T> look(ctx: Context, see: (State) -> T): T = see(read(ctx))

    private fun read(ctx: Context) = state ?: run {
        val file = File(ctx.filesDir, "state.json")
        (if (file.exists()) runCatching { State.of(JSONObject(file.readText())) }.getOrNull() else null) ?: State()
    }.also { state = it }

    @Synchronized
    fun feed(ctx: Context): List<Story> = feed ?: runCatching { Logic.feed(Net.file(ctx, "feed.json").readText()) }.getOrDefault(emptyList()).also { if (it.isNotEmpty()) feed = it }

    /** Claude's list, as long as it is fresh enough to serve. */
    @Synchronized
    fun picks(ctx: Context): Picks? {
        val now = System.currentTimeMillis() / 1000
        val file = Net.file(ctx, "picks.json")
        if (picks == null && file.exists()) picks = runCatching { Logic.picks(file.readText(), feed(ctx), now) }.getOrNull()
        return picks?.takeIf { it.at >= now - Logic.OLD }
    }

    /** The recordings of today's briefing, by title. */
    fun records(ctx: Context): Map<String, Record> = picks(ctx)?.let { p -> runCatching { Record.read(Net.file(ctx, "voice.json").readText(), p.at) }.getOrNull() }.orEmpty()

    /** The stories of today's briefing. */
    @Synchronized
    fun briefing(ctx: Context): List<Story> = picks(ctx)?.let { p -> feed(ctx).associateBy { it.url }.let { known -> p.today.map { it.story(p.at, known) } } }.orEmpty()

    @Synchronized
    fun forget() { feed = null; picks = null }

    /** Whole or not at all, so that a phone that dies in between keeps the votes. */
    fun save(file: File, bytes: ByteArray) {
        val part = File.createTempFile("part", null, file.parentFile)
        part.writeBytes(bytes)
        if (!part.renameTo(file)) part.delete()
    }
}
