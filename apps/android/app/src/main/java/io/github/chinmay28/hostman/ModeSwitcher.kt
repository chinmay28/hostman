package io.github.chinmay28.hostman

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.chinmay28.hostman.core.AppConfig
import io.github.chinmay28.hostman.core.AppMode
import io.github.chinmay28.hostman.core.ModeChange
import io.github.chinmay28.hostman.core.ModeSwitch
import io.github.chinmay28.hostman.phone.NativeActivity

/**
 * Doing what core/ModeSwitch decides, from wherever the switch is pressed:
 * either main screen's menu, Settings, or the launcher shortcut. Switching
 * saves the mode and opens it; nothing of the other mode is touched.
 */
object ModeSwitcher {
    /** One tap: to the other mode. */
    fun toggle(activity: Activity) = go(activity, ModeSwitch.toggle(ConfigStore(activity).load()))

    fun to(activity: Activity, mode: AppMode) = go(activity, ModeSwitch.to(mode, ConfigStore(activity).load()))

    private fun go(activity: Activity, change: ModeChange) {
        when (change) {
            is ModeChange.Apply -> {
                ConfigStore(activity).save(change.config)
                open(activity, change.config)
                activity.finish()
            }
            // Nothing is saved: the address screen saves the server on success,
            // and Back from it lands where the switch was pressed, unchanged.
            ModeChange.NeedsAddress -> activity.startActivity(
                Intent(activity, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_ADDRESS_ONLY, true),
            )
        }
    }

    /** Opens [config]'s mode as the app's only screen. */
    fun open(context: Context, config: AppConfig) {
        refreshShortcut(context, config)
        val target = if (config.mode == AppMode.ON_PHONE) NativeActivity::class.java else MainActivity::class.java
        context.startActivity(Intent(context, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    /** The launcher's long-press entry: "Switch to server" or "Switch to phone", whichever is the other one. */
    fun refreshShortcut(context: Context, config: AppConfig = ConfigStore(context).load()) {
        if (!config.configured) return
        val label = ModeSwitch.shortcutLabel(config)
        val info = ShortcutInfoCompat.Builder(context, SHORTCUT_ID)
            .setShortLabel(label)
            .setLongLabel(ModeSwitch.switchLabel(config))
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(Intent(context, SwitchModeActivity::class.java).setAction(Intent.ACTION_VIEW))
            .build()
        runCatching { ShortcutManagerCompat.pushDynamicShortcut(context, info) }
    }

    private const val SHORTCUT_ID = "switch_mode"
}

/** The launcher shortcut's target: switches and gets out of the way. */
class SwitchModeActivity : Activity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        val config = ConfigStore(this).load()
        if (!config.configured) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }
        when (val change = ModeSwitch.toggle(config)) {
            is ModeChange.Apply -> {
                ConfigStore(this).save(change.config)
                ModeSwitcher.open(this, change.config)
            }
            ModeChange.NeedsAddress -> startActivity(
                Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_ADDRESS_ONLY, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        finish()
    }
}
