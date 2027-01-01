package io.github.eyeofeska.feed

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.text.format.DateFormat
import android.util.LruCache
import android.view.View
import android.widget.RemoteViews
import java.io.File
import java.util.Date

class FeedWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
        RefreshJob.hourly(ctx)
        val stale = Store.look(ctx) { System.currentTimeMillis() / 1000 - it.updated > 2 * 3600 }
        if (stale) RefreshJob.now(ctx) else Render.all(ctx)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, manager: AppWidgetManager, id: Int, options: Bundle) = Render.all(ctx)

    override fun onDisabled(ctx: Context) = RefreshJob.stop(ctx)
}

class Tab(val id: String, val view: Int, val list: Int, val title: Int, val icon: Int)

object Render {
    val TABS = listOf(
        Tab("", R.id.tab_you, R.id.list_you, R.string.today, R.drawable.sun),
        Tab("architecture", R.id.tab_architecture, R.id.list_architecture, R.string.architecture, R.drawable.ruler),
        Tab("land", R.id.tab_land, R.id.list_land, R.string.land, R.drawable.leaf),
        Tab("tech", R.id.tab_tech, R.id.list_tech, R.string.tech, R.drawable.bolt),
        Tab("hopeful", R.id.tab_hopeful, R.id.list_hopeful, R.string.hopeful, R.drawable.sun),
        Tab("world", R.id.tab_world, R.id.list_world, R.string.world, R.drawable.globe),
    )
    private val thumbs = LruCache<String, Bitmap>(60)
    private var chart: Pair<String, Bitmap>? = null

    @Synchronized
    fun all(ctx: Context, top: Boolean = false) {
        val manager = AppWidgetManager.getInstance(ctx)
        val ids = manager.getAppWidgetIds(ComponentName(ctx, FeedWidget::class.java))
        if (ids.isNotEmpty()) manager.updateAppWidget(ids, Store.look(ctx) { views(ctx, it, top) })
    }

    private fun views(ctx: Context, s: State, top: Boolean): RemoteViews {
        val v = RemoteViews(ctx.packageName, R.layout.widget)
        val tab = TABS.find { it.id == s.tab } ?: TABS[0]
        v.setInt(R.id.ground, "setImageAlpha", s.ground * 255 / 100)
        for (t in TABS) {
            val on = t === tab
            v.setInt(t.view, "setBackgroundResource", if (on) R.drawable.pill else 0)
            v.setColor(t.view, "setTextColor", if (on) R.color.on_key else if (s.ground < 30) R.color.ink else R.color.soft)   // little veil, so brighter words
            v.setOnClickPendingIntent(t.view, broadcast(ctx, "tab", t.id))
        }
        v.setTextViewText(R.id.title, ctx.getString(tab.title))
        v.setTextViewText(R.id.time, when {
            s.offline -> ctx.getString(R.string.offline)
            s.updated == 0L -> ""
            else -> DateFormat.getTimeFormat(ctx).format(Date(s.updated * 1000))
        })
        v.setViewVisibility(R.id.refresh, if (s.loading) View.INVISIBLE else View.VISIBLE)
        v.setViewVisibility(R.id.spinner, if (s.loading) View.VISIBLE else View.GONE)
        v.setOnClickPendingIntent(R.id.refresh, broadcast(ctx, "refresh", ""))

        val now = System.currentTimeMillis() / 1000
        val list = if (tab.id == "") Logic.forYou(s.day, s.votes, s.undo) else Logic.tab(tab.id, s.day, Store.feed(ctx), s.votes, s.undo, now)
        v.setTextViewText(R.id.empty, ctx.getString(when { s.loading -> R.string.finding; s.day.isEmpty() -> R.string.none; else -> R.string.all_read }))
        v.setViewVisibility(R.id.empty, if (list.isEmpty()) View.VISIBLE else View.GONE)
        for (t in TABS) v.setViewVisibility(t.list, if (t === tab) View.VISIBLE else View.GONE)   // a list for each, so that each keeps its place
        val template = Intent(ctx, if (s.viaActivity) TapActivity::class.java else TapReceiver::class.java).addFlags(Intent.FLAG_RECEIVER_FOREGROUND.takeIf { !s.viaActivity } ?: Intent.FLAG_ACTIVITY_NEW_TASK)
        val flags = PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT   // mutable, so that each row can say which story it is
        v.setPendingIntentTemplate(tab.list, if (s.viaActivity) PendingIntent.getActivity(ctx, 0, template, flags) else PendingIntent.getBroadcast(ctx, 0, template, flags))

        // The system refuses a widget whose pictures take more than 1.5 screens
        val screen = ctx.resources.displayMetrics
        var room = screen.widthPixels.toLong() * screen.heightPixels * 4
        val rows = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(4)
        for (x in list) {
            val picked = s.day.any { it.url == x.url }
            val row = when {
                s.votes.any { it.url == x.url && it.v < 0 } -> hidden(ctx)
                s.open == x.url -> unfolded(ctx, x, s) { room -= it; room > 0 }
                else -> RemoteViews(ctx.packageName, if (picked) R.layout.row else R.layout.row_small)
            }
            if (row.layoutId != R.layout.row_hidden) head(ctx, row, x) { room -= it; room > 0 }
            rows.addItem(x.url.hashCode().toLong(), row)
        }
        v.setRemoteAdapter(tab.list, rows.build())
        if (top) v.setScrollPosition(tab.list, 0)
        return v
    }

    private fun head(ctx: Context, row: RemoteViews, x: Story, fits: (Int) -> Boolean) {
        row.setTextViewText(R.id.name, x.title)
        val day = DateFormat.format(DateFormat.getBestDateTimePattern(ctx.resources.configuration.locales[0], "d MMM"), x.at * 1000)
        row.setTextViewText(R.id.meta, "${x.name} · ${x.teaser.ifEmpty { day }}")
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
        row.setTextViewText(R.id.summary, x.blurb)
        row.setViewVisibility(R.id.summary, if (x.blurb.isEmpty()) View.GONE else View.VISIBLE)
        val whole = if (x.full) chart(Net.chart(ctx, x.key)) else null
        if (whole != null && fits(whole.allocationByteCount)) {
            row.setImageViewBitmap(R.id.chart, whole)
            row.setContentDescription(R.id.chart, ctx.getString(R.string.chart, x.title))
            row.setOnClickFillInIntent(R.id.chart, tap("zoom", x.key))
            row.setViewVisibility(R.id.chart, View.VISIBLE)
        } else row.setViewVisibility(R.id.chart, View.GONE)
        row.setViewVisibility(R.id.expand, if (x.full) View.VISIBLE else View.GONE)
        row.setOnClickFillInIntent(R.id.expand, tap("zoom", x.key))
        row.setOnClickFillInIntent(R.id.read, tap("read", x.url))
        val up = s.votes.any { it.url == x.url && it.v > 0 }
        row.setImageViewResource(R.id.up, if (up) R.drawable.thumb_up_on else R.drawable.thumb_up)
        row.setColor(R.id.up, "setColorFilter", if (up) R.color.accent else R.color.soft)
        row.setContentDescription(R.id.up, ctx.getString(if (up) R.string.voted_up else R.string.more_like))
        row.setOnClickFillInIntent(R.id.up, tap("up", x.url))
        row.setOnClickFillInIntent(R.id.down, tap("down", x.url))
        return row
    }

    private fun hidden(ctx: Context) = RemoteViews(ctx.packageName, R.layout.row_hidden).apply { setOnClickFillInIntent(R.id.undo, tap("undo", "")) }

    private fun tap(what: String, which: String) = Intent().putExtra(Taps.WHAT, what).putExtra(Taps.WHICH, which)

    private fun broadcast(ctx: Context, what: String, which: String): PendingIntent = PendingIntent.getBroadcast(ctx, 0,
        Intent(ctx, TapReceiver::class.java).setData(Uri.parse("feed:$what/$which")).putExtras(tap(what, which)).addFlags(Intent.FLAG_RECEIVER_FOREGROUND), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun thumb(file: File): Bitmap? = thumbs[file.name] ?: (if (file.exists()) BitmapFactory.decodeFile(file.path) else null)?.also { thumbs.put(file.name, it) }

    private fun chart(file: File): Bitmap? = chart?.takeIf { it.first == file.name }?.second
        ?: (if (file.exists()) BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }) else null)?.also { chart = file.name to it }
}
