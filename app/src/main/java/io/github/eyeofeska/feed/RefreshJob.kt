package io.github.eyeofeska.feed

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import java.util.concurrent.Executors
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Fetches the lists and pictures: every hour, and when the refresh button is tapped. */
class RefreshJob : JobService() {
    override fun onStartJob(job: JobParameters): Boolean {
        begun = true
        thread {
            try {
                refresh(applicationContext)
            } catch (e: Exception) {
                Log.w("Feed", "refresh", e)
            } finally {
                Store.look(this) { it.loading = false }
                Render.all(applicationContext)
                jobFinished(job, false)
            }
        }
        return true
    }

    override fun onStopJob(job: JobParameters): Boolean {
        Store.look(this) { it.loading = false }
        Render.all(applicationContext)
        return true
    }

    companion object {
        @Volatile private var begun = false

        fun hourly(ctx: Context) {
            val jobs = ctx.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(1) == null) jobs.schedule(JobInfo.Builder(1, ComponentName(ctx, RefreshJob::class.java))
                .setPeriodic(3600_000).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
        }

        fun now(ctx: Context) {
            begun = false
            val jobs = ctx.getSystemService(JobScheduler::class.java)
            // Android may keep a job off the network that does not say it needs one
            val job = { JobInfo.Builder(2, ComponentName(ctx, RefreshJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY) }
            // An app may start only so many jobs at once a day. Past that, an ordinary one follows within seconds
            if (jobs.schedule(job().setExpedited(true).build()) != JobScheduler.RESULT_SUCCESS) jobs.schedule(job().build())
        }

        /** A job that waits for a network does not begin. The spinner then stops, and the widget says why. The job still runs once it may. */
        fun watch(ctx: Context) {
            repeat(16) { if (begun) return else Thread.sleep(500) }
            if (begun) return
            Store.edit(ctx) { it.loading = false; it.trouble = blocked(ctx) ?: "wait" }
            Render.all(ctx)
        }

        private fun blocked(ctx: Context): String? {
            val net = ctx.getSystemService(ConnectivityManager::class.java)
            return when {
                net.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED && net.isActiveNetworkMetered -> "saver"
                net.activeNetwork == null -> "none"
                else -> null
            }
        }

        /** Tries 3 times, since one slow answer on the road says little. Null if it worked, else the trouble. */
        private fun load(ctx: Context): String? {
            var trouble = "github"
            for (wait in listOf(0L, 1500L, 4000L)) {
                Thread.sleep(wait)
                try {
                    if (Net.sync(ctx, Net.FEED, "feed.json")) Store.forget()
                    return null
                } catch (e: Exception) {
                    Log.w("Feed", "feed.json", e)
                    trouble = (e as? Refused)?.code?.toString() ?: blocked(ctx) ?: "github"
                }
            }
            return trouble
        }

        fun stop(ctx: Context) = ctx.getSystemService(JobScheduler::class.java).cancelAll()

        @Synchronized
        fun refresh(ctx: Context) {
            val now = System.currentTimeMillis() / 1000
            val trouble = load(ctx)
            val online = trouble == null
            runCatching { if (Net.sync(ctx, Net.PICKS, "picks.json")) Store.forget() }.onFailure { Log.w("Feed", "picks.json", it) }   // without it, votes and dates decide
            recordings(ctx)
            val feed = Store.feed(ctx)
            val picks = Store.picks(ctx)
            val before = Store.look(ctx) { it.plan }
            Store.edit(ctx) { s ->
                s.trouble = trouble ?: ""
                if (online) s.updated = now
                if (feed.isNotEmpty()) plan(s, feed, picks, now)
                if ((s.plan != before || s.version != BuildConfig.VERSION_CODE) && picks != null && picks.today.isNotEmpty()) { s.tab = TODAY; s.open = null; s.settle() }   // a new list: the day starts with its briefing
                if (online) s.version = BuildConfig.VERSION_CODE
            }
            Render.all(ctx, top = Store.look(ctx) { it.plan != before })   // a new day starts at its top

            val shown = pictures(ctx)
            val used = shown.map { Net.thumb(ctx, it).name }.toSet()
            Net.keep(ctx, Store.look(ctx) { it.saved })
            val old = System.currentTimeMillis() - 4 * 86400_000L
            ctx.cacheDir.listFiles()?.filter { it.isFile && it.name !in used && it.lastModified() < old }?.forEach { it.delete() }
        }

        /** Asks for the recordings of the briefing. Their sound is fetched ahead on Wi-Fi alone, else when it is played. */
        fun recordings(ctx: Context) {
            runCatching { Net.sync(ctx, Net.VOICE, "voice.json") }.onFailure { Log.w("Feed", "voice.json", it) }
            val names = Store.records(ctx).values.map { it.file }
            File(ctx.filesDir, "voice").listFiles()?.filter { old -> names.none { it.endsWith(old.name) } && !old.name.startsWith("part") }?.forEach { it.delete() }
            if (!ctx.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) thread { names.forEach { Net.loadVoice(ctx, it) } }
        }

        /** Loads the small pictures of all that the tabs show. */
        fun pictures(ctx: Context): List<Story> {
            val now = System.currentTimeMillis() / 1000
            val feed = Store.feed(ctx)
            val shown = Store.look(ctx) { s -> (s.day + s.saved + Render.TOPICS.flatMap { Logic.tab(it.id, s.day, feed, s.votes, s.undo, now, if (it.id == s.tab) s.more else 0) }).filter { it.pic }.distinctBy { it.key } }
            val pool = Executors.newFixedThreadPool(6)
            shown.forEach { x -> pool.execute { Net.loadThumb(ctx, x) } }
            pool.shutdown()
            pool.awaitTermination(90, TimeUnit.SECONDS)
            return shown
        }

        /** A new list makes a new 12, in which the best of the old may stay while they are on the list. The same list fills the places of what was voted down. */
        fun plan(s: State, feed: List<Story>, picks: Picks?, now: Long) {
            val plan = if (picks != null) "picks ${picks.at}" else "votes ${(now + java.util.TimeZone.getDefault().getOffset(now * 1000) / 1000 - 4 * 3600) / 86400}"   // a day starts at 4 in the morning
            val down = s.votes.filter { it.v < 0 }.map { it.url }.toSet()
            val news = picks?.stories.orEmpty().associateBy { it.url }
            val kept = if (plan == s.plan) s.day.filter { it.url !in down }.map { news[it.url] ?: it } else emptyList()   // points may come later than the list
            if (plan != s.plan) {
                s.past = (s.day.map { it.url } + s.past).distinct().take(120)
                s.plan = plan
                if (s.tab != SAVED) s.open = null
                s.folded = emptyList()
            }
            s.undo = null
            s.picksAt = picks?.at ?: 0
            s.day = if (kept.size >= Logic.PICKS) kept else Logic.choose(picks, feed, s.votes, s.past.toSet(), kept, now)
        }
    }
}
