package io.github.chinmay28.hostman.phone.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.chinmay28.hostman.core.phone.App
import io.github.chinmay28.hostman.core.phone.Deployment
import io.github.chinmay28.hostman.core.phone.Disk
import io.github.chinmay28.hostman.core.phone.Host
import io.github.chinmay28.hostman.core.phone.Installation
import io.github.chinmay28.hostman.core.phone.Param
import io.github.chinmay28.hostman.core.phone.Sample
import org.json.JSONArray
import org.json.JSONObject

/*
 * The phone's tables. They follow the server's schema (server/internal/store)
 * column for column where the phone has the concept, so the two read alike;
 * what the phone has no use for (forwarding, the home host, VirtualBox) is
 * left out rather than kept empty.
 */

@Entity(tableName = "hosts", indices = [Index(value = ["name"], unique = true)])
data class HostEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val address: String,
    val port: Int,
    val username: String,
    @ColumnInfo(name = "host_key") val hostKey: String,
    val status: String,
    @ColumnInfo(name = "last_error") val lastError: String,
    @ColumnInfo(name = "last_seen_at") val lastSeenAt: Long?,
    val hostname: String,
    val os: String,
    val kernel: String,
    val arch: String,
    @ColumnInfo(name = "sudo_ok") val sudoOk: Boolean,
    @ColumnInfo(name = "can_sleep") val canSleep: Boolean,
    @ColumnInfo(name = "wake_mac") val wakeMac: String,
    @ColumnInfo(name = "down_notice") val downNotice: String,
    @ColumnInfo(name = "down_noted_at") val downNotedAt: Long?,
) {
    fun toHost() = Host(id, name, address, port, username, hostKey, status, lastError, lastSeenAt, hostname, os, kernel, arch, sudoOk, canSleep, wakeMac, downNotice, downNotedAt)

    companion object {
        fun of(h: Host) = HostEntity(
            h.id, h.name, h.address, h.port, h.username, h.hostKey, h.status, h.lastError, h.lastSeenAt, h.hostname, h.os,
            h.kernel, h.arch, h.sudoOk, h.canSleep, h.wakeMac, h.downNotice, h.downNotedAt,
        )
    }
}

@Entity(tableName = "apps", indices = [Index(value = ["name"], unique = true)])
data class AppEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String,
    @ColumnInfo(name = "install_command") val installCommand: String,
    @ColumnInfo(name = "uninstall_command") val uninstallCommand: String,
    /** JSON, as the server keeps it: [{"name","label","default","help","required"}]. */
    val params: String,
    @ColumnInfo(name = "health_type") val healthType: String,
    @ColumnInfo(name = "health_target") val healthTarget: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
) {
    fun toApp() = App(id, name, description, installCommand, uninstallCommand, Json.params(params), healthType, healthTarget, createdAt)

    companion object {
        fun of(a: App) = AppEntity(a.id, a.name, a.description, a.installCommand, a.uninstallCommand, Json.params(a.params), a.healthType, a.healthTarget, a.createdAt)
    }
}

@Entity(
    tableName = "deployments",
    foreignKeys = [
        ForeignKey(entity = AppEntity::class, parentColumns = ["id"], childColumns = ["app_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = HostEntity::class, parentColumns = ["id"], childColumns = ["host_id"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index(value = ["app_id", "host_id", "started_at"]), Index(value = ["host_id"])],
)
data class DeploymentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "app_id") val appId: Long,
    @ColumnInfo(name = "host_id") val hostId: Long,
    val command: String,
    val params: String,
    val kind: String,
    val status: String,
    @ColumnInfo(name = "exit_code") val exitCode: Int?,
    val error: String,
    val log: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "finished_at") val finishedAt: Long?,
)

@Entity(
    tableName = "installations",
    foreignKeys = [
        ForeignKey(entity = AppEntity::class, parentColumns = ["id"], childColumns = ["app_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = HostEntity::class, parentColumns = ["id"], childColumns = ["host_id"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index(value = ["app_id", "host_id"], unique = true), Index(value = ["host_id"])],
)
data class InstallationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "app_id") val appId: Long,
    @ColumnInfo(name = "host_id") val hostId: Long,
    val params: String,
    @ColumnInfo(name = "last_deployment_id") val lastDeploymentId: Long?,
    @ColumnInfo(name = "health_status") val healthStatus: String,
    @ColumnInfo(name = "health_detail") val healthDetail: String,
    @ColumnInfo(name = "health_checked_at") val healthCheckedAt: Long?,
    @ColumnInfo(name = "installed_at") val installedAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** The latest reading of each host: the phone keeps one, not a history. */
@Entity(
    tableName = "samples",
    foreignKeys = [ForeignKey(entity = HostEntity::class, parentColumns = ["id"], childColumns = ["host_id"], onDelete = ForeignKey.CASCADE)],
)
data class SampleEntity(
    @PrimaryKey @ColumnInfo(name = "host_id") val hostId: Long,
    @ColumnInfo(name = "taken_at") val takenAt: Long,
    @ColumnInfo(name = "cpu_pct") val cpuPct: Double,
    @ColumnInfo(name = "mem_used") val memUsed: Long,
    @ColumnInfo(name = "mem_total") val memTotal: Long,
    @ColumnInfo(name = "swap_used") val swapUsed: Long,
    @ColumnInfo(name = "swap_total") val swapTotal: Long,
    val load1: Double,
    @ColumnInfo(name = "uptime_s") val uptimeS: Long,
    @ColumnInfo(name = "temp_c") val tempC: Double?,
    /** JSON: [{"mount","device","totalBytes","usedBytes"}]. */
    val disks: String,
) {
    fun toSample() = Sample(takenAt, cpuPct, memUsed, memTotal, swapUsed, swapTotal, load1, uptimeS, tempC, Json.disks(disks))

    companion object {
        fun of(hostId: Long, s: Sample) = SampleEntity(
            hostId, s.takenAt, s.cpuPct, s.memUsed, s.memTotal, s.swapUsed, s.swapTotal, s.load1, s.uptimeS, s.tempC, Json.disks(s.disks),
        )
    }
}

/** An installation with its app and host names, as the server's list joins them. */
data class InstallationRow(
    val id: Long,
    @ColumnInfo(name = "app_id") val appId: Long,
    @ColumnInfo(name = "host_id") val hostId: Long,
    val params: String,
    @ColumnInfo(name = "last_deployment_id") val lastDeploymentId: Long?,
    @ColumnInfo(name = "health_status") val healthStatus: String,
    @ColumnInfo(name = "health_detail") val healthDetail: String,
    @ColumnInfo(name = "health_checked_at") val healthCheckedAt: Long?,
    @ColumnInfo(name = "installed_at") val installedAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "app_name") val appName: String,
    @ColumnInfo(name = "host_name") val hostName: String,
    @ColumnInfo(name = "host_address") val hostAddress: String,
    @ColumnInfo(name = "health_type") val healthType: String,
    @ColumnInfo(name = "health_target") val healthTarget: String,
) {
    fun toInstallation() = Installation(
        id, appId, hostId, Json.map(params), lastDeploymentId, healthStatus, healthDetail, healthCheckedAt, installedAt, updatedAt,
        appName, hostName, hostAddress, healthType, healthTarget,
    )
}

/** A deployment with its app and host names; the log only where it is asked for. */
data class DeploymentRow(
    val id: Long,
    @ColumnInfo(name = "app_id") val appId: Long,
    @ColumnInfo(name = "host_id") val hostId: Long,
    val command: String,
    val params: String,
    val kind: String,
    val status: String,
    @ColumnInfo(name = "exit_code") val exitCode: Int?,
    val error: String,
    val log: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "finished_at") val finishedAt: Long?,
    @ColumnInfo(name = "app_name") val appName: String,
    @ColumnInfo(name = "host_name") val hostName: String,
) {
    fun toDeployment() = Deployment(id, appId, hostId, command, Json.map(params), kind, status, exitCode, error, log, startedAt, finishedAt, appName, hostName)
}

/** The JSON columns, written the way the server writes its own. */
object Json {
    fun params(list: List<Param>): String = JSONArray(
        list.map { JSONObject().put("name", it.name).put("label", it.label).put("default", it.default).put("help", it.help).put("required", it.required) },
    ).toString()

    fun params(text: String): List<Param> = runCatching {
        val a = JSONArray(text)
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            Param(it.optString("name"), it.optString("label"), it.optString("default"), it.optString("help"), it.optBoolean("required"))
        }
    }.getOrDefault(emptyList())

    fun map(m: Map<String, String>): String = JSONObject(m).toString()

    fun map(text: String): Map<String, String> = runCatching {
        val o = JSONObject(text)
        o.keys().asSequence().associateWith { o.optString(it) }
    }.getOrDefault(emptyMap())

    fun disks(list: List<Disk>): String = JSONArray(
        list.map { JSONObject().put("mount", it.mount).put("device", it.device).put("totalBytes", it.totalBytes).put("usedBytes", it.usedBytes) },
    ).toString()

    fun disks(text: String): List<Disk> = runCatching {
        val a = JSONArray(text)
        (0 until a.length()).map { a.getJSONObject(it) }.map { Disk(it.optString("mount"), it.optString("device"), it.optLong("totalBytes"), it.optLong("usedBytes")) }
    }.getOrDefault(emptyList())
}
