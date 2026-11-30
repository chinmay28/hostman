package io.github.chinmay28.hostman.core

/** What a switch between the two modes does. */
sealed interface ModeChange {
    /** Save [config] and open its mode. Nothing else changes: the other mode's data stays. */
    data class Apply(val config: AppConfig) : ModeChange

    /**
     * A server is wanted but none has been named yet. Nothing is saved: the
     * address screen comes next, a good address saves REMOTE with it, and
     * Back leaves the app exactly as it was.
     */
    data object NeedsAddress : ModeChange
}

/**
 * The switch between "Connect to a server" and "Run on this phone", kept
 * here so the setup screen, both main screens, Settings and the launcher
 * shortcut all decide it the same way.
 */
object ModeSwitch {
    /** The other mode: what one tap on "switch" goes to. */
    fun other(config: AppConfig): AppMode =
        if (config.mode == AppMode.ON_PHONE) AppMode.REMOTE else AppMode.ON_PHONE

    /** What going to [target] does from [config]. */
    fun to(target: AppMode, config: AppConfig): ModeChange = when (target) {
        AppMode.ON_PHONE -> ModeChange.Apply(config.copy(mode = AppMode.ON_PHONE))
        AppMode.REMOTE -> if (config.server != null) {
            ModeChange.Apply(config.copy(mode = AppMode.REMOTE, serverAddress = config.server.toString()))
        } else {
            ModeChange.NeedsAddress
        }
    }

    /** One tap: to the other mode. */
    fun toggle(config: AppConfig): ModeChange = to(other(config), config)

    /** The address screen answered [address]: switch to it, or say why not. */
    fun withAddress(config: AppConfig, address: String): Result<AppConfig> =
        Origin.parse(address).map { config.copy(mode = AppMode.REMOTE, serverAddress = it.toString()) }

    /** Where HostMan is right now, always on screen: "On this phone" or the server. */
    fun where(config: AppConfig): String = when (config.mode) {
        AppMode.ON_PHONE -> ON_PHONE_LABEL
        AppMode.REMOTE -> config.server?.let(::serverName) ?: "No server chosen"
        null -> "Not set up"
    }

    /** The switch's own label: where one tap would take you. */
    fun switchLabel(config: AppConfig): String = when (other(config)) {
        AppMode.ON_PHONE -> "Run on this phone"
        AppMode.REMOTE -> config.server?.let { "Use a server ($it)" } ?: "Use a server…"
    }

    /** The launcher shortcut's short label, which has ten characters to work with on some launchers. */
    fun shortcutLabel(config: AppConfig): String =
        if (other(config) == AppMode.ON_PHONE) "Switch to phone" else "Switch to server"

    const val ON_PHONE_LABEL = "On this phone"

    /** A server as the person would name it: its host, and the port when it is not the default. */
    fun serverName(o: Origin): String = o.toString().substringAfter("://").removeSuffix("/")
}
