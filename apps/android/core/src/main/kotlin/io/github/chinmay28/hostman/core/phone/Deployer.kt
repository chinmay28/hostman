package io.github.chinmay28.hostman.core.phone

/**
 * Is it actually running? deploy.Checker: an HTTP GET for a URL check, and
 * `systemctl is-active` over SSH for a unit.
 *
 * [httpStatus] returns the status code for a GET of a URL, or throws.
 */
class HealthChecker(
    private val store: PhoneStore,
    private val hosts: HostService,
    private val httpStatus: (String) -> Int,
    private val running: (appId: Long, hostId: Long) -> Boolean = { _, _ -> false },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Checks [inst] now and records the answer. */
    fun checkAndRecord(inst: Installation): Pair<String, String> {
        // An app mid-deploy is expected to be down for a moment; the last answer stands.
        if (running(inst.appId, inst.hostId)) return Health.UNKNOWN to "a deployment is running"
        val (status, detail) = check(inst, store.host(inst.hostId))
        store.setInstallationHealth(inst.id, status, detail, clock())
        return status to detail
    }

    fun check(inst: Installation, host: Host?): Pair<String, String> {
        if (inst.healthType.isEmpty() || inst.healthType == Health.NONE) return Health.UNCHECKED to "no health check configured"
        if (host == null) return Health.UNKNOWN to "host not found"
        if (host.status != HostStatus.ONLINE) return Health.UNKNOWN to "host is ${host.status}"
        val values = inst.params + mapOf(
            Templates.VAR_HOST to host.address, Templates.VAR_HOSTNAME to host.name, Templates.VAR_USER to host.username,
        )
        return when (inst.healthType) {
            Health.HTTP -> checkHttp(inst.healthTarget, values)
            Health.SYSTEMD -> checkSystemd(host, inst.healthTarget, values)
            else -> Health.UNKNOWN to "unknown health check type ${inst.healthType}"
        }
    }

    private fun checkHttp(target: String, values: Map<String, String>): Pair<String, String> {
        val url = try {
            Templates.renderTarget(target, values, false)
        } catch (e: Invalid) {
            return Health.UNKNOWN to HostService.message(e)
        }
        val code = try {
            httpStatus(url)
        } catch (e: Exception) {
            return Health.FAILING to HostService.message(e)
        }
        return (if (code in 200..399) Health.PASSING else Health.FAILING) to "HTTP $code from $url"
    }

    private fun checkSystemd(host: Host, target: String, values: Map<String, String>): Pair<String, String> {
        val unit = try {
            Templates.renderTarget(target, values, true)
        } catch (e: Invalid) {
            return Health.UNKNOWN to HostService.message(e)
        }
        val res = try {
            hosts.run(host, Systemd.isActiveCommand(unit))
        } catch (e: Exception) {
            return Health.UNKNOWN to HostService.message(e)
        }
        var state = res.stdout.trim().ifEmpty { res.stderr.trim() }
        if (res.exitCode == 0 && state == "active") return Health.PASSING to "$unit is active"
        if (state.isEmpty()) state = "exit status ${res.exitCode}"
        return Health.FAILING to "$unit is $state"
    }

    companion object {
        /** How many times a just-deployed app gets to come up, five seconds apart. deploy.settleAttempts. */
        const val SETTLE_ATTEMPTS = 12
        const val SETTLE_INTERVAL_MS = 5_000L
    }
}

/** A deployment of this app to this host is already running. deploy.ErrAlreadyRunning. */
class AlreadyRunning : Exception("a deployment for this app and host is already running")

/**
 * Runs an app's install or uninstall command on a host and records what
 * happened (deploy.Runner, less the detached self-update the phone never
 * needs). [start] checks and records; [execute] does the work and blocks, so
 * the app runs it on a thread of a foreground service that outlives its
 * screens.
 */
class Deployer(
    private val store: PhoneStore,
    private val hosts: HostService,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val busy = HashSet<Pair<Long, Long>>()

    @Synchronized
    fun isRunning(appId: Long, hostId: Long) = (appId to hostId) in busy

    /** Validates, builds the command and records a running deployment. */
    fun start(kind: String, appId: Long, hostId: Long, submitted: Map<String, String>): Deployment {
        val app = store.app(appId) ?: throw Invalid("no such app")
        val host = store.host(hostId) ?: throw Invalid("no such host")
        val (command, params) = if (kind == Deploy.UNINSTALL) {
            if (app.uninstallCommand.isBlank()) throw Invalid("this app has no uninstall command")
            Templates.buildUninstallCommand(app, host, submitted)
        } else {
            Templates.buildCommand(app, host, submitted)
        }
        synchronized(this) {
            if (!busy.add(appId to hostId)) throw AlreadyRunning()
        }
        try {
            return store.createDeployment(
                Deployment(appId = appId, hostId = hostId, command = command, params = params, kind = kind, startedAt = clock()),
            ).copy(appName = app.name, hostName = host.name)
        } catch (e: Exception) {
            synchronized(this) { busy.remove(appId to hostId) }
            throw e
        }
    }

    /** The uninstall of an installation, with the params its install was given. */
    fun startUninstall(inst: Installation): Deployment = start(Deploy.UNINSTALL, inst.appId, inst.hostId, inst.params)

    /**
     * Runs [dep] to the end. [output] sees every chunk as it arrives (the
     * notification's last line); the log is saved every [saveEveryMs] so the
     * screen can follow it, and in full at the end.
     */
    fun execute(dep: Deployment, cancel: Cancel, output: (String) -> Unit = {}, saveEveryMs: Long = 750): Deployment {
        val log = DeployLog()
        var lastSave = 0L
        fun write(s: String) {
            log.append(s)
            output(s)
            val now = clock()
            if (now - lastSave >= saveEveryMs) {
                lastSave = now
                store.updateDeploymentLog(dep.id, log.text())
            }
        }
        val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        val timer = java.util.Timer("deploy-timeout-${dep.id}", true)
        timer.schedule(object : java.util.TimerTask() {
            override fun run() {
                timedOut.set(true)
                cancel.cancel()
            }
        }, TIMEOUT_MS)
        try {
            val app = store.app(dep.appId)
            val host = store.host(dep.hostId)
            if (app == null || host == null) {
                store.finishDeployment(dep.id, Deploy.FAILED, null, "the app or host was deleted", log.text(), clock())
                return store.deployment(dep.id) ?: dep
            }
            val uninstalling = dep.kind == Deploy.UNINSTALL
            write(header(dep, app, host))

            var status: String
            var exitCode: Int? = null
            var failure = ""
            try {
                val code = hosts.connect(host).use { s ->
                    if (cancel.canceled) -1 else s.stream(Templates.wrapCommand(dep.command), ::write, cancel)
                }
                when {
                    cancel.canceled -> {
                        status = if (timedOut.get()) Deploy.FAILED else Deploy.CANCELED
                        failure = if (timedOut.get()) "timed out after 45m0s" else "canceled"
                    }
                    code == 0 -> { status = Deploy.SUCCEEDED; exitCode = 0 }
                    else -> {
                        status = Deploy.FAILED
                        exitCode = code
                        failure = "install command exited with status $code"
                    }
                }
            } catch (e: Exception) {
                when {
                    cancel.canceled && !timedOut.get() -> { status = Deploy.CANCELED; failure = "canceled" }
                    timedOut.get() -> { status = Deploy.FAILED; failure = "timed out after 45m0s" }
                    else -> {
                        status = Deploy.FAILED
                        failure = HostService.message(e)
                        write("!! Could not connect: $failure\n")
                    }
                }
            }

            val took = goDuration((clock() - dep.startedAt + 500) / 1000)
            when (status) {
                Deploy.SUCCEEDED -> write(if (uninstalling) "\n==> Removed from ${host.name} in $took\n" else "\n==> Succeeded in $took\n")
                Deploy.CANCELED -> write("\n==> Canceled\n")
                else -> write("\n==> Failed: $failure\n")
            }

            store.transaction {
                store.finishDeployment(dep.id, status, exitCode, failure, log.text(), clock())
                if (status == Deploy.SUCCEEDED) {
                    if (uninstalling) {
                        store.forgetInstallation(app.id, host.id)
                    } else {
                        store.upsertInstallation(app.id, host.id, dep.params, dep.id, clock())
                    }
                }
            }
            return store.deployment(dep.id) ?: dep
        } finally {
            timer.cancel()
            synchronized(this) { busy.remove(dep.appId to dep.hostId) }
        }
    }

    companion object {
        /** deploy.Timeout. */
        const val TIMEOUT_MS = 45 * 60_000L

        fun header(dep: Deployment, app: App, host: Host): String {
            val (verb, prep) = if (dep.kind == Deploy.UNINSTALL) "Uninstalling" to "from" else "Deploying" to "to"
            return "==> $verb ${app.name} $prep ${host.name} (${host.username}@${host.address})\n$ ${dep.command}\n\n"
        }

        /** A whole number of seconds as Go's time.Duration prints it: 45s, 2m5s, 1h0m3s. */
        fun goDuration(seconds: Long): String {
            val h = seconds / 3600
            val m = seconds % 3600 / 60
            val s = seconds % 60
            return when {
                h > 0 -> "${h}h${m}m${s}s"
                m > 0 -> "${m}m${s}s"
                else -> "${s}s"
            }
        }
    }
}

/** A deployment's output, capped at a megabyte as the server caps it. */
class DeployLog(private val max: Int = 1 shl 20) {
    private val buf = StringBuilder()
    private var truncated = false

    @Synchronized
    fun append(s: String) {
        if (buf.length + s.length <= max) {
            buf.append(s)
        } else if (!truncated) {
            truncated = true
            val room = max - buf.length
            if (room > 0) buf.append(s, 0, room)
            buf.append("\n[output truncated]\n")
        }
    }

    @Synchronized
    fun text(): String = buf.toString()
}
