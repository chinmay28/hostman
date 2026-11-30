package io.github.chinmay28.hostman.core.phone

/**
 * Where the phone keeps HostMan's data. The app's is Room
 * (app/.../phone/data); tests use [MemoryStore].
 */
interface PhoneStore {
    fun hosts(): List<Host>
    fun host(id: Long): Host?
    fun createHost(h: Host): Host
    fun updateHost(h: Host)
    fun deleteHost(id: Long)
    fun setHostKey(id: Long, key: String)
    /** Applies [change] to the stored host, if it is still there. */
    fun changeHost(id: Long, change: (Host) -> Host)

    fun apps(): List<App>
    fun app(id: Long): App?
    fun createApp(a: App): App
    fun updateApp(a: App)
    fun deleteApp(id: Long)

    fun installations(): List<Installation>
    fun installation(id: Long): Installation?
    fun findInstallation(appId: Long, hostId: Long): Installation?
    fun upsertInstallation(appId: Long, hostId: Long, params: Map<String, String>, deploymentId: Long?, at: Long)
    fun forgetInstallation(appId: Long, hostId: Long)
    fun setInstallationHealth(id: Long, status: String, detail: String, at: Long)

    fun createDeployment(d: Deployment): Deployment
    fun deployment(id: Long): Deployment?
    fun updateDeploymentLog(id: Long, log: String)
    fun finishDeployment(id: Long, status: String, exitCode: Int?, error: String, log: String, at: Long)
    /** Marks anything still "running" as interrupted: the process that ran it is gone. */
    fun interruptRunningDeployments(at: Long): Int

    fun insertSample(hostId: Long, s: Sample)
    fun latestSample(hostId: Long): Sample?

    /** Runs [block] so that it all lands or none of it does. */
    fun <T> transaction(block: () -> T): T
}

/** A [PhoneStore] in memory: the tests' store, and the shape the Room one keeps. */
/** What an interrupted deployment says. The server's says "HostMan restarted". */
const val INTERRUPTED_ERROR = "The app stopped while this deployment was running"

class MemoryStore : PhoneStore {
    private val hosts = LinkedHashMap<Long, Host>()
    private val apps = LinkedHashMap<Long, App>()
    private val installs = LinkedHashMap<Long, Installation>()
    private val deps = LinkedHashMap<Long, Deployment>()
    private val samples = HashMap<Long, Sample>()
    private var next = 1L

    private fun id() = next++

    private fun unique(what: String, name: String, taken: Collection<String>) {
        if (name in taken) throw Invalid("a $what called $name already exists")
    }

    @Synchronized override fun hosts() = hosts.values.sortedBy { it.name.lowercase() }
    @Synchronized override fun host(id: Long) = hosts[id]
    @Synchronized override fun createHost(h: Host): Host {
        unique("host", h.name, hosts.values.map { it.name })
        return h.copy(id = id()).also { hosts[it.id] = it }
    }
    @Synchronized override fun updateHost(h: Host) {
        unique("host", h.name, hosts.values.filter { it.id != h.id }.map { it.name })
        hosts[h.id] = h
    }
    @Synchronized override fun deleteHost(id: Long) {
        hosts.remove(id)
        installs.values.removeIf { it.hostId == id }
        deps.values.removeIf { it.hostId == id }
        samples.remove(id)
    }
    @Synchronized override fun setHostKey(id: Long, key: String) { hosts[id]?.let { hosts[id] = it.copy(hostKey = key) } }
    @Synchronized override fun changeHost(id: Long, change: (Host) -> Host) { hosts[id]?.let { hosts[id] = change(it) } }

    @Synchronized override fun apps() = apps.values.sortedBy { it.name.lowercase() }
    @Synchronized override fun app(id: Long) = apps[id]
    @Synchronized override fun createApp(a: App): App {
        unique("app", a.name, apps.values.map { it.name })
        return a.copy(id = id()).also { apps[it.id] = it }
    }
    @Synchronized override fun updateApp(a: App) {
        unique("app", a.name, apps.values.filter { it.id != a.id }.map { it.name })
        apps[a.id] = a
    }
    @Synchronized override fun deleteApp(id: Long) {
        apps.remove(id)
        installs.values.removeIf { it.appId == id }
        deps.values.removeIf { it.appId == id }
    }

    private fun joined(i: Installation): Installation {
        val a = apps[i.appId]
        val h = hosts[i.hostId]
        return i.copy(
            appName = a?.name.orEmpty(), hostName = h?.name.orEmpty(), hostAddress = h?.address.orEmpty(),
            healthType = a?.healthType ?: Health.NONE, healthTarget = a?.healthTarget.orEmpty(),
        )
    }

    @Synchronized override fun installations() = installs.values.map(::joined)
    @Synchronized override fun installation(id: Long) = installs[id]?.let(::joined)
    @Synchronized override fun findInstallation(appId: Long, hostId: Long) =
        installs.values.firstOrNull { it.appId == appId && it.hostId == hostId }?.let(::joined)
    @Synchronized override fun upsertInstallation(appId: Long, hostId: Long, params: Map<String, String>, deploymentId: Long?, at: Long) {
        val existing = installs.values.firstOrNull { it.appId == appId && it.hostId == hostId }
        if (existing != null) {
            installs[existing.id] = existing.copy(params = params, lastDeploymentId = deploymentId, updatedAt = at)
        } else {
            val i = Installation(id = id(), appId = appId, hostId = hostId, params = params, lastDeploymentId = deploymentId, installedAt = at, updatedAt = at)
            installs[i.id] = i
        }
    }
    @Synchronized override fun forgetInstallation(appId: Long, hostId: Long) {
        installs.values.removeIf { it.appId == appId && it.hostId == hostId }
    }
    @Synchronized override fun setInstallationHealth(id: Long, status: String, detail: String, at: Long) {
        installs[id]?.let { installs[id] = it.copy(healthStatus = status, healthDetail = detail, healthCheckedAt = at) }
    }

    @Synchronized override fun createDeployment(d: Deployment) = d.copy(id = id()).also { deps[it.id] = it }
    @Synchronized override fun deployment(id: Long) = deps[id]?.let {
        it.copy(appName = apps[it.appId]?.name.orEmpty(), hostName = hosts[it.hostId]?.name.orEmpty())
    }
    @Synchronized override fun updateDeploymentLog(id: Long, log: String) { deps[id]?.let { deps[id] = it.copy(log = log) } }
    @Synchronized override fun finishDeployment(id: Long, status: String, exitCode: Int?, error: String, log: String, at: Long) {
        deps[id]?.let { deps[id] = it.copy(status = status, exitCode = exitCode, error = error, log = log, finishedAt = at) }
    }
    @Synchronized override fun interruptRunningDeployments(at: Long): Int {
        val running = deps.values.filter { it.status == Deploy.RUNNING }
        running.forEach { deps[it.id] = it.copy(status = Deploy.INTERRUPTED, error = INTERRUPTED_ERROR, finishedAt = at) }
        return running.size
    }

    @Synchronized override fun insertSample(hostId: Long, s: Sample) { samples[hostId] = s }
    @Synchronized override fun latestSample(hostId: Long) = samples[hostId]

    @Synchronized override fun <T> transaction(block: () -> T): T = block()
}
