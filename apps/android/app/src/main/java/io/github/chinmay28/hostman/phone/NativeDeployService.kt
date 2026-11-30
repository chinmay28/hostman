package io.github.chinmay28.hostman.phone

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.chinmay28.hostman.HostManApp
import io.github.chinmay28.hostman.R
import io.github.chinmay28.hostman.core.DeploymentSnapshot
import io.github.chinmay28.hostman.core.phone.Cancel
import io.github.chinmay28.hostman.core.phone.Deploy
import io.github.chinmay28.hostman.core.phone.Deployment
import io.github.chinmay28.hostman.core.phone.HealthChecker
import io.github.chinmay28.hostman.core.phone.Health
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Runs the phone's deployments. On a server a deployment outlives the page
 * that started it; on the phone the deployment IS this app, so it runs in a
 * foreground service of its own, which keeps the SSH session alive after the
 * screen is left and shows the latest line of output in the shade, then how
 * it ended — the same notification the thin client's DeploymentService
 * shows, made from the same core/DeploymentSnapshot.
 */
class NativeDeployService : Service() {
    private val running = ConcurrentHashMap<Long, Cancel>()

    @Volatile
    private var foregroundId: Long? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getLongExtra(EXTRA_ID, 0) ?: 0
        when (intent?.action) {
            ACTION_RUN -> if (id > 0 && !running.containsKey(id)) run(id)
            ACTION_CANCEL -> running[id]?.cancel()
        }
        if (running.isEmpty()) stop()
        // A deployment the process lost is marked interrupted at the next start; it is not re-run blind.
        return START_NOT_STICKY
    }

    private fun run(id: Long) {
        val cancel = Cancel()
        running[id] = cancel
        promoteOrNotify(id, progress(id, getString(R.string.deployment_watching, id), ""))
        thread(name = "hostman-deploy-$id") {
            val phone = Phone.get(this).await()
            val dep = phone.store.deployment(id)
            if (dep == null || dep.status != Deploy.RUNNING) {
                done(id, null)
                return@thread
            }
            val title = DeploymentSnapshot(id, Deploy.RUNNING, dep.kind, dep.appName, dep.hostName, null, "", "").title
            val tail = StringBuilder()
            var lastPost = 0L
            val finished = try {
                phone.deployer.execute(dep, cancel, { chunk ->
                    synchronized(tail) {
                        tail.append(chunk)
                        if (tail.length > 4096) tail.delete(0, tail.length - 4096)
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastPost > 1_000) {
                        lastPost = now
                        notify(progressId(id), progress(id, title, DeploymentSnapshot.lastLine(synchronized(tail) { tail.toString() })))
                    }
                })
            } catch (e: Exception) {
                phone.store.finishDeployment(id, Deploy.FAILED, null, e.message ?: "failed", dep.log, System.currentTimeMillis())
                phone.store.deployment(id)
            }
            if (finished != null && finished.status == Deploy.SUCCEEDED && finished.kind == Deploy.INSTALL) settle(phone, finished)
            done(id, finished?.let { ending(it) })
        }
    }

    /** After a deploy, the health check gets a minute to see the app come up. deploy.Checker.CheckSoon. */
    private fun settle(phone: Phone, dep: Deployment) {
        phone.io.execute {
            Thread.sleep(HealthChecker.SETTLE_INTERVAL_MS)
            repeat(HealthChecker.SETTLE_ATTEMPTS) {
                val inst = phone.store.findInstallation(dep.appId, dep.hostId) ?: return@execute
                if (phone.health.checkAndRecord(inst).first != Health.FAILING) return@execute
                Thread.sleep(HealthChecker.SETTLE_INTERVAL_MS)
            }
        }
    }

    private fun ending(d: Deployment): Notification {
        val s = DeploymentSnapshot(d.id, d.status, d.kind, d.appName, d.hostName, d.exitCode, d.error, DeploymentSnapshot.lastLine(d.log))
        return NotificationCompat.Builder(this, HostManApp.CHANNEL_DEPLOYED)
            .setSmallIcon(R.drawable.ic_stat_hostman)
            .setContentTitle(s.title)
            .setContentText(s.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(s.text))
            .setContentIntent(open(d.id))
            .setAutoCancel(true)
            .setCategory(if (s.succeeded) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_ERROR)
            .build()
    }

    @Synchronized
    private fun done(id: Long, ending: Notification?) {
        running.remove(id)
        nm().cancel(progressId(id))
        if (ending != null) notify(resultId(id), ending)
        if (foregroundId == id) {
            val next = running.keys.firstOrNull()
            if (next != null) promote(next, progress(next, getString(R.string.deployment_watching, next), "")) else stop()
        }
    }

    @Synchronized
    private fun promoteOrNotify(id: Long, n: Notification) {
        if (foregroundId == null) promote(id, n) else notify(progressId(id), n)
    }

    private fun promote(id: Long, n: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, progressId(id), n, type)
        foregroundId = id
    }

    private fun stop() {
        foregroundId = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running.values.forEach { it.cancel() }
        super.onDestroy()
    }

    private fun progress(id: Long, title: String, text: String): Notification =
        NotificationCompat.Builder(this, HostManApp.CHANNEL_DEPLOYING)
            .setSmallIcon(R.drawable.ic_stat_hostman)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setProgress(0, 0, true)
            .setContentIntent(open(id))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .addAction(
                0, getString(R.string.notify_cancel_deploy),
                PendingIntent.getService(
                    this, progressId(id),
                    Intent(this, NativeDeployService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_ID, id),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .build()

    private fun open(id: Long): PendingIntent = PendingIntent.getActivity(
        this, resultId(id),
        Intent(this, NativeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(NativeActivity.EXTRA_DEPLOYMENT, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun nm() = getSystemService(NotificationManager::class.java)

    private fun notify(nid: Int, n: Notification) {
        runCatching { nm().notify(nid, n) }
    }

    companion object {
        private const val ACTION_RUN = "io.github.chinmay28.hostman.RUN_DEPLOYMENT"
        private const val ACTION_CANCEL = "io.github.chinmay28.hostman.CANCEL_DEPLOYMENT"
        private const val EXTRA_ID = "id"

        // Clear of DeploymentService's ids (10 000 and up, even/odd) and the downloads'.
        private fun progressId(id: Long) = 2_000_000 + (id % 1_000_000).toInt() * 2
        private fun resultId(id: Long) = progressId(id) + 1

        /** Runs deployment [id], already recorded by Deployer.start. Call while the app is in the foreground. */
        fun run(context: Context, id: Long) {
            ContextCompat.startForegroundService(context, Intent(context, NativeDeployService::class.java).setAction(ACTION_RUN).putExtra(EXTRA_ID, id))
        }

        fun cancel(context: Context, id: Long) {
            context.startService(Intent(context, NativeDeployService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_ID, id))
        }
    }
}
