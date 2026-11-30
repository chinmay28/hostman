package io.github.chinmay28.hostman.core.phone

/**
 * Shell words, the way the server builds them (sshx.Quote, deploy.ShellQuote,
 * hostops.asUser and hostops.elevate). Every value a person typed reaches a
 * host as one quoted word, never as text the shell parses.
 */
object Shell {
    /** [s] as a single POSIX shell word, always quoted. sshx.Quote. */
    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /**
     * Values the shell cannot do anything interesting with, left unquoted so
     * the command stays readable in the confirmation and the log.
     */
    private val shellSafe = Regex("^[A-Za-z0-9._:/@=+,-]+$")

    /** [s] as one shell word, quoted only where it needs to be. deploy.ShellQuote. */
    fun shellQuote(s: String): String = if (shellSafe.matches(s)) s else quote(s)

    /** `sh -c SCRIPT hostman ARGS...`: every argument arrives as "$1", "$2". */
    fun asUser(script: String, vararg args: String): String = buildString {
        append("sh -c ")
        append(quote(script))
        append(" hostman")
        for (a in args) {
            append(' ')
            append(quote(a))
        }
    }

    /** [asUser], as root wherever passwordless sudo is available, else as the user. */
    fun elevate(script: String, vararg args: String): String {
        val plain = asUser(script, *args)
        return "if sudo -n true 2>/dev/null; then sudo -n -- $plain; else $plain; fi"
    }

    /** The last line of stderr, else of stdout, else [fallback]. hostops.failure and hosts.commandError. */
    fun lastLine(stderr: String, stdout: String): String? {
        for (stream in listOf(stderr, stdout)) {
            val msg = stream.trim()
            if (msg.isNotEmpty()) return msg.split('\n').last().trim()
        }
        return null
    }
}

/** What one command on a host said. sshx.Result. */
data class CommandResult(val stdout: String, val stderr: String, val exitCode: Int)
