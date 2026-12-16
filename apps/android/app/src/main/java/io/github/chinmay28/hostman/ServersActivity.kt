package io.github.chinmay28.hostman

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.chinmay28.hostman.core.AppMode
import io.github.chinmay28.hostman.core.ModeChange
import io.github.chinmay28.hostman.core.ModeSwitch
import io.github.chinmay28.hostman.core.ServerList
import kotlin.concurrent.thread

/**
 * "Connect to a server": the servers the app knows, in the order failover
 * tries them (core/ServerList decides every change; this shows it and saves
 * it). Tap one to use it now, edit, move or remove it.
 *
 * Saved as it is changed, like Settings; the main screen picks a new server
 * in use up when it comes back.
 */
class ServersActivity : AppCompatActivity() {
    private lateinit var store: ConfigStore
    private lateinit var list: LinearLayout
    private lateinit var empty: View

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_servers)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val appBar = findViewById<View>(R.id.app_bar)
        val scroll = findViewById<View>(R.id.scroll)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            appBar.setPadding(bars.left, bars.top, bars.right, 0)
            scroll.setPadding(bars.left, 0, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        store = ConfigStore(this)
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        findViewById<View>(R.id.add).setOnClickListener { edit(-1) }
        findViewById<View>(R.id.find).setOnClickListener { discover() }
        render()
        // Switched to a server with none in the list: ask for one at once.
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_ADD, false)) edit(-1)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.servers, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != R.id.history) return super.onOptionsItemSelected(item)
        startActivity(Intent(this, FailoverHistoryActivity::class.java))
        return true
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val servers = store.load().servers
        list.removeAllViews()
        empty.visibility = if (servers.isEmpty) View.VISIBLE else View.GONE
        val inflater = LayoutInflater.from(this)
        servers.entries.forEachIndexed { i, e ->
            val row = inflater.inflate(R.layout.item_server, list, false)
            row.findViewById<TextView>(R.id.position).text = getString(R.string.servers_position, i + 1)
            row.findViewById<TextView>(R.id.label).text = e.label
            row.findViewById<TextView>(R.id.address).text = e.address
            row.findViewById<View>(R.id.in_use).visibility = if (i == servers.active) View.VISIBLE else View.GONE
            row.setOnClickListener { actions(i) }
            list.addView(row)
        }
    }

    /** What can be done with the server at [i]. */
    private fun actions(i: Int) {
        val c = store.load()
        val servers = c.servers
        if (i !in servers.entries.indices) return
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (i != servers.active || c.mode != AppMode.REMOTE) options += getString(R.string.servers_use) to { use(i) }
        options += getString(R.string.servers_edit) to { edit(i) }
        if (i > 0) options += getString(R.string.servers_move_up) to { save(servers.moveUp(i)) }
        if (i < servers.size - 1) options += getString(R.string.servers_move_down) to { save(servers.moveDown(i)) }
        options += getString(R.string.servers_remove) to { remove(i) }
        AlertDialog.Builder(this)
            .setTitle(servers.entries[i].label)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .show()
    }

    /**
     * Saves [next] as the list. The moment it reaches a second server is the
     * moment failover becomes possible, and so when the app asks to notify.
     */
    private fun save(next: ServerList) {
        val before = store.load()
        store.save(before.copy(servers = next))
        render()
        if (before.servers.size < 2 && next.size >= 2 && Build.VERSION.SDK_INT >= 33) {
            FailoverNotice.explainThenAsk(this) { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    /**
     * Use the server at [i] now: a choice, not a failover, so nothing is
     * announced or journalled. From the phone it is also the switch to
     * "Connect to a server", decided as every switch is (core/ModeSwitch).
     */
    private fun use(i: Int) {
        val c = store.load()
        var next = c.copy(servers = c.servers.use(i))
        if (c.mode != AppMode.REMOTE && ModeSwitch.check(AppMode.REMOTE, next, LocalServer.available(this)) == ModeChange.Apply) {
            next = next.copy(mode = AppMode.REMOTE)
        }
        store.save(next)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    private fun remove(i: Int) {
        val c = store.load()
        val e = c.servers.entries.getOrNull(i) ?: return
        c.servers.remove(i, inServerMode = c.mode == AppMode.REMOTE).fold(
            onSuccess = { next ->
                AlertDialog.Builder(this)
                    .setMessage(getString(R.string.servers_remove_confirm, e.label))
                    .setPositiveButton(R.string.servers_remove) { _, _ -> save(next) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            },
            onFailure = { lastOne(it.message.orEmpty()) },
        )
    }

    /**
     * The last server, in server mode: the app would have nothing to open.
     * The way out is the one there always was — HostMan on this phone —
     * where this phone can run it.
     */
    private fun lastOne(why: String) {
        val b = AlertDialog.Builder(this).setMessage(why).setPositiveButton(android.R.string.ok, null)
        if (LocalServer.available(this)) {
            b.setNeutralButton(R.string.servers_use_phone) { _, _ ->
                val c = store.load()
                if (ModeSwitch.check(AppMode.ON_PHONE, c, true) == ModeChange.Apply) {
                    store.save(c.copy(mode = AppMode.ON_PHONE))
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                    finish()
                }
            }
        }
        b.show()
    }

    /** Adds a server ([index] -1) or edits the one at [index]; the dialog stays up until the address reads. */
    private fun edit(index: Int, address: String? = null, name: String? = null) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_server, LinearLayout(this), false)
        val addressLayout = view.findViewById<TextInputLayout>(R.id.address_layout)
        val addressField = view.findViewById<TextInputEditText>(R.id.address)
        val nameField = view.findViewById<TextInputEditText>(R.id.name)
        val existing = store.load().servers.entries.getOrNull(index)
        addressField.setText(address ?: existing?.address.orEmpty())
        nameField.setText(name ?: existing?.name.orEmpty())
        addressField.doAfterTextChanged { addressLayout.error = null }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (index < 0) R.string.servers_add else R.string.servers_edit)
            .setView(view)
            .setPositiveButton(R.string.servers_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val servers = store.load().servers
                val a = addressField.text.toString()
                val n = nameField.text.toString()
                val r = if (index < 0) servers.add(a, n) else servers.edit(index, a, n)
                r.fold(
                    onSuccess = {
                        dialog.dismiss()
                        save(it)
                    },
                    onFailure = { addressLayout.error = it.message },
                )
            }
        }
        dialog.show()
    }

    /** Lists the HostMans that answer on this Wi-Fi; picking one opens it in the add dialog, to name it. */
    private fun discover() {
        val waiting = AlertDialog.Builder(this).setMessage(R.string.setup_finding).show()
        thread(name = "hostman-discovery") {
            val found = LanDiscovery.find(this)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                waiting.dismiss()
                if (found.isEmpty()) {
                    AlertDialog.Builder(this).setMessage(R.string.setup_found_none).setPositiveButton(android.R.string.ok, null).show()
                    return@runOnUiThread
                }
                AlertDialog.Builder(this)
                    .setTitle(R.string.pref_find)
                    .setItems(found.map { getString(R.string.setup_found_item, it.name, it.origin.toString()) }.toTypedArray()) { _, i ->
                        edit(-1, found[i].origin.toString(), found[i].name)
                    }
                    .show()
            }
        }
    }

    companion object {
        /** Open the add dialog straight away: a switch to a server found the list empty. */
        const val EXTRA_ADD = "io.github.chinmay28.hostman.ADD_SERVER"
    }
}
