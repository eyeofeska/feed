package io.github.eyeofeska.feed

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Fetches the lists and pictures: every hour, and when the refresh button is tapped. */
class RefreshJob : JobService() {
    override fun onStartJob(job: JobParameters): Boolean {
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
        fun hourly(ctx: Context) {
            val jobs = ctx.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(1) == null) jobs.schedule(JobInfo.Builder(1, ComponentName(ctx, RefreshJob::class.java))
                .setPeriodic(3600_000).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
        }

        fun now(ctx: Context) {
            Store.look(ctx) { it.loading = true }
            Render.all(ctx)
            val jobs = ctx.getSystemService(JobScheduler::class.java)
            val job = { JobInfo.Builder(2, ComponentName(ctx, RefreshJob::class.java)) }
            // An app may start only so many jobs at once a day. Past that, an ordinary one follows within seconds
            if (jobs.schedule(job().setExpedited(true).build()) != JobScheduler.RESULT_SUCCESS) jobs.schedule(job().setOverrideDeadline(0).build())
        }

        fun stop(ctx: Context) = ctx.getSystemService(JobScheduler::class.java).cancelAll()

        @Synchronized
        fun refresh(ctx: Context) {
            val now = System.currentTimeMillis() / 1000
            val online = runCatching { if (Net.sync(ctx, Net.FEED, "feed.json")) Store.forget() }.onFailure { Log.w("Feed", "feed.json", it) }.isSuccess
            runCatching { if (Net.sync(ctx, Net.PICKS, "picks.json")) Store.forget() }.onFailure { Log.w("Feed", "picks.json", it) }   // without it, votes and dates decide
            val feed = Store.feed(ctx)
            val picks = Store.picks(ctx)
            val before = Store.look(ctx) { it.plan }
            Store.edit(ctx) { s ->
                s.offline = !online
                if (online) s.updated = now
                if (feed.isNotEmpty()) plan(s, feed, picks, now)
                if ((s.plan != before || s.version != BuildConfig.VERSION_CODE) && picks != null && picks.today.isNotEmpty()) s.tab = TODAY   // a new list: the day starts with its briefing
                if (online) s.version = BuildConfig.VERSION_CODE
            }
            Render.all(ctx, top = Store.look(ctx) { it.plan != before })   // a new day starts at its top

            val shown = Store.look(ctx) { s -> (s.day + Render.TABS.drop(2).flatMap { Logic.tab(it.id, s.day, feed, s.votes, s.undo, now) }).filter { it.pic }.distinctBy { it.key } }
            val pool = Executors.newFixedThreadPool(6)
            shown.forEach { x -> pool.execute { Net.loadThumb(ctx, x) } }
            pool.shutdown()
            pool.awaitTermination(90, TimeUnit.SECONDS)
            val used = shown.map { Net.thumb(ctx, it).name }.toSet()
            val old = System.currentTimeMillis() - 4 * 86400_000L
            ctx.cacheDir.listFiles()?.filter { it.isFile && it.name !in used && it.lastModified() < old }?.forEach { it.delete() }
        }

        /** A new list makes a new 12. The same list fills the places of what was voted down. */
        fun plan(s: State, feed: List<Story>, picks: Picks?, now: Long) {
            val plan = if (picks != null) "picks ${picks.at}" else "votes ${(now + java.util.TimeZone.getDefault().getOffset(now * 1000) / 1000 - 4 * 3600) / 86400}"   // a day starts at 4 in the morning
            val down = s.votes.filter { it.v < 0 }.map { it.url }.toSet()
            val news = picks?.stories.orEmpty().associateBy { it.url }
            val kept = if (plan == s.plan) s.day.filter { it.url !in down }.map { news[it.url] ?: it } else emptyList()   // points may come later than the list
            if (plan != s.plan) {
                s.past = (s.day.map { it.url } + s.past).distinct().take(120)
                s.plan = plan
                s.open = null
            }
            s.undo = null
            s.picksAt = picks?.at ?: 0
            s.day = if (kept.size >= Logic.PICKS) kept else Logic.choose(picks, feed, s.votes, s.past.toSet(), kept, now)
        }
    }
}
