package io.github.eyeofeska.feed

import org.json.JSONArray
import org.json.JSONObject

/** Votes and saved stories as one file, since they live only on the phone. */
object Backup {
    fun write(s: State): String = JSONObject().put("feed", 1).put("votes", JSONArray(s.votes.map { it.json() })).put("saved", JSONArray(s.saved.filter { it.url != s.leaving }.map { it.json() })).toString(1)

    /** Adds what is missing. What the phone knows itself stays as it is. Says how many votes and stories came in. */
    fun read(s: State, text: String): Pair<Int, Int> {
        val d = JSONObject(text)
        require(d.optInt("feed") == 1)
        val votes = d.getJSONArray("votes").objects().map(Vote::of).filter { v -> v.v in listOf(-1, 1) && s.votes.none { it.url == v.url } }.distinctBy { it.url }
        val saved = d.getJSONArray("saved").objects().map(Story::of).filter { x -> (x.url.startsWith("https://") || x.brief) && s.saved.none { it.url == x.url } }.distinctBy { it.url }
        s.votes = (s.votes + votes).take(300)
        s.saved = s.saved + saved
        return votes.size to saved.size
    }

    /** A vote as it is shared with Claude. */
    fun line(v: Vote) = (if (v.v > 0) "+ " else "- ") + v.topic + " | " + v.source + " | " + v.title +
        when (v.why) { Vote.ONE -> " | only this story"; Vote.SOURCE -> " | less from this publication"; Vote.TOPIC -> " | less on this topic"; else -> "" }
}
