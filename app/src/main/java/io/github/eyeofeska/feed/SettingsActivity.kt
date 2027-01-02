package io.github.eyeofeska.feed

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {
    private val widgets get() = AppWidgetManager.getInstance(this)
    private val mine get() = ComponentName(this, FeedWidget::class.java)

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        // When the launcher opens this for a widget, it wants to hear that all is well
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (id != AppWidgetManager.INVALID_APPWIDGET_ID) setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        setContentView(R.layout.settings)

        findViewById<Button>(R.id.add).setOnClickListener {
            if (!widgets.isRequestPinAppWidgetSupported || !widgets.requestPinAppWidget(mine, null, null)) Toast.makeText(this, R.string.add_by_hand, Toast.LENGTH_LONG).show()
        }
        val percent = findViewById<TextView>(R.id.percent)
        findViewById<SeekBar>(R.id.ground).apply {
            progress = Store.look(context) { it.ground }
            percent.text = getString(R.string.ground, progress)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, byHand: Boolean) { percent.text = getString(R.string.ground, value) }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {
                    Store.edit(context) { it.ground = bar.progress }
                    Render.all(applicationContext)
                }
            })
        }
        findViewById<Button>(R.id.saver).setOnClickListener { runCatching { startActivity(Taps.saver(this)) } }
        findViewById<Button>(R.id.share).setOnClickListener {
            val text = Store.look(this) { s -> s.votes.joinToString("\n", getString(R.string.votes_head) + "\n", transform = Backup::line) }
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
        }
        findViewById<Button>(R.id.backup).setOnClickListener {
            pick(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").putExtra(Intent.EXTRA_TITLE, "feed-backup.json"), 1)
        }
        findViewById<Button>(R.id.restore).setOnClickListener { pick(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), 2) }
        findViewById<TextView>(R.id.version).text = getString(R.string.version, BuildConfig.VERSION_NAME)
    }

    private fun pick(what: Intent, code: Int) {
        runCatching { startActivityForResult(what.addCategory(Intent.CATEGORY_OPENABLE), code) }
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        val file = data?.data?.takeIf { result == RESULT_OK } ?: return
        val said = runCatching {
            if (code == 1) {
                contentResolver.openOutputStream(file, "wt")!!.use { it.write(Store.look(this) { s -> Backup.write(s) }.toByteArray()) }
                getString(R.string.backed_up)
            } else {
                val text = contentResolver.openInputStream(file)!!.use { String(it.readBytes()) }
                val (votes, stories) = Store.edit(this) { s -> Backup.read(s, text) }
                Render.all(applicationContext)
                RefreshJob.now(applicationContext)   // brings their pictures
                getString(R.string.restored, votes, stories)
            }
        }.getOrDefault(getString(R.string.no_backup))
        Toast.makeText(this, said, Toast.LENGTH_LONG).show()
    }

    override fun onResume() {
        super.onResume()
        val held = getSystemService(ConnectivityManager::class.java).restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        for (id in listOf(R.id.saver, R.id.saver_help)) findViewById<View>(id).visibility = if (held) View.VISIBLE else View.GONE
        findViewById<View>(R.id.add).visibility = if (widgets.getAppWidgetIds(mine).isEmpty()) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.status).text = Store.look(this) { s ->
            fun time(at: Long) = DateUtils.formatDateTime(this, at * 1000, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
            listOf(
                if (s.updated == 0L) getString(R.string.never) else getString(R.string.updated, time(s.updated)),
                if (s.picksAt == 0L) getString(R.string.by_votes) else getString(R.string.by_claude, time(s.picksAt)),
                getString(R.string.votes, s.votes.count { it.v > 0 }, s.votes.count { it.v < 0 }),
            ).joinToString("\n")
        }
    }
}
