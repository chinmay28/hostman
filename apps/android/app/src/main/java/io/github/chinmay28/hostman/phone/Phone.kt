package io.github.chinmay28.hostman.phone

import android.content.Context
import io.github.chinmay28.hostman.core.phone.Deployer
import io.github.chinmay28.hostman.core.phone.HealthChecker
import io.github.chinmay28.hostman.core.phone.HostOps
import io.github.chinmay28.hostman.core.phone.HostService
import io.github.chinmay28.hostman.core.phone.JschSsh
import io.github.chinmay28.hostman.phone.data.PhoneDatabase
import io.github.chinmay28.hostman.phone.data.RoomPhoneStore
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * HostMan on this phone, wired together once per process: Room for the data,
 * JSch for SSH, the Keystore-wrapped key, and the core's services over them.
 * Every decision is in :core; this is only which implementation goes where.
 */
class Phone private constructor(context: Context) {
    val db = PhoneDatabase.open(context)
    val store = RoomPhoneStore(db)
    val vault = KeyVault(context)
    val ssh = JschSsh()
    val hosts = HostService(store, ssh, vault::key)
    val ops = HostOps(hosts)
    val deployer = Deployer(store, hosts)
    val health = HealthChecker(store, hosts, ::httpStatus, deployer::isRunning)

    /** Background work that is not a deployment: probes, checks, a screen's SSH calls. */
    val io = Executors.newFixedThreadPool(4)

    private val ready = CountDownLatch(1)

    /** Waits for the start-up work (see [get]); call off the main thread before touching data. */
    fun await(): Phone {
        ready.await()
        return this
    }

    /** Said once, on the first screen after an upgrade from the on-phone server. */
    @Volatile
    var notice: String? = null

    private fun httpStatus(url: String): Int {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = HTTP_TIMEOUT_MS
            c.readTimeout = HTTP_TIMEOUT_MS
            c.instanceFollowRedirects = true
            return c.responseCode
        } finally {
            c.disconnect()
        }
    }

    companion object {
        /** deploy.httpTimeout. */
        private const val HTTP_TIMEOUT_MS = 8_000

        @Volatile
        private var instance: Phone? = null

        fun get(context: Context): Phone = instance ?: synchronized(this) {
            instance ?: Phone(context.applicationContext).also { p ->
                instance = p
                p.io.execute {
                    try {
                        // A deployment the process died in the middle of has nobody watching it.
                        p.store.interruptRunningDeployments(System.currentTimeMillis())
                        p.notice = LegacyImport.runOnce(context.applicationContext, p.store, p.vault)
                        p.vault.key()
                    } finally {
                        p.ready.countDown()
                    }
                }
            }
        }
    }
}
