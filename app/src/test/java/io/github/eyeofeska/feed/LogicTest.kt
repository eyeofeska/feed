package io.github.eyeofeska.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LogicTest {
    private val now = 1_800_000_000L
    private val topics = listOf("architecture", "land", "tech", "hopeful", "world")

    private fun story(n: Int, topic: String = topics[n % 5], source: String = "$topic${n % 4}", rank: Int = 0, title: String = "Story number $n", visual: Boolean = false) =
        Story("https://x.org/$n", title, now - n * 3600L, source, source, topic, visual, rank = rank)

    private fun mixed(day: List<Story>) {
        assertEquals(12, day.size)
        assertEquals(12, day.map { it.url }.toSet().size)
        assertTrue(day.count { it.news } >= 3)
        for ((topic, n) in Logic.LEAST - "world") assertTrue(topic, day.count { it.topic == topic } >= n)
        assertTrue(day.groupBy { it.source }.values.all { it.size <= 2 })
        assertTrue(day.count { it.trump } <= 1)
        assertTrue(day.count { it.visual } <= 1)
    }

    @Test fun `the mix holds without a list from Claude`() = mixed(Logic.choose(null, (1..60).map { story(it) }, emptyList(), emptySet(), emptyList(), now))

    @Test fun `the mix holds when Claude's list is lopsided`() {
        val list = (1..40).map { story(it, "world", "w$it", it, "Trump says $it") }
        mixed(Logic.choose(Picks(now, list), (100..160).map { story(it) }, emptyList(), emptySet(), emptyList(), now))
    }

    @Test fun `at most one infographic`() {
        val list = (1..10).map { story(it, "world", "v$it", it, visual = true) } + (11..50).map { story(it, rank = it) }
        mixed(Logic.choose(Picks(now, list), emptyList(), emptyList(), emptySet(), emptyList(), now))
    }

    @Test fun `what was voted on or shown before stays out, unless Claude keeps it`() {
        val list = (1..60).map { story(it, rank = it) }
        val votes = listOf(Vote(list[0].url, 1, "a", "b", "c"))
        val day = Logic.choose(null, list, votes, setOf(list[1].url), emptyList(), now)
        assertFalse(day.any { it.url == list[0].url || it.url == list[1].url })
        assertFalse(Logic.choose(Picks(now, list), emptyList(), listOf(votes[0].copy(v = -1)), emptySet(), emptyList(), now).any { it.url == list[0].url })
    }

    @Test fun `votes move a publication`() {
        val list = listOf(story(1, "land", "a", 1), story(2, "land", "b", 2))
        assertEquals("a", Logic.ranked(list, emptyList(), now)[0].source)
        assertEquals("b", Logic.ranked(list, listOf(Vote("u", 1, "", "b", "land")), now)[0].source)
    }

    @Test fun `votes move a subject`() {
        val list = listOf(story(1, "tech", "a", 1, "Batteries get cheaper"), story(2, "tech", "b", 2, "A bamboo bridge"))
        assertEquals("b", Logic.ranked(list, listOf(Vote("u", 1, "Building with bamboo", "z", "land")), now)[0].source)
    }

    @Test fun `refresh keeps the day and fills only what was voted down`() {
        val list = (1..60).map { story(it, rank = it) }
        val s = State()
        RefreshJob.plan(s, list, Picks(now, list), now)
        val first = s.day.map { it.url }
        Taps.vote(s, s.day[4], -1)
        assertEquals(12, Logic.forYou(s.day, s.votes, s.undo).size)   // still there, with its Undo
        assertEquals(11, Logic.forYou(s.day, s.votes, null).size)
        RefreshJob.plan(s, list, Picks(now, list), now)
        mixed(s.day)
        assertEquals(first - first[4], s.day.map { it.url }.take(11))
    }

    @Test fun `good stories stay for days, and new ones stand first`() {
        val s = State()
        val one = (1..25).map { story(it, rank = it) }
        RefreshJob.plan(s, one, Picks(now, one), now)
        val first = s.day.map { it.url }
        Taps.vote(s, s.day[0], 1); Taps.vote(s, s.day[1], -1)
        // The next morning 6 stories are new, and low in rank. The 2nd to 4th of the old 12 have left the list
        val gone = first.slice(1..3)
        val two = one.filter { it.url !in gone }.take(19) + (101..106).map { story(it, source = "n$it", rank = it) }
        RefreshJob.plan(s, emptyList(), Picks(now + 86400, two), now + 86400)
        mixed(s.day)
        val new = s.day.takeWhile { it.url !in first }
        assertTrue("${s.day.map { it.url.substringAfterLast('/') + it.topic.take(2) }} of ${two.map { it.url.substringAfterLast('/') + it.topic.take(2) }}, before $first", new.size >= 4)
        assertTrue(s.day.any { it.url in first }); assertTrue(s.day.none { it.url in gone })
        assertTrue(first[0] in s.day.map { it.url })   // voted up, and still there
        // A day on which nothing is new leaves no gap
        RefreshJob.plan(s, emptyList(), Picks(now + 2 * 86400, two), now + 2 * 86400)
        mixed(s.day)
    }

    @Test fun `old stories never spoil the mix`() {
        val old = (1..20).map { story(it, "world", "w${it % 5}", it, "Trump says $it") }
        val day = Logic.choose(Picks(now, old + (21..60).map { story(it, rank = it) }), emptyList(), emptyList(), old.map { it.url }.toSet(), emptyList(), now)
        mixed(day)
    }

    @Test fun `the same thumb twice takes the vote back`() {
        val s = State()
        Taps.vote(s, story(1), 1)
        assertEquals(1, s.votes.size)
        Taps.vote(s, story(1), 1)
        assertEquals(0, s.votes.size)
    }

    @Test fun `a saved story stays until it is taken off`() {
        val s = State()
        val list = (1..60).map { story(it, rank = it) }
        Taps.save(s, list[0]); Taps.save(s, list[1].copy(points = listOf("p")))
        RefreshJob.plan(s, emptyList(), Picks(now + 86400, list.drop(30)), now + 86400)
        val back = State.of(org.json.JSONObject(s.json().toString()))
        assertEquals(listOf(list[1].url, list[0].url), back.saved.map { it.url }); assertEquals(listOf("p"), back.saved[0].points)
        Taps.save(back, list[0])   // the bookmark in another tab: off at once
        assertEquals(1, back.saved.size)
        back.tab = SAVED
        Taps.save(back, list[1])   // on the Saved list: still there, with its Undo
        assertEquals(1, back.saved.size); assertEquals(list[1].url, back.leaving)
        back.settle()
        assertTrue(back.saved.isEmpty()); assertNull(back.leaving)
    }

    @Test fun `state survives being saved`() {
        val s = State(day = listOf(story(1)), votes = listOf(Vote("u", -1, "t", "s", "k")), open = "o", ground = 0, past = listOf("p"))
        val t = State.of(org.json.JSONObject(s.json().toString()))
        assertEquals(s.day, t.day); assertEquals(s.votes, t.votes); assertEquals("o", t.open); assertNull(t.undo); assertEquals(0, t.ground); assertEquals(s.past, t.past)
    }

    @Test fun `the briefing and points are read`() {
        val text = """{"at":$now,"today":[
            {"title":"T","points":["a","  b  c ",7,""],"watch":null,"sources":[{"name":"BBC","url":"https://b.org"},{"name":"X","url":"http://x.org"}]},
            {"title":"No points","points":[],"sources":[]}],
            "items":[{"url":"https://a.org/1","title":"One","source":"a","rank":1,"teaser":"W","summary":"S","points":["p"],"watch":"w"}]}"""
        val p = Logic.picks(text, Logic.feed(feedText), now)!!
        assertEquals(listOf(Brief("T", listOf("a", "b c"), "", listOf("BBC" to "https://b.org"))), p.today)
        assertEquals(listOf("p"), p.stories[0].points); assertEquals("w", p.stories[0].watch)
        assertEquals(p.stories[0], Story.of(org.json.JSONObject(p.stories[0].json().toString())))
    }

    @Test fun `points that come later reach the day's stories`() {
        val list = (1..60).map { story(it, rank = it) }
        val s = State()
        RefreshJob.plan(s, list, Picks(now, list), now)
        val order = s.day.map { it.url }
        RefreshJob.plan(s, list, Picks(now, list.map { it.copy(points = listOf("p")) }), now)
        assertEquals(order, s.day.map { it.url })
        assertTrue(s.day.all { it.points == listOf("p") })
    }

    @Test fun `what version 1_0 saved is read, with its votes`() {
        val old = """{"plan":"picks 5","day":[{"url":"https://a.org/1","title":"One","at":5,"source":"a","name":"A","topic":"land","visual":false,"rare":false,"filler":false,"key":"","pic":false,"full":false,"blurb":"b","teaser":"t","rank":1}],
            "past":["p"],"votes":[{"url":"u","v":-1,"title":"t","source":"s","topic":"k"}],"tab":"land","updated":9,"picksAt":5,"offline":false,"ground":10,"viaActivity":true}"""
        val s = State.of(org.json.JSONObject(old))
        assertEquals(1, s.votes.size); assertEquals(1, s.day.size); assertEquals("land", s.tab); assertEquals(10, s.ground); assertTrue(s.viaActivity)
    }

    private val feedText = """{"sources":{"a":{"name":"A","topic":"land"},"v":{"name":"V","topic":"world","visual":1}},"items":[
        {"source":"a","title":"One","url":"https://a.org/1","at":5,"key":"0123456789ab","blurb":"b","pic":1},
        {"source":"v","title":"Chart","url":"https://v.org/1","at":5,"key":"0123456789ac","blurb":"b","pic":1,"full":[10,10]},
        {"source":"a","title":"Bad","url":"javascript:1","at":5},{"source":"gone","title":"Bad","url":"https://b.org","at":5}]}"""

    @Test fun `feed and picks are read and joined`() {
        val feed = Logic.feed(feedText)
        assertEquals(2, feed.size)
        assertTrue(feed[1].full && feed[1].visual)
        val text = """{"version":1,"at":$now,"items":[
            {"url":"https://a.org/1","title":"One","source":"a","topic":"land","key":"0123456789ab","rank":2,"teaser":"Why.","summary":"Sum"},
            {"url":"https://a.org/2","title":"New","source":"a","topic":"land","key":null,"rank":1,"teaser":null,"summary":"S"},
            {"url":"https://c.org/2","title":"Stranger","source":"zzz","rank":3},{"url":"http://a.org/3","title":"Plain","source":"a","rank":3}]}"""
        val p = Logic.picks(text, feed, now)!!
        assertEquals(listOf("New", "One"), p.stories.map { it.title })
        assertEquals("", p.stories[0].teaser)
        assertFalse(p.stories[0].pic)
        assertEquals("Why", p.stories[1].teaser); assertEquals("Sum", p.stories[1].blurb); assertTrue(p.stories[1].pic)
        assertNull(Logic.picks(text, feed, now + Logic.OLD + 1))
    }

    @Test fun `the live files`() {   // only where they were fetched first: FEED_LIVE names their folder
        val dir = System.getenv("FEED_LIVE")?.let(::File) ?: return
        val at = File(dir, "feed.json").lastModified() / 1000
        val feed = Logic.feed(File(dir, "feed.json").readText())
        val picks = File(dir, "picks.json").takeIf { it.exists() }?.let { Logic.picks(it.readText(), feed, at) }
        val day = Logic.choose(picks, feed, emptyList(), emptySet(), emptyList(), at)
        println("From Claude's list: ${picks?.stories?.size}, with points ${picks?.stories?.count { it.points.isNotEmpty() }}, briefing ${picks?.today?.size}"); day.forEach { println("${it.topic} | ${it.name} | ${it.title} | ${it.teaser}") }
        mixed(day)
        for (t in topics) assertNotNull(Logic.tab(t, day, feed, emptyList(), null, at).also { println("$t ${it.size}"); assertTrue(it.size >= 10) })
    }

    @Test fun `a thumb down says what it counts against`() {
        val x = story(1, source = "a", title = "Concrete towers rising")
        fun taste(why: String) = Logic.ranked(listOf(x.copy(url = "https://x/other"), story(2, topic = x.topic, source = "b", title = "Concrete towers falling")), listOf(Vote(x.url, -1, x.title, x.source, x.topic, why)), now).map { it.source }
        assertEquals(listOf("a", "b"), taste(Vote.ONE))      // no effect, so the order of dates and sources stays
        assertEquals("b", taste(Vote.SOURCE).first())
        val s = State(day = listOf(x))
        Taps.vote(s, x, -1)
        assertEquals(Vote.ONE, s.votes.single().why)
        assertEquals("", Vote.of(org.json.JSONObject("""{"url":"u","v":-1,"title":"t","source":"s","topic":"land"}""")).why)
    }

    @Test fun `a story of the briefing behaves like any other`() {
        val b = Brief("T", listOf("a", "b c"), "w", listOf("BBC" to "https://b.org", "NPR" to "https://n.org"))
        val x = b.story(now, emptyMap())
        assertTrue(x.brief)
        assertEquals("BBC, NPR", x.name)
        assertEquals(x, Story.of(x.json()))
        val s = State(tab = TODAY)
        Taps.save(s, x)
        assertEquals(x, State.of(s.json()).saved.single())
        Taps.open(s, x.url, true)           // all are open to begin with
        assertEquals(listOf(x.url), State.of(s.json()).folded)
        Taps.open(s, x.url, true)
        assertEquals(emptyList<String>(), s.folded)
        assertEquals(listOf(x.url), State.of(s.json()).opened)
        assertEquals("T\n\n• a\n• b c\n\nBBC: https://b.org\nNPR: https://n.org", Taps.text(x))
        assertEquals(listOf(0 to "T.", 0 to "a.", 0 to "b c.", 0 to "Watch: w."), Logic.spoken(listOf(x), "Watch:"))
        assertEquals(1, Logic.minutes(listOf(x)))
    }

    @Test fun `10 more at a time`() {
        val feed = (1..60).map { story(it, topic = "land", source = "s$it") }
        assertEquals(10, Logic.tab("land", emptyList(), feed, emptyList(), null, now).size)
        assertEquals(20, Logic.tab("land", emptyList(), feed, emptyList(), null, now, 1).size)
    }

    @Test fun `a backup brings back votes and saved stories`() {
        val x = story(1); val y = story(2)
        val s = State(saved = listOf(x))
        Taps.vote(s, y, 1)
        val text = Backup.write(s)
        val t = State(votes = listOf(Vote(y.url, -1, "", "", "")))
        assertEquals(0 to 1, Backup.read(t, text))
        assertEquals(-1, t.votes.single().v)
        assertEquals(listOf(x), t.saved)
        assertEquals(1 to 1, Backup.read(State(), text))
        assertTrue(runCatching { Backup.read(State(), "{}") }.isFailure)
        assertEquals("- t | s | T | less from this publication", Backup.line(Vote("u", -1, "T", "s", "t", Vote.SOURCE)))
    }

    @Test fun `the briefing as a track`() {
        val pieces = listOf(0 to "One two three.", 0 to "Four five.", 1 to "Six seven eight nine ten.")
        val t = Track.reckoned(pieces, 10.0)
        assertEquals(2, t.stories)
        assertEquals(1400L + 250 + 1000 + 900 + 2500, t.length)
        assertEquals(0 to 0, t.spot(0))
        assertEquals(0 to 4, t.spot(600))            // the start of the word
        assertEquals(1 to 0, t.spot(1700))
        assertEquals(2 to 21, t.spot(t.length))
        assertEquals(0 to 0, t.spot(-500))
        for (ms in 0..t.length step 100) assertTrue(t.spot(ms).let { t.ms(it.first, it.second) } <= ms)
        assertEquals(1, t.story(t.length))
        val text = """{"at":7,"stories":[{"title":"A","file":"v/0a.ogg","ms":5000,"starts":[0,2000]},{"title":"B","file":"v/1b.ogg","ms":4000,"starts":[0]},{"title":"C","file":"../x","ms":1,"starts":[0]}]}"""
        val r = Record.read(text, 7)
        assertEquals(setOf("A", "B"), r.keys)
        assertEquals(emptyMap<String, Record>(), Record.read(text, 8))
        val sound = Track.recorded(pieces, listOf(r["A"], r["B"]))!!
        assertEquals(9000L, sound.length)
        assertEquals(5000L, sound.start(1))
        assertEquals(1, sound.story(5000))
        assertEquals(1 to 5, sound.spot(4000))
        assertEquals(null, Track.recorded(pieces, listOf(r["A"], null)))
        assertEquals(null, Track.recorded(pieces, listOf(r["B"], r["A"])))
        assertEquals(100, t.done(0, t.length))
        assertEquals(0, t.done(1, 100))
        val s = State(place = "Four five.", letter = 5, pace = 17.5)
        assertEquals(17.5, State.of(s.json()).pace, 0.0)
        assertEquals(5, State.of(s.json()).letter)
    }
}
