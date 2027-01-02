package io.github.eyeofeska.feed

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

/** What is read, and which 12 stories are shown. No Android in here, so that it can be tested alone. */

data class Story(
    val url: String,
    val title: String,
    val at: Long,               // seconds
    val source: String,         // id in feed.json
    val name: String,
    val topic: String,
    val visual: Boolean = false,
    val rare: Boolean = false,
    val filler: Boolean = false,
    val key: String = "",       // names img/KEY.jpg and full/KEY.jpg
    val pic: Boolean = false,
    val full: Boolean = false,  // the whole infographic is there
    val blurb: String = "",
    val teaser: String = "",
    val rank: Int = 0,          // Claude's, 1 is best. 0: Claude did not pick it
    val points: List<String> = emptyList(),   // the substance, where Claude could read the whole article
    val watch: String = "",
    val sources: List<Pair<String, String>> = emptyList(),   // name, url: only a story of the briefing has them
) {
    val brief get() = url.startsWith(BRIEF)
    val news get() = topic == "world" && !visual
    val trump get() = TRUMP.containsMatchIn(title)

    fun json(): JSONObject = JSONObject().put("url", url).put("title", title).put("at", at).put("source", source).put("name", name).put("topic", topic)
        .put("visual", visual).put("rare", rare).put("filler", filler).put("key", key).put("pic", pic).put("full", full).put("blurb", blurb).put("teaser", teaser).put("rank", rank)
        .put("points", JSONArray(points)).put("watch", watch)
        .put("sources", JSONArray(sources.map { (name, url) -> JSONObject().put("name", name).put("url", url) }))

    companion object {
        const val BRIEF = "brief:"
        private val TRUMP = Regex("\\btrump", RegexOption.IGNORE_CASE)
        fun of(o: JSONObject) = Story(o.getString("url"), o.getString("title"), o.getLong("at"), o.getString("source"), o.getString("name"), o.getString("topic"),
            o.optBoolean("visual"), o.optBoolean("rare"), o.optBoolean("filler"), o.optString("key"), o.optBoolean("pic"), o.optBoolean("full"), o.optString("blurb"), o.optString("teaser"), o.optInt("rank"),
            o.optJSONArray("points").texts(), o.optString("watch"), links(o))
    }
}

/** [why] of a vote down: ONE, SOURCE or TOPIC. Votes up have none, nor have votes of versions before 1.5, which count against all three. */
data class Vote(val url: String, val v: Int, val title: String, val source: String, val topic: String, val why: String = "") {
    fun json(): JSONObject = JSONObject().put("url", url).put("v", v).put("title", title).put("source", source).put("topic", topic).put("why", why)

    companion object {
        const val ONE = "one"
        const val SOURCE = "source"
        const val TOPIC = "topic"
        fun of(o: JSONObject) = Vote(o.getString("url"), o.getInt("v"), o.getString("title"), o.getString("source"), o.getString("topic"), o.optString("why"))
    }
}

/** A story of the day's world briefing, put together from several publications. */
data class Brief(val title: String, val points: List<String>, val watch: String, val sources: List<Pair<String, String>>) {   // name, url
    /** As a story, so that it can be voted on, saved and shared like the others. It belongs to a publication only if it rests on that one alone. */
    fun story(at: Long, feed: Map<String, Story>): Story {
        val known = sources.mapNotNull { feed[it.second] }
        return Story(Story.BRIEF + title, title, at, known.singleOrNull()?.source?.takeIf { sources.size == 1 } ?: "", sources.joinToString(", ") { it.first }, known.firstOrNull()?.topic ?: "today",
            points = points, watch = watch, sources = sources)
    }
}

/** Claude's list of the day. */
class Picks(val at: Long, val stories: List<Story>, val today: List<Brief> = emptyList())

fun links(o: JSONObject): List<Pair<String, String>> = o.optJSONArray("sources")?.objects().orEmpty().map { it.optString("name").trim().take(40) to it.optString("url") }
    .filter { (name, url) -> name.isNotEmpty() && url.startsWith("https://") }

fun JSONArray?.texts(): List<String> = if (this == null) emptyList() else (0 until length()).mapNotNull { opt(it) as? String }
fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

/** The sound file of one story of the briefing, with the time at which each of its pieces starts. */
class Record(val title: String, val file: String, val ms: Long, val starts: List<Long>) {
    companion object {
        /** The recordings that belong to the list of that time, by title. */
        fun read(text: String, at: Long): Map<String, Record> = JSONObject(text).takeIf { it.optLong("at") == at }?.optJSONArray("stories")?.objects().orEmpty().mapNotNull { o ->
            val starts = o.optJSONArray("starts") ?: return@mapNotNull null
            Record(o.optString("title"), o.optString("file"), o.optLong("ms"), (0 until starts.length()).map { starts.optLong(it) })
        }.filter { it.file.matches(Regex("v/[0-9a-f]+\\.ogg")) && it.ms > 0 }.associateBy { it.title }
    }
}

/** The briefing as one track: its pieces, when each starts and how long it takes, in ms. */
class Track private constructor(val pieces: List<Pair<Int, String>>, private val starts: List<Long>, private val spans: List<Long>, val length: Long) {
    val stories = (pieces.lastOrNull()?.first ?: -1) + 1

    fun ms(piece: Int, letter: Int) = starts[piece] + spans[piece] * letter / pieces[piece].second.length

    private fun piece(ms: Long) = starts.indexOfLast { it <= ms }.coerceAtLeast(0)
    fun story(ms: Long) = pieces[piece(ms)].first

    /** The piece and the start of its word at a time. */
    fun spot(ms: Long): Pair<Int, Int> {
        val n = piece(ms)
        return n to word(n, ((ms - starts[n]).coerceAtLeast(0) * pieces[n].second.length / spans[n].coerceAtLeast(1)).toInt())
    }

    private fun word(piece: Int, letter: Int) = pieces[piece].second.let { it.lastIndexOf(' ', letter.coerceIn(0, it.length - 1) - 1) + 1 }

    fun start(story: Int) = starts[pieces.indexOfFirst { it.first == story }]

    /** How much of a story lies behind, in percent. */
    fun done(story: Int, ms: Long): Int {
        val to = if (story + 1 < stories) start(story + 1) else length
        return ((ms - start(story)) * 100 / (to - start(story)).coerceAtLeast(1)).coerceIn(0, 100).toInt()
    }

    companion object {
        /** The silence before a piece when the phone's voice reads. */
        fun pause(pieces: List<Pair<Int, String>>, n: Int) = if (n == 0) 0L else if (pieces[n].first != pieces[n - 1].first) 900L else 250L

        /** For the phone's voice, which does not say how long it will take: the times follow from its [pace], in letters a second. */
        fun reckoned(pieces: List<Pair<Int, String>>, pace: Double): Track {
            var ms = 0L
            val spans = pieces.map { (it.second.length * 1000 / pace).toLong() }
            val starts = pieces.indices.map { n -> ms += pause(pieces, n); ms.also { ms += spans[n] } }
            return Track(pieces, starts, spans, ms)
        }

        /** For recordings, with their true times. Null unless there is a fitting one for every story. */
        fun recorded(pieces: List<Pair<Int, String>>, records: List<Record?>): Track? {
            val own = pieces.groupBy { it.first }
            if (records.size != own.size || records.withIndex().any { (n, r) -> r == null || r.starts.size != own[n]?.size || r.starts.zipWithNext().any { (a, b) -> b <= a } || r.starts.last() >= r.ms }) return null
            val before = records.filterNotNull().runningFold(0L) { sum, r -> sum + r.ms }
            val starts = records.filterNotNull().flatMapIndexed { n, r -> r.starts.map { before[n] + it } }
            return Track(pieces, starts, starts.mapIndexed { n, from -> (starts.getOrNull(n + 1) ?: before.last()) - from }, before.last())
        }
    }
}

object Logic {
    const val PICKS = 12
    const val HELD = 8                                                                          // of these, at most so many were shown before, while there are new ones
    const val PER_TOPIC = 10
    const val VISUALS = 5
    const val OLD = 36 * 3600L                                                                  // Claude's list serves this long
    val LEAST = mapOf("world" to 3, "land" to 2, "architecture" to 2, "tech" to 1, "hopeful" to 1) // world: news, not infographics
    private val KEY = Regex("[0-9a-f]{12}")

    fun feed(text: String): List<Story> {
        val d = JSONObject(text)
        val sources = d.getJSONObject("sources")
        return d.getJSONArray("items").objects().mapNotNull { x ->
            val source = x.optString("source")
            val s = sources.optJSONObject(source) ?: return@mapNotNull null
            val url = x.optString("url")
            val title = tidy(x, "title", 200)
            if (!url.startsWith("https://") || title.isEmpty()) return@mapNotNull null
            val key = x.optString("key").takeIf(KEY::matches) ?: ""
            Story(url, title, x.optLong("at"), source, s.optString("name", source), s.optString("topic"), s.optInt("visual") == 1, s.optInt("place") == 1, x.optInt("filler") == 1,
                key, key != "" && x.optInt("pic") == 1, key != "" && (x.optJSONArray("full")?.optInt(0) ?: 0) > 0, tidy(x, "blurb", 400))
        }
    }

    /** Joins Claude's list with feed.json, which knows the pictures. Null if the list is no use now. */
    fun picks(text: String, feed: List<Story>, now: Long): Picks? {
        val d = JSONObject(text)
        val at = d.optLong("at")
        if (at < now - OLD) return null
        val byUrl = feed.associateBy { it.url }
        val byKey = feed.filter { it.key != "" }.associateBy { it.key }
        val bySource = feed.associateBy { it.source }
        val stories = d.optJSONArray("items")?.objects().orEmpty().mapIndexedNotNull { n, x ->
            val source = x.optString("source")
            val url = x.optString("url")
            val title = tidy(x, "title", 200)
            val key = x.optString("key").takeIf(KEY::matches) ?: ""
            val known = byUrl[url] ?: byKey[key]
            val sister = bySource[source]
            if (!url.startsWith("https://") || title.isEmpty() || (known == null && sister == null)) return@mapIndexedNotNull null
            val base = known ?: Story(url, title, x.optLong("published"), source, sister!!.name, sister.topic, sister.visual, sister.rare, key = key, pic = key != "")
            base.copy(title = title, blurb = tidy(x, "summary", 700).ifEmpty { base.blurb }, teaser = tidy(x, "teaser", 160).removeSuffix("."), rank = x.optInt("rank", n + 1).coerceAtLeast(1), points = points(x), watch = tidy(x, "watch", 300))
        }.distinctBy { it.url }.sortedBy { it.rank }
        val today = d.optJSONArray("today")?.objects().orEmpty().map { x ->
            Brief(tidy(x, "title", 200), points(x), tidy(x, "watch", 300), links(x))
        }.filter { it.title.isNotEmpty() && it.points.isNotEmpty() }.distinctBy { it.title }.take(10)
        return if (stories.isEmpty() && today.isEmpty()) null else Picks(at, stories, today)
    }

    private fun points(x: JSONObject) = x.optJSONArray("points").texts().map { clean(it, 300) }.filter { it.isNotEmpty() }.take(7)

    private fun tidy(o: JSONObject, name: String, max: Int) = if (o.isNull(name)) "" else clean(o.optString(name), max)
    private fun clean(text: String, max: Int) = text.replace(Regex("\\s+"), " ").trim().take(max)

    /** What the votes say of a story: its publication most, its topic a little, and the words of its title. */
    class Taste(votes: List<Vote>) {
        private val sources = HashMap<String, Int>()
        private val topics = HashMap<String, Int>()
        private val words = HashMap<String, Int>()

        init {
            for (v in votes) {   // newest first
                if (v.why == Vote.ONE) continue   // says nothing of other stories
                if (v.why != Vote.TOPIC) sources.merge(v.source, v.v) { a, b -> (a + b).coerceIn(-4, 4) }
                if (v.why == Vote.SOURCE) continue
                topics.merge(v.topic, v.v) { a, b -> (a + b).coerceIn(-4, 4) }
                for (w in wordsOf(v.title)) words.merge(w, v.v) { a, b -> (a + b).coerceIn(-3, 3) }
            }
        }

        fun of(x: Story) = (sources[x.source] ?: 0) * 0.8 + (topics[x.topic] ?: 0) * 0.3 + (wordsOf(x.title).sumOf { words[it] ?: 0 } * 0.4).coerceIn(-1.6, 1.6)

        private fun wordsOf(title: String) = title.lowercase().split(Regex("[^\\p{L}]+")).filter { it.length > 4 && it !in COMMON }.map { it.removeSuffix("s") }.toSet()
    }

    private val COMMON = setOf("about", "after", "again", "against", "being", "could", "first", "their", "there", "these", "those", "through", "under", "where", "which", "while", "world", "would", "years", "still", "other", "should", "before", "between", "people")

    /** Each further story of one publication stands lower, so that no loud one drowns the rest. */
    fun ranked(items: List<Story>, votes: List<Vote>, now: Long): List<Story> {
        val taste = Taste(votes)
        val nth = HashMap<String, Int>()
        return items.map { x ->
            val n = nth.merge(x.source, 1, Int::plus)!!
            val age = if (x.rank > 0) x.rank * 0.15 else min(4.0, (now - x.at) / 86400.0 * (if (x.news) 0.8 else 0.15))
            x to taste.of(x) - age - n * 0.9 - (if (x.filler) 5 else 0)
        }.sortedByDescending { it.second }.map { it.first }
    }

    /** The mix holds, whatever the lists say. [kept] stays, then the best of [wanted], then of [rest]. [known]: shown before. */
    fun compose(wanted: List<Story>, rest: List<Story>, kept: List<Story> = emptyList(), known: (Story) -> Boolean = { false }): List<Story> {
        val out = kept.toMutableList()
        fun fits(x: Story) = out.none { it.url == x.url } && out.count { it.source == x.source } < 2 && !(x.trump && out.any { it.trump }) && !(x.visual && out.any { it.visual })
        fun fill(n: Int, test: (Story) -> Boolean) {
            var left = n
            for (x in wanted + rest) if (left > 0 && out.size < PICKS && test(x) && fits(x)) { out += x; left-- }
        }
        for ((topic, least) in LEAST) {
            val mine = { x: Story -> if (topic == "world") x.news else x.topic == topic }
            fill(least - out.count(mine), mine)
        }
        // Claude's own order decides the rest, but news may take at most one place more than its share
        fill(1) { it.news && it.rank > 0 && !known(it) }
        fill(PICKS) { !it.news }
        fill(PICKS) { true }
        return spread(kept, out.drop(kept.size).sortedBy { x -> wanted.indexOfFirst { it.url == x.url }.let { if (it < 0) 999 else it } })
    }

    /** Puts [more] behind [first], with no 2 of a topic in a row if it can be helped. */
    private fun spread(first: List<Story>, more: List<Story>): List<Story> {
        val left = more.toMutableList()
        val row = first.toMutableList()
        while (left.isNotEmpty()) row += left.removeAt(left.indexOfFirst { it.topic != row.lastOrNull()?.topic }.coerceAtLeast(0))
        return row
    }

    /** The best of what was shown before, as far as the mix can still be met with what is added. */
    private fun hold(seen: List<Story>): List<Story> {
        val out = mutableListOf<Story>()
        for (x in seen) {
            if (out.size == HELD) break
            val with = out + x
            val missing = LEAST.entries.sumOf { (topic, least) -> (least - with.count { if (topic == "world") it.news else it.topic == topic }).coerceAtLeast(0) }
            if (missing <= PICKS - with.size && with.count { it.source == x.source } <= 2 && with.count { it.trump } <= 1 && with.count { it.visual } <= 1 && with.count { it.news } <= LEAST.getValue("world") + 1) out += x
        }
        return out
    }

    /**
     * The day's 12. What Claude keeps on the list for days may stay that long, voted up or not, but new stories get their places and stand first.
     * A story voted down is out, and so is one that is not on the list and was voted on or shown on an earlier day.
     */
    fun choose(picks: Picks?, feed: List<Story>, votes: List<Vote>, past: Set<String>, kept: List<Story>, now: Long): List<Story> {
        val voted = votes.map { it.url }.toSet()
        val down = votes.filter { it.v < 0 }.map { it.url }.toSet()
        fun known(x: Story) = x.url in voted || x.url in past
        val (seen, new) = ranked(picks?.stories.orEmpty().filter { !it.filler && it.url !in down }, votes, now).partition(::known)
        val rest = ranked(feed.filter { !it.filler && !known(it) }, votes, now)
        if (kept.isNotEmpty()) return compose(new + seen, rest, kept, ::known)
        val (old, fresh) = compose(new + seen, rest, hold(seen), ::known).partition(::known)
        return spread(spread(emptyList(), fresh), old)
    }

    /** A topic's own tab: the day's picks of that topic, then the best and newest others. */
    fun tab(topic: String, day: List<Story>, feed: List<Story>, votes: List<Vote>, undo: String?, now: Long, more: Int = 0): List<Story> {   // more: how often 10 more were asked for
        val down = votes.filter { it.v < 0 && it.url != undo }.map { it.url }.toSet()
        val mine = day.filter { it.topic == topic && it.url !in down }
        val had = mine.map { it.url }.toSet()
        val own = ranked(feed.filter { it.topic == topic && it.url !in had && it.url !in down }, votes, now)
        val turn = HashMap<String, Int>()
        val nth = own.associate { it.url to turn.merge(it.source, 1, Int::plus)!! }
        val keep = (own.filter { !it.visual }.take(PER_TOPIC * (1 + more)) + own.filter { it.rare && nth[it.url] == 1 } + own.filter { it.visual }.sortedBy { nth[it.url] }.take(VISUALS)).map { it.url }.toSet()
        var trump = day.any { it.trump }
        return mine + own.filter { it.url in keep }.filter { x -> !x.trump || (!trump).also { trump = true } }
    }

    /** Minutes to read the briefing, at 200 words a minute. */
    fun minutes(stories: List<Story>) = ((stories.sumOf { x -> (x.points + x.title + x.watch).sumOf { it.split(" ").count(String::isNotBlank) } } + 199) / 200).coerceAtLeast(1)

    /** The briefing as it is read aloud: a few words at a time, with the number of their story. */
    fun spoken(stories: List<Story>, watch: String): List<Pair<Int, String>> = stories.flatMapIndexed { n, x ->
        (listOf(x.title) + x.points + listOfNotNull(x.watch.takeIf { it.isNotEmpty() }?.let { "$watch $it" })).map { n to if (it.last().isLetterOrDigit()) "$it." else it }
    }

    fun forYou(day: List<Story>, votes: List<Vote>, undo: String?): List<Story> {
        val down = votes.filter { it.v < 0 && it.url != undo }.map { it.url }.toSet()
        return day.filter { it.url !in down }
    }
}
