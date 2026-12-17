package io.github.chinmay28.hostman

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
import io.github.chinmay28.hostman.core.FailoverEvent
import java.text.DateFormat
import java.util.Date

/**
 * "Failover history": the last 20 times the app moved to another server by
 * itself, or found none answering (core/FailoverJournal), newest first, in
 * the phone's own locale and zone. Reached from the server list and from the
 * notice a failover shows.
 */
class FailoverHistoryActivity : AppCompatActivity() {
    private lateinit var store: ConfigStore
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_failover_history)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val appBar = findViewById<View>(R.id.app_bar)
        val scroll = findViewById<View>(R.id.scroll)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            appBar.setPadding(bars.left, bars.top, bars.right, 0)
            scroll.setPadding(bars.left, 0, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        store = ConfigStore(this)
        list = findViewById(R.id.list)
        render()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.failover_history, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != R.id.clear) return super.onOptionsItemSelected(item)
        confirmClear()
        return true
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun render() {
        list.removeAllViews()
        val events = store.journal().events
        if (events.isEmpty()) {
            list.addView(TextView(this).apply {
                setText(R.string.failover_history_empty)
                setTextColor(getColor(R.color.hm_muted))
            })
            return
        }
        val format = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM)
        val inflater = LayoutInflater.from(this)
        for (e in events) {
            val row = inflater.inflate(R.layout.item_failover, list, false)
            row.findViewById<TextView>(R.id.`when`).text = format.format(Date(e.at))
            row.findViewById<TextView>(R.id.what).text = when (e.kind) {
                FailoverEvent.Kind.FAILOVER -> getString(R.string.failover_history_switched, e.from, e.to.orEmpty())
                FailoverEvent.Kind.NONE_REACHABLE -> getString(R.string.failover_history_none, e.from)
            }
            row.findViewById<TextView>(R.id.why).text = getString(R.string.failover_history_reason, e.reason)
            list.addView(row)
        }
    }

    private fun confirmClear() {
        if (store.journal().events.isEmpty()) return
        AlertDialog.Builder(this)
            .setMessage(R.string.failover_clear_confirm)
            .setPositiveButton(R.string.failover_clear) { _, _ ->
                store.clearJournal()
                render()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
