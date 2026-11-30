// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import com.gitlab.mudlej.MjPdfReader.R
import java.io.File

/** Hands a checked update ([AppUpdateChecker.download]) to Android's package installer. */
object AppUpdateInstaller {
    private const val TAG = "ThoughtsAppUpdate"

    /** Android lets this app install packages (Settings › Install unknown apps); always true before Android 8. */
    fun allowed(context: Context): Boolean = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** The settings page where the person allows this app to install updates. */
    fun allowIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    /**
     * Installs [apk] over the running app. Android asks the person to confirm (or, from Android 12,
     * skips asking when this app installed the current version itself); the app closes when the new
     * version replaces it. The outcome arrives at [ResultReceiver].
     */
    fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("thoughts.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out, 64 * 1024) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val result = PendingIntent.getBroadcast(context, sessionId, Intent(context, ResultReceiver::class.java), flags)
            session.commit(result.intentSender)
        }
    }

    /** The installer's answers: confirm with the person, or say why it failed. */
    class ResultReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                        else intent.getParcelableExtra(Intent.EXTRA_INTENT)) ?: return
                    runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { Log.w(TAG, "Could not show the install confirmation", it); notifyFailure(context, null) }
                }
                PackageInstaller.STATUS_SUCCESS -> Log.i(TAG, "Update installed")
                PackageInstaller.STATUS_FAILURE_ABORTED -> Log.i(TAG, "Update cancelled")
                else -> {
                    val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    Log.w(TAG, "Update failed: status $status, $message")
                    notifyFailure(context, message)
                }
            }
        }

        private fun notifyFailure(context: Context, message: String?) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            AppUpdateNotifications.ensureChannel(context, manager)
            manager.notify(AppUpdateNotifications.FAILED_ID, NotificationCompat.Builder(context, AppUpdateNotifications.CHANNEL)
                .setSmallIcon(R.drawable.ic_app_update)
                .setContentTitle(context.getString(R.string.app_update_failed))
                .setContentText(message ?: context.getString(R.string.app_update_failed_detail))
                .setAutoCancel(true)
                .build())
        }
    }
}

/** The notification channel for app updates. */
object AppUpdateNotifications {
    const val CHANNEL = "app_updates"
    const val AVAILABLE_ID = 7301
    const val FAILED_ID = 7302

    fun ensureChannel(context: Context, manager: NotificationManager) {
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.app_update_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }
}
