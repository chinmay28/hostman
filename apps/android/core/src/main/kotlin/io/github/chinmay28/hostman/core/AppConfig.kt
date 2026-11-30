package io.github.chinmay28.hostman.core

/** How the app runs HostMan. */
enum class AppMode {
    /** A thin client: HostMan runs on another machine (a Pi), and the app shows its page. */
    REMOTE,

    /**
     * Native: the app is HostMan, on this phone, with its own database and
     * SSH key, and no server or web view at all (see phone/).
     */
    ON_PHONE,
}

/**
 * Everything the person chose about where HostMan is.
 *
 * Both modes' state is kept side by side and neither is ever cleared by the
 * other: switching to the phone keeps the server's address, and switching to
 * a server leaves the phone's hosts and apps where they are.
 */
data class AppConfig(
    /** Null until the first-run screen has been answered. */
    val mode: AppMode? = null,

    /** REMOTE: the server, as typed; [Origin.parse] reads it. Kept while on the phone. */
    val serverAddress: String = "",
) {
    val configured: Boolean get() = mode != null

    /** The server's origin, or null while none has been set. */
    val server: Origin? get() = Origin.parse(serverAddress).getOrNull()

    /** The origin the web view opens, or a reason it has none. Only REMOTE has one. */
    fun origin(): Result<Origin> = when (mode) {
        null -> Result.failure(IllegalStateException("Choose how to run HostMan first."))
        AppMode.REMOTE -> Origin.parse(serverAddress)
        AppMode.ON_PHONE -> Result.failure(IllegalStateException("HostMan runs on this phone; there is no server to open."))
    }
}
