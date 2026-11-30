package io.github.chinmay28.hostman.core.phone

import java.io.Closeable

/** Where and as whom to connect. [hostKey] empty means trust on first use. sshx.Target. */
data class SshTarget(val address: String, val port: Int, val user: String, val hostKey: String)

sealed interface SshAuth {
    data class Key(val key: SshKey) : SshAuth
    /** For the one-time setup that installs the phone's key; never stored. */
    data class Password(val password: String) : SshAuth
}

/** The host presented a different key from the one pinned at first contact. sshx.ErrHostKeyChanged. */
class HostKeyChanged(nowFingerprint: String) :
    Exception("host key changed since it was first trusted (now $nowFingerprint)")

/** The host refused the credentials. sshx.ErrAuthFailed. */
class AuthFailed(user: String, address: String) : Exception("authentication failed for $user@$address")

/** Lets a running command be stopped from another thread. */
class Cancel {
    @Volatile
    var canceled = false
        private set
    private val hooks = ArrayList<() -> Unit>()

    fun cancel() {
        val run = synchronized(this) {
            if (canceled) return
            canceled = true
            hooks.toList()
        }
        run.forEach { runCatching(it) }
    }

    /** Runs [hook] on cancel, or now if already canceled. */
    fun onCancel(hook: () -> Unit) {
        val now = synchronized(this) {
            if (!canceled) hooks += hook
            canceled
        }
        if (now) hook()
    }
}

/** A live connection to a host. sshx.Client. */
interface SshSession : Closeable {
    /** The key the host presented, as an authorized_keys line; callers pin it. */
    val hostKey: String

    /** Runs [command] to completion; a non-zero exit is a result, not an error. */
    fun run(command: String, stdin: String = ""): CommandResult

    /**
     * Runs [command] with stdout and stderr merged into [output] as it
     * arrives, and returns its exit status. A [cancel] ends it.
     */
    fun stream(command: String, output: (String) -> Unit, cancel: Cancel): Int
}

/** Opens connections. The app's is JSch; tests use a fake. */
fun interface Ssh {
    fun connect(target: SshTarget, auth: SshAuth): SshSession
}
