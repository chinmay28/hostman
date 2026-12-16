package io.github.chinmay28.hostman

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Saying that the app moved to another server by itself: a notification on
 * the "Server failover" channel (the in-app notice is MainActivity's), and
 * asking for the permission to post it when a second server makes failover
 * possible at all.
 */
object FailoverNotice {
    private const val ID = 50

    /** Posts [text] as the failover notification; tapping it opens the app. Silently nothing without the permission. */
    fun post(context: Context, text: String) {
        if (!allowed(context)) return
        val open = PendingIntent.getActivity(
            context, ID,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, HostManApp.CHANNEL_FAILOVER)
            .setSmallIcon(R.drawable.ic_stat_hostman)
            .setContentTitle(context.getString(R.string.channel_failover))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(ID, n)
        } catch (_: SecurityException) {
            // Revoked between the check and the post: the in-app notice still shows.
        }
    }

    fun allowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /**
     * A second server was just saved, which is when failover becomes
     * possible: say in one line why the app would like to notify, then let
     * [ask] put up Android's own question. Nothing when already allowed.
     */
    fun explainThenAsk(activity: Activity, ask: () -> Unit) {
        if (allowed(activity)) return
        AlertDialog.Builder(activity)
            .setMessage(R.string.failover_permission_why)
            .setPositiveButton(R.string.failover_permission_ok) { _, _ -> ask() }
            .setNegativeButton(R.string.failover_permission_no, null)
            .show()
    }
}
