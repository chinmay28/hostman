package io.github.chinmay28.hostman.phone

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.mutableLongStateOf
import androidx.core.content.ContextCompat
import io.github.chinmay28.hostman.ConfigStore
import io.github.chinmay28.hostman.DevFlash
import io.github.chinmay28.hostman.ModeSwitcher
import io.github.chinmay28.hostman.R
import io.github.chinmay28.hostman.SetupActivity
import io.github.chinmay28.hostman.core.AppMode
import io.github.chinmay28.hostman.core.ModeSwitch
import io.github.chinmay28.hostman.phone.ui.HostManTheme
import io.github.chinmay28.hostman.phone.ui.NativeApp
import io.github.chinmay28.hostman.phone.ui.PhoneModel
import io.github.chinmay28.hostman.phone.ui.Shell

/**
 * "Run on this phone": HostMan as a native app. No server process and no web
 * view — the screens are Compose (phone/ui), the data is Room (phone/data),
 * and every decision is the core's (core/phone), ported from the server.
 */
class NativeActivity : ComponentActivity(), Shell {
    private val model: PhoneModel by viewModels()
    private val start = mutableLongStateOf(0L)

    private var pendingSave: String? = null
    private var pendingOpen: ((String) -> Unit)? = null

    private val save = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val text = pendingSave ?: return@registerForActivityResult
        pendingSave = null
        if (uri != null) {
            runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }
                .onSuccess { toast(getString(R.string.phone_exported)) }
                .onFailure { toast(it.message ?: "Could not save the file.") }
        }
    }

    private val open = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val cb = pendingOpen ?: return@registerForActivityResult
        pendingOpen = null
        if (uri != null) {
            runCatching { contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) } }
                .onSuccess(cb)
                .onFailure { toast(it.message ?: "Could not read the file.") }
        }
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val config = ConfigStore(this).load()
        // Opened from a notification or a stale task after a switch to the server.
        if (config.mode != AppMode.ON_PHONE) {
            if (config.configured) ModeSwitcher.open(this, config) else startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }
        ModeSwitcher.refreshShortcut(this, config)
        start.longValue = intent?.getLongExtra(EXTRA_DEPLOYMENT, 0) ?: 0
        setContent { HostManTheme { NativeApp(model, this, start.longValue) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getLongExtra(EXTRA_DEPLOYMENT, 0).takeIf { it > 0 }?.let { start.longValue = it }
    }

    // --- Shell ---

    override val where: String get() = ModeSwitch.where(ConfigStore(this).load())
    override val switchLabel: String get() = ModeSwitch.switchLabel(ConfigStore(this).load())
    override val serverAddress: String get() = ConfigStore(this).load().server?.toString().orEmpty()

    override fun switchMode() = ModeSwitcher.toggle(this)

    override fun devFlash() = DevFlash.show(this)

    override fun runDeployment(id: Long) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        NativeDeployService.run(this, id)
    }

    override fun cancelDeployment(id: Long) = NativeDeployService.cancel(this, id)

    override fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            toast(getString(R.string.no_app_for_link))
        }
    }

    override fun saveFile(name: String, text: String) {
        pendingSave = text
        save.launch(name)
    }

    override fun openFile(onText: (String) -> Unit) {
        pendingOpen = onText
        open.launch(arrayOf("application/json", "text/plain", "*/*"))
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    companion object {
        /** A deployment to open: its notification was tapped. */
        const val EXTRA_DEPLOYMENT = "io.github.chinmay28.hostman.PHONE_DEPLOYMENT"
    }
}

