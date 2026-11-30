package io.github.chinmay28.hostman

import android.content.Context
import android.content.SharedPreferences
import io.github.chinmay28.hostman.core.AppConfig
import io.github.chinmay28.hostman.core.AppMode

/**
 * The settings, kept in the shared preferences the settings screen edits
 * directly — one store, so the screen and the rest of the app never disagree.
 * The mode and the server's address are kept side by side, and neither mode
 * clears the other's.
 */
class ConfigStore(context: Context) {
    private val app = context.applicationContext
    val prefs: SharedPreferences = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(): AppConfig = AppConfig(
        mode = when (prefs.getString(KEY_MODE, null)) {
            MODE_REMOTE -> AppMode.REMOTE
            MODE_ON_PHONE -> AppMode.ON_PHONE
            else -> null
        },
        serverAddress = prefs.getString(KEY_ADDRESS, "") ?: "",
    )

    fun save(c: AppConfig) {
        prefs.edit()
            .putString(KEY_MODE, c.mode?.let(::modeValue))
            .putString(KEY_ADDRESS, c.serverAddress)
            .apply()
    }

    /** Whether to follow deployments in a notification (on unless turned off). */
    val followDeployments: Boolean get() = prefs.getBoolean(KEY_FOLLOW, true)

    companion object {
        const val FILE = "hostman"
        const val KEY_MODE = "mode"
        const val KEY_ADDRESS = "server_address"
        const val KEY_FOLLOW = "follow_deployments"

        /**
         * "on_phone" meant the Go server on the phone until the native mode
         * replaced it; a phone that chose it then opens the native mode now.
         */
        const val MODE_REMOTE = "remote"
        const val MODE_ON_PHONE = "on_phone"

        fun modeValue(m: AppMode) = if (m == AppMode.REMOTE) MODE_REMOTE else MODE_ON_PHONE
    }
}
