package io.github.chinmay28.hostman.core.phone

/**
 * HostMan's data, as the phone keeps it. The names and meanings are the
 * server's (server/internal/store), so an export reads like the server's own
 * API and a person who knows one knows the other.
 */

/** A host's status. store.Status*. */
object HostStatus {
    const val UNKNOWN = "unknown"
    const val ONLINE = "online"
    const val OFFLINE = "offline"
    const val ERROR = "error"
}

data class Host(
    val id: Long = 0,
    val name: String,
    val address: String,
    val port: Int = 22,
    val username: String,
    /** The pinned host key, as an authorized_keys line; empty until first contact. */
    val hostKey: String = "",
    val status: String = HostStatus.UNKNOWN,
    val lastError: String = "",
    val lastSeenAt: Long? = null,
    val hostname: String = "",
    val os: String = "",
    val kernel: String = "",
    val arch: String = "",
    val sudoOk: Boolean = false,
    val canSleep: Boolean = false,
    val wakeMac: String = "",
    /** Why a host the phone sent down is not answering, so a dial error does not replace it. */
    val downNotice: String = "",
    /** When [downNotice] was left, until a failure shows the host has gone down; null after. */
    val downNotedAt: Long? = null,
) {
    /** A successful probe at [at]. store.MarkHostOnline. */
    fun online(f: HostFacts, at: Long): Host {
        val keep = downNotedAt != null && downNotedAt > at - DOWN_NOTICE_GRACE_MS
        return copy(
            status = HostStatus.ONLINE, lastError = "", lastSeenAt = at,
            hostname = f.hostname, os = f.os, kernel = f.kernel, arch = f.arch, sudoOk = f.sudoOk,
            canSleep = f.canSleep, wakeMac = f.wakeMac,
            downNotice = if (keep) downNotice else "",
            downNotedAt = if (keep) downNotedAt else null,
        )
    }

    /**
     * A failed connection. A host the phone sent down keeps that notice as
     * its error while it is offline. store.MarkHostFailed.
     */
    fun failed(status: String, reason: String): Host = copy(
        status = status,
        lastError = if (status == HostStatus.OFFLINE && downNotice.isNotEmpty()) downNotice else reason,
        downNotedAt = null,
    )

    /** It accepted a reboot, shutdown or sleep. store.MarkHostSentDown. */
    fun sentDown(notice: String, at: Long): Host =
        copy(status = HostStatus.OFFLINE, lastError = notice, downNotice = notice, downNotedAt = at)

    companion object {
        /** How long a host just sent down may still answer without ending its notice. store.DownNoticeGrace. */
        const val DOWN_NOTICE_GRACE_MS = 2 * 60_000L
    }
}

/** One value filled in before a deploy. store.Param. */
data class Param(
    val name: String,
    val label: String = name,
    val default: String = "",
    val help: String = "",
    val required: Boolean = false,
)

/** Health check kinds and results. store.Health*. */
object Health {
    const val NONE = "none"
    const val HTTP = "http"
    const val SYSTEMD = "systemd"

    const val UNKNOWN = "unknown"
    const val PASSING = "passing"
    const val FAILING = "failing"
    const val UNCHECKED = "unchecked"
}

data class App(
    val id: Long = 0,
    val name: String,
    val description: String = "",
    val installCommand: String,
    val uninstallCommand: String = "",
    val params: List<Param> = emptyList(),
    val healthType: String = Health.NONE,
    val healthTarget: String = "",
    val createdAt: Long = 0,
)

/** An app on a host: what the last successful deploy left there. store.Installation. */
data class Installation(
    val id: Long = 0,
    val appId: Long,
    val hostId: Long,
    val params: Map<String, String> = emptyMap(),
    val lastDeploymentId: Long? = null,
    val healthStatus: String = Health.UNKNOWN,
    val healthDetail: String = "",
    val healthCheckedAt: Long? = null,
    val installedAt: Long = 0,
    val updatedAt: Long = 0,
    // Joined in for display, as the server's API does.
    val appName: String = "",
    val hostName: String = "",
    val hostAddress: String = "",
    val healthType: String = Health.NONE,
    val healthTarget: String = "",
)

/** Deployment statuses and kinds. store.Deploy* and store.Kind*. */
object Deploy {
    const val RUNNING = "running"
    const val SUCCEEDED = "succeeded"
    const val FAILED = "failed"
    const val CANCELED = "canceled"
    const val INTERRUPTED = "interrupted"

    const val INSTALL = "install"
    const val UNINSTALL = "uninstall"
}

data class Deployment(
    val id: Long = 0,
    val appId: Long,
    val hostId: Long,
    val command: String,
    val params: Map<String, String> = emptyMap(),
    val kind: String = Deploy.INSTALL,
    val status: String = Deploy.RUNNING,
    val exitCode: Int? = null,
    val error: String = "",
    val log: String = "",
    val startedAt: Long,
    val finishedAt: Long? = null,
    val appName: String = "",
    val hostName: String = "",
)

data class Disk(val mount: String, val device: String, val totalBytes: Long, val usedBytes: Long)

/** One reading of a host. store.Sample. */
data class Sample(
    val takenAt: Long,
    val cpuPct: Double = 0.0,
    val memUsed: Long = 0,
    val memTotal: Long = 0,
    val swapUsed: Long = 0,
    val swapTotal: Long = 0,
    val load1: Double = 0.0,
    val uptimeS: Long = 0,
    val tempC: Double? = null,
    val disks: List<Disk> = emptyList(),
)

/** What a probe learns about a host besides the sample. store.HostFacts. */
data class HostFacts(
    val hostname: String = "",
    val os: String = "",
    val kernel: String = "",
    val arch: String = "",
    val sudoOk: Boolean = false,
    val machineId: String = "",
    val canSleep: Boolean = false,
    val wakeMac: String = "",
)
