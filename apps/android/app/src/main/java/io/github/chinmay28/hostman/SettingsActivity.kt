package io.github.chinmay28.hostman

import android.os.Bundle
import android.text.InputType
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.appbar.MaterialToolbar
import io.github.chinmay28.hostman.core.AppMode
import io.github.chinmay28.hostman.core.Origin
import kotlin.concurrent.thread

/**
 * The thin client's own settings: which server, and the switch to running
 * HostMan on this phone. Everything about hosts and apps is in HostMan's web
 * interface (or, on the phone, the native app's own Settings tab).
 *
 * Changes are saved as they are made; the main screen picks them up when it
 * comes back, reconnecting as needed.
 */
class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        // Edge to edge (always, from Android 15): the toolbar's background
        // runs up under the status bar while its contents stay below it, and
        // the list keeps clear of the navigation bar and any cutout.
        val appBar = findViewById<View>(R.id.app_bar)
        val container = findViewById<View>(R.id.settings_container)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            appBar.setPadding(bars.left, bars.top, bars.right, 0)
            container.setPadding(bars.left, 0, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().replace(R.id.settings_container, SettingsFragment()).commit()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    class SettingsFragment : PreferenceFragmentCompat() {
        private lateinit var store: ConfigStore

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceManager.sharedPreferencesName = ConfigStore.FILE
            setPreferencesFromResource(R.xml.preferences, rootKey)
            store = ConfigStore(requireContext())

            // The mode itself lives under KEY_MODE, as ConfigStore reads it;
            // the switch only shows it, and switching goes through
            // ModeSwitcher like every other way of switching.
            val runOnPhone = findPreference<SwitchPreferenceCompat>(KEY_RUN_ON_PHONE)!!
            runOnPhone.isChecked = store.load().mode == AppMode.ON_PHONE
            runOnPhone.setOnPreferenceChangeListener { _, on ->
                ModeSwitcher.to(requireActivity(), if (on == true) AppMode.ON_PHONE else AppMode.REMOTE)
                false
            }

            findPreference<EditTextPreference>(ConfigStore.KEY_ADDRESS)!!.apply {
                setOnBindEditTextListener { it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
                setOnPreferenceChangeListener { pref, v ->
                    Origin.parse(v as String).fold(
                        onSuccess = { o ->
                            // Stored the way it will be read back: the origin, spelled out.
                            (pref as EditTextPreference).text = o.toString()
                            false
                        },
                        onFailure = { message(it.message ?: "That is not an address."); false },
                    )
                }
            }

            findPreference<Preference>("find_servers")!!.setOnPreferenceClickListener { discover(); true }
            findPreference<Preference>("version")!!.summary = BuildConfig.VERSION_NAME
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            // The last rows scroll up clear of the navigation bar, rather than
            // the list stopping short of it with a dead band underneath.
            listView.clipToPadding = false
        }

        private fun discover() {
            val ctx = requireContext()
            val waiting = AlertDialog.Builder(ctx).setMessage(R.string.setup_finding).show()
            thread(name = "hostman-discovery") {
                val servers = LanDiscovery.find(ctx)
                activity?.runOnUiThread {
                    waiting.dismiss()
                    if (servers.isEmpty()) {
                        message(getString(R.string.setup_found_none))
                        return@runOnUiThread
                    }
                    AlertDialog.Builder(ctx)
                        .setTitle(R.string.pref_find)
                        .setItems(servers.map { "${it.name}\n${it.origin}" }.toTypedArray()) { _, i ->
                            findPreference<EditTextPreference>(ConfigStore.KEY_ADDRESS)!!.text = servers[i].origin.toString()
                        }
                        .show()
                }
            }
        }

        private fun message(text: String) {
            AlertDialog.Builder(requireContext()).setMessage(text).setPositiveButton(android.R.string.ok, null).show()
        }

        private companion object {
            const val KEY_RUN_ON_PHONE = "run_on_phone"
        }
    }
}
