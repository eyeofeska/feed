package io.github.eyeofeska.feed

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Everything comes from the public repository, and nothing goes out: no votes, no account, no key. */
class Refused(val code: Int) : IOException("answered $code")

object Net {
    private const val BASE = "https://raw.githubusercontent.com/eyeofeska/feed/"
    const val FEED = BASE + "data/feed.json"
    const val PICKS = BASE + "picks/picks.json"
    const val VOICE = BASE + "voice/voice.json"
    private const val MOST = 8_000_000

    fun file(ctx: Context, name: String) = File(ctx.filesDir, name)
    fun thumb(ctx: Context, x: Story) = picture(ctx, "img-${x.key}.jpg")
    fun chart(ctx: Context, key: String) = picture(ctx, "full-$key.jpg")

    private fun kept(ctx: Context) = File(ctx.filesDir, "saved").apply { mkdirs() }
    private fun picture(ctx: Context, name: String) = File(kept(ctx), name).takeIf { it.exists() } ?: File(ctx.cacheDir, name)

    /** Pictures of saved stories move where Android clears nothing, since GitHub keeps them for some days only. Others move back. */
    @Synchronized
    fun keep(ctx: Context, saved: List<Story>) {
        val names = saved.filter { it.key != "" }.flatMap { listOf("img-${it.key}.jpg", "full-${it.key}.jpg") }.toSet()
        kept(ctx).listFiles()?.filter { it.name !in names }?.forEach { if (!it.renameTo(File(ctx.cacheDir, it.name))) it.delete() }
        for (name in names) File(ctx.cacheDir, name).takeIf { it.exists() }?.renameTo(File(kept(ctx), name))
    }

    /** Loads a file if it has changed. True if it is new. */
    fun sync(ctx: Context, url: String, name: String): Boolean {
        val file = file(ctx, name)
        val tag = file(ctx, "$name.etag")
        val c = open(url)
        try {
            if (file.exists() && tag.exists()) c.setRequestProperty("If-None-Match", tag.readText())
            when (val code = c.responseCode) {
                304 -> return false
                200 -> {
                    val body = body(c)
                    org.json.JSONObject(String(body))   // half a file never replaces a good one
                    Store.save(file, body)
                    c.getHeaderField("ETag")?.let { Store.save(tag, it.toByteArray()) } ?: tag.delete()
                    return true
                }
                else -> throw Refused(code)
            }
        } finally {
            c.disconnect()
        }
    }

    /** The recording of a story of the briefing. */
    fun voice(ctx: Context, name: String) = File(File(ctx.filesDir, "voice").apply { mkdirs() }, name.substringAfterLast('/'))
    fun loadVoice(ctx: Context, name: String) = load("${BASE}voice/$name", voice(ctx, name))

    fun loadThumb(ctx: Context, x: Story) = load("${BASE}data/img/${x.key}.jpg", thumb(ctx, x))
    fun loadChart(ctx: Context, key: String) = load("${BASE}data/full/$key.jpg", chart(ctx, key))

    private fun load(url: String, file: File): Boolean {
        if (file.exists()) return true
        return try {
            val c = open(url)
            try {
                if (c.responseCode != 200) return false
                Store.save(file, body(c))
                true
            } finally {
                c.disconnect()
            }
        } catch (_: IOException) {
            false
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000
        readTimeout = 10000
        setRequestProperty("User-Agent", "Feed")
    }

    private fun body(c: HttpURLConnection): ByteArray = c.inputStream.use { stream ->
        val out = ByteArrayOutputStream()
        val part = ByteArray(16384)
        while (true) {
            val n = stream.read(part)
            if (n < 0) break
            out.write(part, 0, n)
            if (out.size() > MOST) throw IOException("too large")
        }
        out.toByteArray()
    }
}
