package io.github.chinmay28.hostman.phone.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.chinmay28.hostman.core.phone.App
import io.github.chinmay28.hostman.core.phone.Deployment
import io.github.chinmay28.hostman.core.phone.Host
import io.github.chinmay28.hostman.core.phone.HostService
import io.github.chinmay28.hostman.core.phone.HostStatus
import io.github.chinmay28.hostman.core.phone.Installation
import io.github.chinmay28.hostman.core.phone.Sample
import io.github.chinmay28.hostman.phone.Phone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the screens read and do. Lists are Room flows, so a probe or a
 * deployment that lands in the database shows up on whichever screen is open;
 * actions run on a background thread and come back with their result or the
 * reason they failed, in the words the core gave it.
 */
class PhoneModel(app: Application) : AndroidViewModel(app) {
    val phone = Phone.get(app)
    private val dao = phone.db.dao()

    val hosts: StateFlow<List<Host>?> = dao.hostsFlow().map { l -> l.map { it.toHost() } }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val apps: StateFlow<List<App>?> = dao.appsFlow().map { l -> l.map { it.toApp() } }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val installations: StateFlow<List<Installation>> = dao.installationsFlow().map { l -> l.map { it.toInstallation() } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val samples: StateFlow<Map<Long, Sample>> = dao.samplesFlow().map { l -> l.associate { it.hostId to it.toSample() } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val running: StateFlow<List<Deployment>> = dao.runningDeployments().map { l -> l.map { it.toDeployment() } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun host(id: Long): Flow<Host?> = dao.hostFlow(id).map { it?.toHost() }
    fun app(id: Long): Flow<App?> = dao.appFlow(id).map { it?.toApp() }
    fun deployment(id: Long): Flow<Deployment?> = dao.deploymentFlow(id).map { it?.toDeployment() }
    fun deploymentsForApp(id: Long): Flow<List<Deployment>> = dao.deploymentsForApp(id).map { l -> l.map { it.toDeployment() } }
    fun deploymentsForHost(id: Long): Flow<List<Deployment>> = dao.deploymentsForHost(id).map { l -> l.map { it.toDeployment() } }

    /** Runs [block] off the main thread, after start-up; the result, or the failure's message. */
    suspend fun <T> io(block: Phone.() -> T): Result<T> = withContext(Dispatchers.IO) {
        runCatching { phone.await().block() }.recoverCatching { throw Failure(HostService.message(it)) }
    }

    class Failure(message: String) : Exception(message)

    /**
     * While a screen is up: every host is probed and every installation's
     * health checked once a minute, as the server's poller and checker do.
     * Nothing runs while the app is closed — the phone is not a server.
     */
    fun monitor() {
        if (monitoring) return
        monitoring = true
        viewModelScope.launch {
            while (isActive) {
                refreshAll()
                delay(POLL_MS)
            }
        }
    }

    @Volatile
    private var monitoring = false

    suspend fun refreshAll() {
        io {
            val hostList = store.hosts()
            hostList.map { h -> io.submit { runCatching { hosts.probe(h) } } }.forEach { it.get() }
            val online = store.hosts().filter { it.status == HostStatus.ONLINE }.map { it.id }.toSet()
            store.installations().filter { it.hostId in online || it.healthType == "none" }
                .map { i -> io.submit { runCatching { health.checkAndRecord(i) } } }.forEach { it.get() }
        }
    }

    private companion object {
        const val POLL_MS = 60_000L
    }
}
