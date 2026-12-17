package io.github.chinmay28.hostman

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.chinmay28.hostman.core.AppConfig
import io.github.chinmay28.hostman.core.AppMode
import io.github.chinmay28.hostman.core.ModeSwitch
import io.github.chinmay28.hostman.core.Place

/**
 * The words for a switch — the first section of Settings uses them — and the
 * launcher's long-press "Switch to …" shortcut, which sits beside the static
 * Settings one (res/xml/shortcuts.xml). What a switch does is ModeSwitch's;
 * this only names it and pins it to the icon.
 */
object ModeShortcuts {
    private const val ID = "switch_mode"

    /** "On this phone" / "On nakedpi.local": what Settings says is showing. */
    fun here(context: Context, config: AppConfig): String = when (val p = ModeSwitch.here(config)) {
        Place.Phone -> context.getString(R.string.mode_here_phone)
        is Place.Server -> context.getString(R.string.mode_here_server, p.label)
        Place.NoServer, null -> context.getString(R.string.mode_here_none)
    }

    /** "Switch to this phone" / "Switch to nakedpi.local": where a switch goes. */
    fun there(context: Context, config: AppConfig): String = when (val p = ModeSwitch.there(config)) {
        Place.Phone -> context.getString(R.string.mode_switch_to_phone)
        is Place.Server -> context.getString(R.string.mode_switch_to_server, p.label)
        Place.NoServer -> context.getString(R.string.mode_switch_to_no_server)
    }

    /**
     * The intent a switch to [target] arrives as. It names the mode it goes
     * to rather than "the other one", so a shortcut left from before the
     * last switch opens the app instead of switching back.
     */
    fun intent(context: Context, target: AppMode, fromSettings: Boolean = false): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_SWITCH)
            .putExtra(MainActivity.EXTRA_TARGET, target.name)
            .putExtra(MainActivity.EXTRA_FROM_SETTINGS, fromSettings)

    /** The shortcut was used: lets the launcher rank it among the app's others. */
    fun used(context: Context) {
        runCatching { ShortcutManagerCompat.reportShortcutUsed(context, ID) }
    }

    /** Puts the shortcut for the switch [config] would make, or takes it away where none is offered. */
    fun update(context: Context, config: AppConfig, canRunHere: Boolean) {
        runCatching {
            if (!ModeSwitch.offered(config, canRunHere)) {
                ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(ID))
                return
            }
            val target = ModeSwitch.other(config.mode)
            val info = ShortcutInfoCompat.Builder(context, ID)
                .setShortLabel(
                    context.getString(if (target == AppMode.ON_PHONE) R.string.mode_shortcut_phone else R.string.mode_shortcut_server),
                )
                .setLongLabel(there(context, config))
                .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
                .setIntent(intent(context, target))
                .build()
            ShortcutManagerCompat.setDynamicShortcuts(context, listOf(info))
        }
    }
}
