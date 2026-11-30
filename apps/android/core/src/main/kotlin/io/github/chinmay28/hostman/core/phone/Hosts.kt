package io.github.chinmay28.hostman.core.phone

/** What Test connection found. hosts.TestResult. */
data class TestResult(
    val ok: Boolean,
    val error: String = "",
    val sudoOk: Boolean = false,
    val hostname: String = "",
    val os: String = "",
    val kernel: String = "",
    val arch: String = "",
    val hints: List<String> = emptyList(),
)

data class ProvisionStep(val name: String, val ok: Boolean, val detail: String = "")

/** What Set up access did, step by step. hosts.ProvisionResult. */
data class ProvisionResult(
    val ok: Boolean = false,
    val error: String = "",
    val sudoOk: Boolean = false,
    val steps: List<ProvisionStep> = emptyList(),
    val hints: List<String> = emptyList(),
)

/**
 * Hosts over SSH: connecting with the pinned key, the probe, Test connection
 * and Set up access (server/internal/hosts). [key] is read when it is needed,
 * so a rotated key is used from the next connection on.
 */
class HostService(
    private val store: PhoneStore,
    private val ssh: Ssh,
    private val key: () -> SshKey,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Connects with the phone's key, pinning the host key on first contact. */
    fun connect(h: Host): SshSession {
        val s = ssh.connect(SshTarget(h.address, h.port, h.username, h.hostKey), SshAuth.Key(key()))
        pin(h, s)
        return s
    }

    private fun pin(h: Host, s: SshSession) {
        if (h.hostKey.isEmpty() && s.hostKey.isNotEmpty()) store.setHostKey(h.id, s.hostKey)
    }

    /** Runs one command on [h] in a connection of its own. */
    fun run(h: Host, command: String, stdin: String = ""): CommandResult = connect(h).use { it.run(command, stdin) }

    /** Connects, reads the host, and records what it found — or why it could not. */
    fun probe(h: Host): ProbeResult {
        try {
            val res = connect(h).use { it.run(Scripts.probe) }
            if (res.exitCode != 0 && res.stdout.isBlank()) {
                throw IllegalStateException("probe failed (exit ${res.exitCode}): ${res.stderr.trim()}")
            }
            val p = Probe.parse(res.stdout, clock())
            store.changeHost(h.id) { it.online(p.facts, clock()) }
            store.insertSample(h.id, p.sample)
            return p
        } catch (e: Exception) {
            val status = if (e is HostKeyChanged) HostStatus.ERROR else HostStatus.OFFLINE
            store.changeHost(h.id) { it.failed(status, message(e)) }
            throw e
        }
    }

    fun test(h: Host): TestResult {
        val p = try {
            probe(h)
        } catch (e: Exception) {
            val hints = if (e is HostKeyChanged) {
                listOf(KEY_CHANGED_HINT)
            } else {
                listOf(
                    "Set up access with the host's password and HostMan will authorize its own key.",
                    "Or add HostMan's public key to ~${h.username}/.ssh/authorized_keys on the host by hand (see Settings).",
                    "Check the address, port and username, and that the host is powered on and reachable.",
                )
            }
            return TestResult(ok = false, error = message(e), hints = hints)
        }
        val hints = if (p.facts.sudoOk) {
            emptyList()
        } else {
            listOf(
                "Passwordless sudo is not enabled for ${h.username}. Deploys that need root will fail until it is — set up access with the host's password, or run the command in Settings.",
            )
        }
        return TestResult(true, "", p.facts.sudoOk, p.facts.hostname, p.facts.os, p.facts.kernel, p.facts.arch, hints)
    }

    /**
     * Signs in once with [password], authorizes the phone's key, grants
     * passwordless sudo, and reconnects with the key alone to prove it.
     * The password is used for that one connection and kept nowhere.
     */
    fun provision(host: Host, password: String): ProvisionResult {
        val steps = ArrayList<ProvisionStep>()
        val hints = ArrayList<String>()
        fun fail(step: String, cause: String, vararg more: String): ProvisionResult {
            steps += ProvisionStep(step, false, cause)
            hints += more
            return ProvisionResult(false, cause, false, steps, hints)
        }
        if (password.isBlank()) return fail("Sign in", "a password is required to set the host up")

        var h = host
        val session = try {
            ssh.connect(SshTarget(h.address, h.port, h.username, h.hostKey), SshAuth.Password(password))
        } catch (e: Exception) {
            return fail("Sign in as ${h.username}", message(e), *signInHints(h, e).toTypedArray())
        }
        session.use { s ->
            if (h.hostKey.isEmpty() && s.hostKey.isNotEmpty()) {
                store.setHostKey(h.id, s.hostKey)
                h = h.copy(hostKey = s.hostKey)
            }
            steps += ProvisionStep("Signed in as ${h.username}", true)

            val out = try {
                s.run(Scripts.goFormat(Scripts.authorize, Shell.quote(key().authorizedKey)))
            } catch (e: Exception) {
                return fail("Authorize HostMan's key", message(e))
            }
            if (out.exitCode != 0) {
                return fail("Authorize HostMan's key", commandError(out), "Check that ${h.username} has a home directory that it can write to.")
            }
            steps += ProvisionStep(if ("already" in out.stdout) "HostMan's key was already authorized" else "Authorized HostMan's key", true)

            val sudoErr = grantSudo(s, h, password)
            if (sudoErr.isEmpty()) {
                steps += ProvisionStep("Enabled passwordless sudo", true)
            } else {
                steps += ProvisionStep("Enable passwordless sudo", false, sudoErr)
                hints += "Deploys that need root will fail until ${h.username} has passwordless sudo. Settings has the command to run by hand."
            }
        }

        val p = try {
            probe(h)
        } catch (e: Exception) {
            return fail(
                "Connect with HostMan's key", message(e),
                "The key was installed but the host still refused it. Check that sshd allows public key authentication, and that the home directory is not writable by anyone else — sshd ignores authorized_keys when it is.",
            )
        }
        steps += ProvisionStep("Connected with HostMan's key", true)
        return ProvisionResult(true, "", p.facts.sudoOk, steps, hints)
    }

    private fun grantSudo(s: SshSession, h: Host, password: String): String {
        val script = Scripts.goFormat(Scripts.sudoers, Shell.quote(h.username))
        val q = Shell.quote(script)
        val cmd = "if [ \"\$(id -u)\" = 0 ]; then sh -c $q; else sudo -S -p '' sh -c $q; fi"
        val out = try {
            s.run(cmd, password + "\n")
        } catch (e: Exception) {
            return message(e)
        }
        if (out.exitCode == 0) return ""
        return sudoError(commandError(out), h.username)
    }

    companion object {
        const val KEY_CHANGED_HINT =
            "The host's SSH key changed. If you reinstalled it, remove and re-add the host to trust the new key."

        fun message(e: Throwable): String = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

        /** hosts.commandError. */
        fun commandError(res: CommandResult): String =
            Shell.lastLine(res.stderr, res.stdout) ?: "the command failed with exit code ${res.exitCode}"

        /** What sudo's refusal means. hosts.grantSudo. */
        fun sudoError(detail: String, user: String): String = when {
            "try again" in detail || "incorrect password" in detail -> "sudo did not accept that password"
            "not in the sudoers file" in detail || "not allowed to run sudo" in detail -> "$user is not a sudoer on this host"
            "command not found" in detail -> "sudo is not installed on this host"
            "must have a tty" in detail -> "sudo on this host refuses to run without a terminal"
            else -> detail
        }

        /** hosts.signInHints. */
        fun signInHints(h: Host, e: Throwable): List<String> = when (e) {
            is HostKeyChanged -> listOf(KEY_CHANGED_HINT)
            is AuthFailed -> listOf(
                "Check the password for ${h.username} on ${h.address}.",
                "If the host has password logins turned off, use the two commands in Settings instead.",
            )
            else -> listOf("Check the address, port and username, and that ${h.address} is powered on and reachable.")
        }

        /** The two commands for setting a host up by hand, as Settings shows them. */
        fun manualCommands(authorizedKey: String): List<String> = listOf(
            "mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo '$authorizedKey' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys",
            "echo \"\$(whoami) ALL=(ALL) NOPASSWD:ALL\" | sudo tee /etc/sudoers.d/hostman >/dev/null && sudo chmod 440 /etc/sudoers.d/hostman",
        )
    }
}

/**
 * A host's Manage screens that the phone has: services and power
 * (server/internal/hostops), over [hosts]' connections.
 */
class HostOps(private val hosts: HostService) {
    fun units(h: Host): UnitList {
        val res = hosts.run(h, Systemd.listCommand())
        if (res.exitCode != 0) throw Systemd.error(res, h.username, h.name, "could not list the services on ${h.name}")
        return Systemd.parseUnitList(res.stdout)
    }

    fun unit(h: Host, name: String): SystemdUnit {
        val clean = Systemd.cleanUnit(name)
        val res = hosts.run(h, Systemd.showCommand(clean))
        if (res.exitCode != 0) throw Systemd.error(res, h.username, h.name, "could not read $clean")
        return Systemd.parseUnit(res.stdout) ?: throw IllegalStateException("the host said nothing about $clean")
    }

    fun act(h: Host, name: String, action: String) {
        val cmd = Systemd.actionCommand(name, action)
        val res = hosts.run(h, cmd)
        if (res.exitCode != 0) throw Systemd.error(res, h.username, h.name, "could not $action ${Systemd.cleanUnit(name)}")
    }

    fun log(h: Host, name: String, lines: Int): UnitLog {
        val clean = Systemd.cleanUnit(name)
        val n = Systemd.clampLines(lines)
        val res = hosts.run(h, Systemd.logCommand(clean, n))
        if (res.exitCode != 0) throw Systemd.error(res, h.username, h.name, "could not read the log for $clean")
        return Systemd.parseUnitLog(res.stdout, clean, n)
    }

    /** Sends a host down (or round); returns whether wake-on-LAN was armed first. */
    fun power(h: Host, action: String): Boolean {
        val cmd = Power.command(action)
        val armed = if (action != Power.REBOOT) {
            runCatching { Power.wakeArmed(hosts.run(h, Power.armWakeCommand()).stdout) }.getOrDefault(false)
        } else {
            false
        }
        val res = hosts.run(h, cmd)
        Power.outcome(res, action, h.username, h.name)?.let { throw it }
        return armed
    }
}
