package io.github.eyeofeska.feed

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.style.AbsoluteSizeSpan
import android.text.style.BulletSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.LruCache
import android.view.View
import android.widget.RemoteViews
import java.io.File
import java.util.Date

class FeedWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
        RefreshJob.hourly(ctx)
        val stale = Store.look(ctx) { System.currentTimeMillis() / 1000 - it.updated > 2 * 3600 || it.version != BuildConfig.VERSION_CODE }
        Render.all(ctx)
        if (stale) RefreshJob.now(ctx)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, manager: AppWidgetManager, id: Int, options: Bundle) = Render.all(ctx)

    override fun onDisabled(ctx: Context) = RefreshJob.stop(ctx)
}

/** The world briefing. Not a topic: its stories come from picks.json alone. */
const val TODAY = "today"

/** The stories that were saved on this phone. Its button is the bookmark beside refresh. */
const val SAVED = "saved"

class Tab(val id: String, val view: Int, val list: Int, val title: Int, val icon: Int)

object Render {
    val TABS = listOf(
        Tab(TODAY, R.id.tab_today, R.id.list_today, R.string.briefing, R.drawable.globe),
        Tab("", R.id.tab_you, R.id.list_you, R.string.today, R.drawable.sun),
        Tab("architecture", R.id.tab_architecture, R.id.list_architecture, R.string.architecture, R.drawable.ruler),
        Tab("land", R.id.tab_land, R.id.list_land, R.string.land, R.drawable.leaf),
        Tab("tech", R.id.tab_tech, R.id.list_tech, R.string.tech, R.drawable.bolt),
        Tab("hopeful", R.id.tab_hopeful, R.id.list_hopeful, R.string.hopeful, R.drawable.sun),
        Tab("world", R.id.tab_world, R.id.list_world, R.string.world, R.drawable.globe),
    )
    val TOPICS = TABS.drop(2)
    private val BOOKMARK = Tab(SAVED, R.id.saved, R.id.list_saved, R.string.saved, R.drawable.globe)
    private const val MOST = 100   // rows: more could be too much for one message to the Home screen
    private val thumbs = LruCache<String, Bitmap>(60)
    private var chart: Pair<String, Bitmap>? = null

    @Synchronized
    fun all(ctx: Context, top: Boolean = false, show: String? = null) {   // show: the story to bring into sight
        val manager = AppWidgetManager.getInstance(ctx)
        val ids = manager.getAppWidgetIds(ComponentName(ctx, FeedWidget::class.java))
        if (ids.isNotEmpty()) manager.updateAppWidget(ids, Store.look(ctx) { views(ctx, it, top, show) })
    }

    /** Only the player moves on. The rest of the widget stays as it is, which costs next to nothing. */
    @Synchronized
    fun tick(ctx: Context) {
        val manager = AppWidgetManager.getInstance(ctx)
        val ids = manager.getAppWidgetIds(ComponentName(ctx, FeedWidget::class.java))
        if (ids.isNotEmpty()) manager.partiallyUpdateAppWidget(ids, RemoteViews(ctx.packageName, R.layout.widget).also { player(ctx, it) })
    }

    private val PARTS = listOf(R.id.part1 to R.id.part1_bar, R.id.part2 to R.id.part2_bar, R.id.part3 to R.id.part3_bar, R.id.part4 to R.id.part4_bar, R.id.part5 to R.id.part5_bar,
        R.id.part6 to R.id.part6_bar, R.id.part7 to R.id.part7_bar, R.id.part8 to R.id.part8_bar, R.id.part9 to R.id.part9_bar, R.id.part10 to R.id.part10_bar)

    /** The player, while the briefing is read or paused. A widget can have no slider, so each story is a part of the track to tap. */
    private fun player(ctx: Context, v: RemoteViews) {
        val now = Listen.now
        v.setViewVisibility(R.id.player, if (now == null) View.GONE else View.VISIBLE)
        if (now == null) return
        v.setTextViewText(R.id.playing, ctx.getString(R.string.playing, now.story + 1, now.track.stories, now.title))
        v.setTextViewText(R.id.clock, DateUtils.formatElapsedTime(now.ms / 1000) + " / " + DateUtils.formatElapsedTime(now.track.length / 1000))
        PARTS.forEachIndexed { n, (part, bar) ->
            v.setViewVisibility(part, if (n < now.track.stories) View.VISIBLE else View.GONE)
            if (n < now.track.stories) {
                v.setProgressBar(bar, 100, now.track.done(n, now.ms), false)
                v.setContentDescription(part, ctx.getString(R.string.part, n + 1))
                v.setOnClickPendingIntent(part, Listen.tap(ctx, Listen.STORY + n))
            }
        }
        v.setImageViewResource(R.id.toggle, if (now.playing) R.drawable.pause else R.drawable.play)
        v.setContentDescription(R.id.toggle, ctx.getString(if (now.playing) R.string.pause else R.string.play))
        for ((id, what) in listOf(R.id.previous to Listen.PREVIOUS, R.id.back to Listen.BACK, R.id.toggle to Listen.TOGGLE, R.id.ahead to Listen.AHEAD, R.id.next to Listen.NEXT, R.id.close to Listen.CLOSE))
            v.setOnClickPendingIntent(id, Listen.tap(ctx, what))
    }

    private fun trouble(ctx: Context, what: String) = when (what) {
        "none" -> ctx.getString(R.string.no_network)
        "saver" -> ctx.getString(R.string.data_saver)
        "wait" -> ctx.getString(R.string.waiting)
        "github" -> ctx.getString(R.string.no_answer)
        else -> ctx.getString(R.string.refused, what)
    }

    private fun views(ctx: Context, s: State, top: Boolean, show: String?): RemoteViews {
        val v = RemoteViews(ctx.packageName, R.layout.widget)
        val tab = (TABS + BOOKMARK).find { it.id == s.tab } ?: TABS[1]
        v.setInt(R.id.ground, "setImageAlpha", s.ground * 255 / 100)
        for (t in TABS) {
            val on = t === tab
            v.setInt(t.view, "setBackgroundResource", if (on) R.drawable.pill_key else 0)
            v.setColor(t.view, "setTextColor", if (on) R.color.on_key else if (s.ground < 30) R.color.ink else R.color.soft)   // little veil, so brighter words
            v.setOnClickPendingIntent(t.view, broadcast(ctx, "tab", t.id))
        }
        val kept = tab === BOOKMARK
        v.setImageViewResource(R.id.saved, if (kept) R.drawable.bookmark_on else R.drawable.bookmark)
        v.setColor(R.id.saved, "setColorFilter", if (kept) R.color.accent else R.color.soft)
        v.setOnClickPendingIntent(R.id.saved, broadcast(ctx, "tab", if (kept) "" else SAVED))   // a second tap leads back
        val now = System.currentTimeMillis() / 1000
        val list = if (kept) s.saved.take(MOST) else if (tab.id == "") Logic.forYou(s.day, s.votes, s.undo)
            else if (tab.id == TODAY) Logic.forYou(Store.briefing(ctx), s.votes, s.undo) else Logic.tab(tab.id, s.day, Store.feed(ctx), s.votes, s.undo, now, s.more).take(MOST)

        v.setTextViewText(R.id.title, ctx.getString(tab.title))
        v.setTextViewText(R.id.time, when {
            s.trouble != "" -> trouble(ctx, s.trouble)
            tab.id == TODAY && list.isNotEmpty() -> list.filter { x -> s.votes.none { it.url == x.url && it.v < 0 } }.let { ctx.resources.getQuantityString(R.plurals.length, it.size, it.size, Logic.minutes(it)) + " · " + day(ctx, list[0].at) }
            kept && s.saved.isNotEmpty() -> ctx.resources.getQuantityString(R.plurals.stories, s.saved.size, s.saved.size)
            kept || s.updated == 0L -> ""
            tab.id == "" && s.picksAt > 0 -> ctx.getString(R.string.list_of, day(ctx, s.picksAt) + ", " + time(ctx, s.picksAt))
            else -> ctx.getString(R.string.checked, time(ctx, s.updated))
        })
        v.setViewVisibility(R.id.listen, if (tab.id == TODAY && list.isNotEmpty() && Listen.now == null) View.VISIBLE else View.GONE)
        player(ctx, v)
        v.setOnClickPendingIntent(R.id.listen, Listen.tap(ctx, Listen.TOGGLE))
        v.setOnClickPendingIntent(R.id.heading, if (s.trouble == "saver") broadcast(ctx, "saver", "") else broadcast(ctx, "refresh", ""))
        v.setViewVisibility(R.id.refresh, if (s.loading) View.INVISIBLE else View.VISIBLE)
        v.setViewVisibility(R.id.spinner, if (s.loading) View.VISIBLE else View.GONE)
        v.setOnClickPendingIntent(R.id.refresh, broadcast(ctx, "refresh", ""))

        v.setTextViewText(R.id.empty, ctx.getString(when { kept -> R.string.none_saved; s.loading -> R.string.finding; tab.id == TODAY -> R.string.no_briefing; s.day.isEmpty() -> R.string.none; else -> R.string.all_read }))
        v.setViewVisibility(R.id.empty, if (list.isEmpty()) View.VISIBLE else View.GONE)
        for (t in TABS + BOOKMARK) v.setViewVisibility(t.list, if (t === tab) View.VISIBLE else View.GONE)   // a list for each, so that each keeps its place
        val template = Intent(ctx, if (s.viaActivity) TapActivity::class.java else TapReceiver::class.java).addFlags(Intent.FLAG_RECEIVER_FOREGROUND.takeIf { !s.viaActivity } ?: Intent.FLAG_ACTIVITY_NEW_TASK)
        val flags = PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT   // mutable, so that each row can say which story it is
        v.setPendingIntentTemplate(tab.list, if (s.viaActivity) PendingIntent.getActivity(ctx, 0, template, flags) else PendingIntent.getBroadcast(ctx, 0, template, flags))

        // The system refuses a widget whose pictures take more than 1.5 screens
        val screen = ctx.resources.displayMetrics
        var room = screen.widthPixels.toLong() * screen.heightPixels * 4
        val rows = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(8)
        for (x in list) {
            val picked = kept || s.day.any { it.url == x.url }
            val row = when {
                kept && s.leaving == x.url -> hidden(ctx, x, null)
                !kept && s.votes.any { it.url == x.url && it.v < 0 } -> hidden(ctx, x, s.votes.first { it.url == x.url }.why)
                tab.id == TODAY -> if (x.url in (s.briefs ?: listOfNotNull(Store.briefing(ctx).firstOrNull()?.url))) brief(ctx, x, s) else line(ctx, x, s)
                s.open == x.url -> if (x.brief) brief(ctx, x, s) else unfolded(ctx, x, s) { room -= it; room > 0 }
                else -> RemoteViews(ctx.packageName, if (picked) R.layout.row else R.layout.row_small)
            }
            if (row.layoutId in listOf(R.layout.row, R.layout.row_small, R.layout.row_open)) head(ctx, row, x, s) { room -= it; room > 0 }
            rows.addItem(x.url.hashCode().toLong(), row)
        }
        if (tab in TOPICS && list.size < MOST && Logic.tab(tab.id, s.day, Store.feed(ctx), s.votes, s.undo, now, s.more + 1).size > list.size)
            rows.addItem(1, RemoteViews(ctx.packageName, R.layout.row_more).apply { setOnClickFillInIntent(R.id.more, tap("more", "")) })
        v.setRemoteAdapter(tab.list, rows.build())
        val at = if (top) 0 else list.indexOfFirst { it.url == show }
        if (at >= 0) v.setScrollPosition(tab.list, at)
        return v
    }

    private fun day(ctx: Context, at: Long) = DateFormat.format(DateFormat.getBestDateTimePattern(ctx.resources.configuration.locales[0], "d MMM"), at * 1000).toString()

    private fun time(ctx: Context, at: Long): String = DateFormat.getTimeFormat(ctx).format(Date(at * 1000))

    private fun head(ctx: Context, row: RemoteViews, x: Story, s: State, fits: (Int) -> Boolean) {
        row.setTextViewText(R.id.name, x.title)
        val about = "${x.name} · ${x.teaser.ifEmpty { day(ctx, x.at) }}"
        val unread = x.url !in s.opened
        val new = unread && s.tab != SAVED && s.past.isNotEmpty() && x.url !in s.past && s.day.any { it.url == x.url }   // not there yesterday
        row.setTextViewText(R.id.meta, if (new) SpannableStringBuilder(ctx.getString(R.string.new_mark)).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(ctx.getColor(R.color.accent)), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(" · ").append(about)
        } else about)
        val bright = unread || s.tab == SAVED || row.layoutId == R.layout.row_open   // what was opened before steps back a little
        row.setColor(R.id.name, "setTextColor", if (bright) R.color.ink else R.color.soft)
        row.setInt(R.id.thumb, "setImageAlpha", if (bright) 255 else 140)
        val picture = if (x.pic) thumb(Net.thumb(ctx, x)) else null
        if (picture != null && fits(picture.allocationByteCount)) {
            row.setImageViewBitmap(R.id.thumb, picture)
            row.setViewVisibility(R.id.sign, View.GONE)
        } else {
            row.setImageViewResource(R.id.thumb, android.R.color.transparent)
            row.setImageViewResource(R.id.sign, TABS.find { it.id == x.topic }?.icon ?: R.drawable.globe)
            row.setViewVisibility(R.id.sign, View.VISIBLE)
        }
        row.setOnClickFillInIntent(R.id.head, tap("open", x.url))
    }

    private fun unfolded(ctx: Context, x: Story, s: State, fits: (Int) -> Boolean): RemoteViews {
        val row = RemoteViews(ctx.packageName, R.layout.row_open)
        if (x.points.isEmpty()) optional(row, R.id.summary, x.blurb) else row.setTextViewText(R.id.summary, bullets(ctx, x.points))
        optional(row, R.id.watch, if (x.points.isEmpty()) ctx.getString(R.string.short_only) else watch(ctx, x.watch))
        val whole = if (x.full) chart(Net.chart(ctx, x.key)) else null
        if (whole != null && fits(whole.allocationByteCount)) {
            row.setImageViewBitmap(R.id.chart, whole)
            row.setContentDescription(R.id.chart, ctx.getString(R.string.chart, x.title))
            row.setOnClickFillInIntent(R.id.chart, tap("zoom", x.key))
            row.setViewVisibility(R.id.chart, View.VISIBLE)
        } else row.setViewVisibility(R.id.chart, View.GONE)
        row.setViewVisibility(R.id.expand, if (x.full && whole == null) View.VISIBLE else View.GONE)   // a tap on the chart does the same
        row.setOnClickFillInIntent(R.id.expand, tap("zoom", x.key))
        row.setOnClickFillInIntent(R.id.read, tap("read", x.url))
        keys(ctx, row, x, s)
        return row
    }

    /** Save, share and the thumbs, the same under every story. */
    private fun keys(ctx: Context, row: RemoteViews, x: Story, s: State) {
        row.setOnClickFillInIntent(R.id.share, tap("share", x.url))
        val up = s.votes.any { it.url == x.url && it.v > 0 }
        row.setImageViewResource(R.id.up, if (up) R.drawable.thumb_up_on else R.drawable.thumb_up)
        row.setColor(R.id.up, "setColorFilter", if (up) R.color.accent else R.color.soft)
        row.setContentDescription(R.id.up, ctx.getString(if (up) R.string.voted_up else R.string.more_like))
        row.setOnClickFillInIntent(R.id.up, tap("up", x.url))
        row.setOnClickFillInIntent(R.id.down, tap("down", x.url))
        row.setViewVisibility(R.id.down, if (s.tab == SAVED) View.GONE else View.VISIBLE)   // there, the bookmark takes a story away
        val saved = s.saved.any { it.url == x.url }
        row.setImageViewResource(R.id.save, if (saved) R.drawable.bookmark_on else R.drawable.bookmark)
        row.setColor(R.id.save, "setColorFilter", if (saved) R.color.accent else R.color.soft)
        row.setContentDescription(R.id.save, ctx.getString(if (saved) R.string.is_saved else R.string.save))
        row.setOnClickFillInIntent(R.id.save, tap("save", x.url))
    }

    private fun brief(ctx: Context, x: Story, s: State) = RemoteViews(ctx.packageName, R.layout.row_brief).apply {
        setOnClickFillInIntent(R.id.head, tap("open", x.url))
        keys(ctx, this, x, s)
        setTextViewText(R.id.name, x.title)
        setTextViewText(R.id.summary, bullets(ctx, x.points))
        optional(this, R.id.watch, watch(ctx, x.watch))
        val many = x.sources.size > 2   // 3 names share the width, 1 or 2 may be longer
        setViewVisibility(R.id.sources, if (many) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.few_sources, if (many || x.sources.isEmpty()) View.GONE else View.VISIBLE)
        for ((n, id) in (if (many) listOf(R.id.source1, R.id.source2, R.id.source3) else listOf(R.id.few1, R.id.few2)).withIndex()) {
            val source = x.sources.getOrNull(n)
            optional(this, id, source?.first ?: "")
            if (source != null) setOnClickFillInIntent(id, tap("read", source.second))
        }
    }

    /** A story of the briefing as its headline alone. */
    private fun line(ctx: Context, x: Story, s: State) = RemoteViews(ctx.packageName, R.layout.row_line).apply {
        setTextViewText(R.id.name, x.title)
        setColor(R.id.name, "setTextColor", if (x.url in s.opened) R.color.soft else R.color.ink)
        setTextViewText(R.id.meta, x.name)
        setOnClickFillInIntent(R.id.head, tap("open", x.url))
    }

    private fun optional(row: RemoteViews, id: Int, text: CharSequence) {
        row.setTextViewText(id, text)
        row.setViewVisibility(id, if (text.isEmpty()) View.GONE else View.VISIBLE)
    }

    private fun bullets(ctx: Context, points: List<String>) = SpannableStringBuilder().apply {
        val dp = ctx.resources.displayMetrics.density
        points.forEachIndexed { n, point ->
            val from = length
            append(point)
            if (n < points.size - 1) append("\n")
            setSpan(BulletSpan((9 * dp).toInt(), ctx.getColor(R.color.accent), (2.5f * dp).toInt()), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (n < points.size - 1) {   // a little air between points
                append("\n")
                setSpan(AbsoluteSizeSpan(6, true), length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private fun watch(ctx: Context, text: String): CharSequence = if (text.isEmpty()) "" else SpannableStringBuilder(ctx.getString(R.string.watch)).apply {
        setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        append(" ").append(text)
    }

    /** What is left of a story that was voted down, with the question why, or of one taken off the Saved list (why: null). */
    private fun hidden(ctx: Context, x: Story, why: String?) = RemoteViews(ctx.packageName, R.layout.row_hidden).apply {
        setTextViewText(R.id.what, ctx.getString(if (why == null) R.string.removed else R.string.hidden))
        setViewVisibility(R.id.why, if (why == null) View.GONE else View.VISIBLE)
        setTextViewText(R.id.why_source, ctx.getString(R.string.why_source, x.name))
        setViewVisibility(R.id.why_source, if (x.source.isEmpty()) View.GONE else View.VISIBLE)
        for ((id, reason) in listOf(R.id.why_one to Vote.ONE, R.id.why_source to Vote.SOURCE, R.id.why_topic to Vote.TOPIC)) {
            setInt(id, "setBackgroundResource", if (why == reason) R.drawable.pill_why else R.drawable.plate_why)
            setColor(id, "setTextColor", if (why == reason) R.color.on_key else R.color.ink)
            setOnClickFillInIntent(id, tap("why", reason))
        }
        setOnClickFillInIntent(R.id.undo, tap("undo", ""))
    }

    private fun tap(what: String, which: String) = Intent().putExtra(Taps.WHAT, what).putExtra(Taps.WHICH, which)

    private fun broadcast(ctx: Context, what: String, which: String): PendingIntent = PendingIntent.getBroadcast(ctx, 0,
        Intent(ctx, TapReceiver::class.java).setData(Uri.parse("feed:$what/$which")).putExtras(tap(what, which)).addFlags(Intent.FLAG_RECEIVER_FOREGROUND), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun thumb(file: File): Bitmap? = thumbs[file.name] ?: (if (file.exists()) BitmapFactory.decodeFile(file.path) else null)?.also { thumbs.put(file.name, it) }

    private fun chart(file: File): Bitmap? = chart?.takeIf { it.first == file.name }?.second
        ?: (if (file.exists()) BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }) else null)?.also { chart = file.name to it }
}
