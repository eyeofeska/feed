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

    @Test fun `what was voted on or shown before stays out`() {
        val list = (1..60).map { story(it, rank = it) }
        val votes = listOf(Vote(list[0].url, 1, "a", "b", "c"))
        val day = Logic.choose(Picks(now, list), emptyList(), votes, setOf(list[1].url), emptyList(), now)
        assertFalse(day.any { it.url == list[0].url || it.url == list[1].url })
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
        RefreshJob.plan(s, list, Picks(now + 86400, list), now + 86400)   // the next morning
        assertTrue(s.day.none { it.url in first })
    }

    @Test fun `the same thumb twice takes the vote back`() {
        val s = State()
        Taps.vote(s, story(1), 1)
        assertEquals(1, s.votes.size)
        Taps.vote(s, story(1), 1)
        assertEquals(0, s.votes.size)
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
}
