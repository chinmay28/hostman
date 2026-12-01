package io.github.chinmay28.hostman.core

/** What happens when the person flips the app between its two modes. */
sealed interface ModeChange {
    /** Nothing stands in the way: save the new mode. */
    data object Apply : ModeChange

    /** HostMan cannot run here: this build or this processor has no server. */
    data object Unavailable : ModeChange

    /**
     * Thin client with no usable server address yet. The mode is still
     * saved — the other mode's settings are kept either way — but the
     * address has to be asked for before the app can open anything.
     */
    data object NeedsAddress : ModeChange
}

/** What one tap on "Switch" (the strip above the page, or the launcher shortcut) does. */
sealed interface SwitchAction {
    /** Save [to] as the mode and reopen the app in it; the other mode's settings stay as they are. */
    data class Go(val to: AppMode) : SwitchAction

    /** Already in that mode (a shortcut from before the last switch): just open the app. */
    data object Stay : SwitchAction

    /**
     * To a server, but none is remembered: ask for its address (typed or
     * found on the network) without saving anything, so backing out leaves
     * the app as it was.
     */
    data object AskAddress : SwitchAction

    /** To the phone, on a build or processor with no server in it. */
    data object Unavailable : SwitchAction
}

/** Where the app is showing HostMan from, or would after a switch: what the strip and the shortcut name. */
sealed interface Place {
    data object Phone : Place

    /** A server elsewhere, named by [label] (see [ModeSwitch.label]). */
    data class Server(val label: String) : Place

    /** A server, but no address remembered yet. */
    data object NoServer : Place
}

/**
 * The decisions behind every mode switch — Settings' switch, the strip above
 * the page and the launcher shortcut — kept here so they are the same
 * wherever a switch is offered and can be tested without Android.
 */
object ModeSwitch {
    fun check(target: AppMode, config: AppConfig, canRunHere: Boolean): ModeChange = when (target) {
        AppMode.ON_PHONE -> if (canRunHere) ModeChange.Apply else ModeChange.Unavailable
        AppMode.REMOTE -> if (Origin.parse(config.serverAddress).isSuccess) ModeChange.Apply else ModeChange.NeedsAddress
    }

    /** The mode a switch from [current] goes to. */
    fun other(current: AppMode?): AppMode = if (current == AppMode.ON_PHONE) AppMode.REMOTE else AppMode.ON_PHONE

    /** What a tap asking for [target] does, from [config]. */
    fun switchTo(target: AppMode, config: AppConfig, canRunHere: Boolean): SwitchAction = when {
        config.mode == target -> SwitchAction.Stay
        else -> when (check(target, config, canRunHere)) {
            ModeChange.Apply -> SwitchAction.Go(target)
            ModeChange.NeedsAddress -> SwitchAction.AskAddress
            ModeChange.Unavailable -> SwitchAction.Unavailable
        }
    }

    /**
     * Whether a switch is worth offering at all: not when the only other
     * mode is one this phone cannot run (a thin-client build, or a processor
     * the server is not built for), and not before the first screen.
     */
    fun offered(config: AppConfig, canRunHere: Boolean): Boolean = when (config.mode) {
        null -> false
        AppMode.ON_PHONE -> true
        AppMode.REMOTE -> canRunHere
    }

    /** Where [mode] shows HostMan from, given the remembered settings. */
    fun place(mode: AppMode, config: AppConfig): Place = when (mode) {
        AppMode.ON_PHONE -> Place.Phone
        AppMode.REMOTE -> Origin.parse(config.serverAddress).fold(
            onSuccess = { Place.Server(label(it)) },
            onFailure = { Place.NoServer },
        )
    }

    /** What the strip says the app is showing now (null before the first screen). */
    fun here(config: AppConfig): Place? = config.mode?.let { place(it, config) }

    /** What the Switch action and the launcher shortcut name: the other mode. */
    fun there(config: AppConfig): Place = place(other(config.mode), config)

    /**
     * A server's short name for one line: its host, with the port only when
     * it is not the one the address would have had anyway (HostMan's 8899 for
     * http, 443 for https).
     */
    fun label(o: Origin): String {
        val host = if (o.host.contains(':')) "[${o.host}]" else o.host
        val usual = if (o.secure) o.port == 443 else o.port == Origin.DEFAULT_PORT || o.port == 80
        return if (usual) host else "$host:${o.port}"
    }

    /**
     * Whether "Serve other devices on this network" may be turned on: only
     * with a PIN for them to sign in with (see [AppConfig.pinGoodEnough]).
     */
    fun canShare(config: AppConfig): Boolean = AppConfig.pinGoodEnough(config.pin)
}
