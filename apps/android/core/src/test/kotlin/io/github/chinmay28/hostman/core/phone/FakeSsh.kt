package io.github.chinmay28.hostman.core.phone

/**
 * An [Ssh] whose hosts are a function: every command is recorded, and
 * [answer] decides what it says. [presentedKey] is the host key it shows.
 */
class FakeSsh(
    var presentedKey: String = "ssh-ed25519 AAAAhostkey",
    var refuse: ((SshTarget, SshAuth) -> Exception?) = { _, _ -> null },
    var answer: (String, String) -> CommandResult = { _, _ -> CommandResult("", "", 0) },
) : Ssh {
    val commands = mutableListOf<String>()
    val stdins = mutableListOf<String>()
    val auths = mutableListOf<SshAuth>()

    /** What [SshSession.stream] prints before exiting with [answer]'s status. */
    var streamed: List<String> = emptyList()

    /** Called between streamed chunks, to cancel part way, say. */
    var duringStream: () -> Unit = {}

    override fun connect(target: SshTarget, auth: SshAuth): SshSession {
        refuse(target, auth)?.let { throw it }
        if (target.hostKey.isNotEmpty() && target.hostKey != presentedKey) throw HostKeyChanged("SHA256:other")
        auths += auth
        return object : SshSession {
            override val hostKey = presentedKey
            override fun run(command: String, stdin: String): CommandResult {
                commands += command
                stdins += stdin
                return answer(command, stdin)
            }
            override fun stream(command: String, output: (String) -> Unit, cancel: Cancel): Int {
                commands += command
                for (chunk in streamed) {
                    if (cancel.canceled) return -1
                    output(chunk)
                    duringStream()
                }
                if (cancel.canceled) return -1
                return answer(command, "").exitCode
            }
            override fun close() {}
        }
    }
}
