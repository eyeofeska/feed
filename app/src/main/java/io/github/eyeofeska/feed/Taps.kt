package io.github.eyeofeska.feed

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import kotlin.concurrent.thread

object Taps {
    const val WHAT = "what"
    const val WHICH = "which"
    val LEAVES = setOf("read", "zoom", "saver")   // open something in front of the Home screen
    @Volatile var arrived = 0L

    /** The taps that change the widget itself. */
    fun act(ctx: Context, what: String, which: String) {
        // A long story that is voted down shrinks to its Undo line, which could end up above the edge of the list. So could the story that comes back
        val show = if (what == "down" || what == "save") which else if (what == "undo") Store.look(ctx) { if (it.tab == SAVED) it.leaving else it.undo } else null
        when (what) {
            "tab" -> Store.edit(ctx) { it.tab = which; it.open = null; it.undo = null; it.settle() }
            "open" -> Store.edit(ctx) { it.open = if (it.open == which) null else which }
            "up", "down" -> Store.edit(ctx) { s -> find(ctx, s, which)?.let { vote(s, it, if (what == "up") 1 else -1) } }
            "save" -> Store.edit(ctx) { s -> find(ctx, s, which)?.let { save(s, it) } }
            "undo" -> Store.edit(ctx) { s -> if (s.tab == SAVED) s.leaving = null else { s.votes = s.votes.filter { it.url != s.undo }; s.undo = null } }
            "refresh" -> {
                Store.look(ctx) { it.loading = true }
                RefreshJob.now(ctx)
            }
            else -> return
        }
        if (what != "open" && what != "refresh") Net.keep(ctx, Store.look(ctx) { it.saved })
        Render.all(ctx, show = show)
    }

    fun find(ctx: Context, s: State, url: String) = (if (s.tab == SAVED) s.saved.find { it.url == url } else null) ?: s.day.find { it.url == url } ?: Store.feed(ctx).find { it.url == url }

    /** Saves a story, or takes it off again. On the Saved list itself it leaves an Undo behind until something else is done. */
    fun save(s: State, x: Story) {
        if (s.saved.none { it.url == x.url }) s.saved = listOf(x) + s.saved
        else if (s.tab != SAVED) s.saved = s.saved.filter { it.url != x.url }
        else {
            s.settle()
            s.leaving = x.url
            if (s.open == x.url) s.open = null
        }
    }

    /** The same thumb twice takes the vote back. */
    fun vote(s: State, x: Story, v: Int) {
        val old = s.votes.find { it.url == x.url }
        s.votes = s.votes.filter { it.url != x.url }
        if (old?.v != v) s.votes = (listOf(Vote(x.url, v, x.title.take(120), x.source, x.topic)) + s.votes).take(300)
        if (v < 0) {
            s.undo = x.url
            if (s.open == x.url) s.open = null
        }
    }

    /** The whole chart is loaded when its story is unfolded. */
    fun chartFor(ctx: Context, what: String, which: String): String? =
        if (what != "open") null else Store.look(ctx) { s -> if (s.open != which) null else find(ctx, s, which)?.takeIf { it.full && !Net.chart(ctx, it.key).exists() }?.key }

    /** Android's own page where Data saver lets an app through. */
    fun saver(ctx: Context) = Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun leave(from: Activity, what: String, which: String) {
        try {
            if (what == "zoom") from.startActivity(Intent(from, ZoomActivity::class.java).putExtra(WHICH, which).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            else if (what == "saver") from.startActivity(saver(from))
            else if (which.startsWith("https://")) from.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(which)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(from, R.string.no_browser, Toast.LENGTH_LONG).show()
        }
    }
}

/**
 * Takes every tap on the widget. A list on a widget sends all its taps one way: to a receiver, which leaves the Home screen calm,
 * or to an activity, which may always open a page but can blink. The receiver comes first. Should a phone not let it open pages,
 * it finds out at the first Read, opens nothing that once, and the list goes by TapActivity from then on.
 */
class TapReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val what = intent.getStringExtra(Taps.WHAT) ?: return
        val which = intent.getStringExtra(Taps.WHICH) ?: ""
        val app = ctx.applicationContext
        if (what in Taps.LEAVES) {
            val sent = System.nanoTime()
            runCatching { ctx.startActivity(Intent(ctx, TapActivity::class.java).putExtras(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)) }
            later {
                Thread.sleep(3000)
                if (Taps.arrived < sent) {
                    Log.w("Feed", "pages are opened by activity from now on")
                    Store.edit(app) { it.viaActivity = true }
                    Render.all(app)
                }
            }
            return
        }
        Taps.act(app, what, which)
        if (what == "refresh") later { RefreshJob.watch(app) }
        Taps.chartFor(app, what, which)?.let { key -> later { if (Net.loadChart(app, key)) Render.all(app) } }
    }

    private fun later(work: () -> Unit) {
        val hold = goAsync()
        thread { try { work() } finally { hold.finish() } }
    }
}

class TapActivity : Activity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        Taps.arrived = System.nanoTime()
        val what = intent.getStringExtra(Taps.WHAT) ?: ""
        val which = intent.getStringExtra(Taps.WHICH) ?: ""
        if (what in Taps.LEAVES) Taps.leave(this, what, which)
        else {
            Taps.act(applicationContext, what, which)
            if (what == "refresh") thread { RefreshJob.watch(applicationContext) }
            Taps.chartFor(this, what, which)?.let { key -> thread { if (Net.loadChart(applicationContext, key)) Render.all(applicationContext) } }
        }
        finish()
    }
}
