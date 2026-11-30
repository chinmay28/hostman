package io.github.chinmay28.hostman.phone.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.Upsert
import io.github.chinmay28.hostman.core.phone.App
import io.github.chinmay28.hostman.core.phone.Deploy
import io.github.chinmay28.hostman.core.phone.Deployment
import io.github.chinmay28.hostman.core.phone.Health
import io.github.chinmay28.hostman.core.phone.Host
import io.github.chinmay28.hostman.core.phone.INTERRUPTED_ERROR
import io.github.chinmay28.hostman.core.phone.Installation
import io.github.chinmay28.hostman.core.phone.Invalid
import io.github.chinmay28.hostman.core.phone.PhoneStore
import io.github.chinmay28.hostman.core.phone.Sample
import kotlinx.coroutines.flow.Flow

private const val INSTALLATION_SELECT = """
    SELECT i.*, a.name AS app_name, h.name AS host_name, h.address AS host_address,
        a.health_type AS health_type, a.health_target AS health_target
    FROM installations i JOIN apps a ON a.id = i.app_id JOIN hosts h ON h.id = i.host_id"""

private const val DEPLOYMENT_SELECT = """
    SELECT d.*, a.name AS app_name, h.name AS host_name
    FROM deployments d JOIN apps a ON a.id = d.app_id JOIN hosts h ON h.id = d.host_id"""

/** Every listing without its log, which can be a megabyte each. */
private const val DEPLOYMENT_LIST = """
    SELECT d.id, d.app_id, d.host_id, d.command, d.params, d.kind, d.status, d.exit_code, d.error, '' AS log,
        d.started_at, d.finished_at, a.name AS app_name, h.name AS host_name
    FROM deployments d JOIN apps a ON a.id = d.app_id JOIN hosts h ON h.id = d.host_id"""

@Dao
interface PhoneDao {
    @Query("SELECT * FROM hosts ORDER BY name COLLATE NOCASE") fun hosts(): List<HostEntity>
    @Query("SELECT * FROM hosts ORDER BY name COLLATE NOCASE") fun hostsFlow(): Flow<List<HostEntity>>
    @Query("SELECT * FROM hosts WHERE id = :id") fun host(id: Long): HostEntity?
    @Query("SELECT * FROM hosts WHERE id = :id") fun hostFlow(id: Long): Flow<HostEntity?>
    @Insert fun insertHost(h: HostEntity): Long
    @Update fun updateHost(h: HostEntity)
    @Query("DELETE FROM hosts WHERE id = :id") fun deleteHost(id: Long)
    @Query("UPDATE hosts SET host_key = :key WHERE id = :id") fun setHostKey(id: Long, key: String)

    @Query("SELECT * FROM apps ORDER BY name COLLATE NOCASE") fun apps(): List<AppEntity>
    @Query("SELECT * FROM apps ORDER BY name COLLATE NOCASE") fun appsFlow(): Flow<List<AppEntity>>
    @Query("SELECT * FROM apps WHERE id = :id") fun app(id: Long): AppEntity?
    @Query("SELECT * FROM apps WHERE id = :id") fun appFlow(id: Long): Flow<AppEntity?>
    @Insert fun insertApp(a: AppEntity): Long
    @Update fun updateApp(a: AppEntity)
    @Query("DELETE FROM apps WHERE id = :id") fun deleteApp(id: Long)

    @Query("$INSTALLATION_SELECT ORDER BY a.name COLLATE NOCASE, h.name COLLATE NOCASE") fun installations(): List<InstallationRow>
    @Query("$INSTALLATION_SELECT ORDER BY a.name COLLATE NOCASE, h.name COLLATE NOCASE") fun installationsFlow(): Flow<List<InstallationRow>>
    @Query("$INSTALLATION_SELECT WHERE i.id = :id") fun installation(id: Long): InstallationRow?
    @Query("$INSTALLATION_SELECT WHERE i.app_id = :appId AND i.host_id = :hostId") fun findInstallation(appId: Long, hostId: Long): InstallationRow?
    @Upsert fun upsertInstallation(i: InstallationEntity)
    @Query("SELECT * FROM installations WHERE app_id = :appId AND host_id = :hostId") fun installationEntity(appId: Long, hostId: Long): InstallationEntity?
    @Query("DELETE FROM installations WHERE app_id = :appId AND host_id = :hostId") fun forgetInstallation(appId: Long, hostId: Long)
    @Query("UPDATE installations SET health_status = :status, health_detail = :detail, health_checked_at = :at WHERE id = :id")
    fun setInstallationHealth(id: Long, status: String, detail: String, at: Long)

    @Insert fun insertDeployment(d: DeploymentEntity): Long
    @Query("$DEPLOYMENT_SELECT WHERE d.id = :id") fun deployment(id: Long): DeploymentRow?
    @Query("$DEPLOYMENT_SELECT WHERE d.id = :id") fun deploymentFlow(id: Long): Flow<DeploymentRow?>
    @Query("$DEPLOYMENT_LIST WHERE d.app_id = :appId ORDER BY d.started_at DESC LIMIT 50") fun deploymentsForApp(appId: Long): Flow<List<DeploymentRow>>
    @Query("$DEPLOYMENT_LIST WHERE d.host_id = :hostId ORDER BY d.started_at DESC LIMIT 20") fun deploymentsForHost(hostId: Long): Flow<List<DeploymentRow>>
    @Query("$DEPLOYMENT_LIST WHERE d.status = 'running' ORDER BY d.started_at") fun runningDeployments(): Flow<List<DeploymentRow>>
    @Query("UPDATE deployments SET log = :log WHERE id = :id") fun updateDeploymentLog(id: Long, log: String)
    @Query("UPDATE deployments SET status = :status, exit_code = :exitCode, error = :error, log = :log, finished_at = :at WHERE id = :id")
    fun finishDeployment(id: Long, status: String, exitCode: Int?, error: String, log: String, at: Long)
    @Query("UPDATE deployments SET status = :interrupted, error = :error, finished_at = :at WHERE status = :running")
    fun interruptRunning(at: Long, error: String, interrupted: String = Deploy.INTERRUPTED, running: String = Deploy.RUNNING): Int

    @Upsert fun upsertSample(s: SampleEntity)
    @Query("SELECT * FROM samples WHERE host_id = :hostId") fun sample(hostId: Long): SampleEntity?
    @Query("SELECT * FROM samples") fun samplesFlow(): Flow<List<SampleEntity>>
}

@Database(
    entities = [HostEntity::class, AppEntity::class, DeploymentEntity::class, InstallationEntity::class, SampleEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class PhoneDatabase : RoomDatabase() {
    abstract fun dao(): PhoneDao

    companion object {
        /** Its own file, beside nothing the thin client keeps: switching modes never touches it. */
        const val FILE = "hostman-phone.db"

        fun open(context: Context): PhoneDatabase =
            Room.databaseBuilder(context.applicationContext, PhoneDatabase::class.java, FILE).build()
    }
}

/** The core's [PhoneStore] over Room. Every call blocks; callers are off the main thread. */
class RoomPhoneStore(private val db: PhoneDatabase) : PhoneStore {
    private val dao = db.dao()

    private fun <T> named(what: String, name: String, block: () -> T): T = try {
        block()
    } catch (e: SQLiteConstraintException) {
        throw Invalid("a $what called $name already exists")
    }

    override fun hosts() = dao.hosts().map { it.toHost() }
    override fun host(id: Long) = dao.host(id)?.toHost()
    override fun createHost(h: Host): Host = named("host", h.name) {
        val id = dao.insertHost(HostEntity.of(h.copy(id = 0)))
        h.copy(id = id)
    }
    override fun updateHost(h: Host) = named("host", h.name) { dao.updateHost(HostEntity.of(h)) }
    override fun deleteHost(id: Long) = dao.deleteHost(id)
    override fun setHostKey(id: Long, key: String) = dao.setHostKey(id, key)
    override fun changeHost(id: Long, change: (Host) -> Host) {
        db.runInTransaction { dao.host(id)?.let { dao.updateHost(HostEntity.of(change(it.toHost()))) } }
    }

    override fun apps() = dao.apps().map { it.toApp() }
    override fun app(id: Long) = dao.app(id)?.toApp()
    override fun createApp(a: App): App = named("app", a.name) {
        val withTime = if (a.createdAt == 0L) a.copy(createdAt = System.currentTimeMillis()) else a
        withTime.copy(id = dao.insertApp(AppEntity.of(withTime.copy(id = 0))))
    }
    override fun updateApp(a: App) = named("app", a.name) { dao.updateApp(AppEntity.of(a)) }
    override fun deleteApp(id: Long) = dao.deleteApp(id)

    override fun installations() = dao.installations().map { it.toInstallation() }
    override fun installation(id: Long) = dao.installation(id)?.toInstallation()
    override fun findInstallation(appId: Long, hostId: Long) = dao.findInstallation(appId, hostId)?.toInstallation()
    override fun upsertInstallation(appId: Long, hostId: Long, params: Map<String, String>, deploymentId: Long?, at: Long) {
        db.runInTransaction {
            val existing = dao.installationEntity(appId, hostId)
            dao.upsertInstallation(
                existing?.copy(params = Json.map(params), lastDeploymentId = deploymentId, updatedAt = at)
                    ?: InstallationEntity(
                        appId = appId, hostId = hostId, params = Json.map(params), lastDeploymentId = deploymentId,
                        healthStatus = Health.UNKNOWN, healthDetail = "", healthCheckedAt = null, installedAt = at, updatedAt = at,
                    ),
            )
        }
    }
    override fun forgetInstallation(appId: Long, hostId: Long) = dao.forgetInstallation(appId, hostId)
    override fun setInstallationHealth(id: Long, status: String, detail: String, at: Long) = dao.setInstallationHealth(id, status, detail, at)

    override fun createDeployment(d: Deployment): Deployment {
        val id = dao.insertDeployment(
            DeploymentEntity(0, d.appId, d.hostId, d.command, Json.map(d.params), d.kind, d.status, d.exitCode, d.error, d.log, d.startedAt, d.finishedAt),
        )
        return d.copy(id = id)
    }
    override fun deployment(id: Long) = dao.deployment(id)?.toDeployment()
    override fun updateDeploymentLog(id: Long, log: String) = dao.updateDeploymentLog(id, log)
    override fun finishDeployment(id: Long, status: String, exitCode: Int?, error: String, log: String, at: Long) =
        dao.finishDeployment(id, status, exitCode, error, log, at)
    override fun interruptRunningDeployments(at: Long) = dao.interruptRunning(at, INTERRUPTED_ERROR)

    override fun insertSample(hostId: Long, s: Sample) = dao.upsertSample(SampleEntity.of(hostId, s))
    override fun latestSample(hostId: Long) = dao.sample(hostId)?.toSample()

    override fun <T> transaction(block: () -> T): T = db.runInTransaction<T> { block() }
}
