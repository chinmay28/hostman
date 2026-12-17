package io.github.chinmay28.hostman.core

/**
 * Whether the app draws its own small settings button over the page.
 *
 * The app's settings are reached from the page's own "App settings" button,
 * which a page announces over the bridge ([BridgeRequest.SettingsShown]) as
 * soon as it is up. An older server's page has no such button, and nothing
 * else on screen leads to Settings, so where a loaded page has not announced
 * one the app puts a button of its own over it. Where the page has one, the
 * app adds nothing.
 */
object SettingsButton {
    /**
     * How long after a page has finished loading the app waits for it to
     * announce its button before drawing its own: the announcement is a
     * message, and can land just after the load does.
     */
    const val GRACE_MS = 1_500L

    /**
     * [pageLoaded]: a page from the server is on screen (not the starting or
     * error panel, which has a Settings button of its own) and has had
     * [GRACE_MS] to speak. [pageHasButton]: that page announced its own.
     */
    fun fallback(pageLoaded: Boolean, pageHasButton: Boolean): Boolean = pageLoaded && !pageHasButton
}
