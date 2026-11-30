// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.update

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.ui.home.HomeActivity
import java.util.concurrent.TimeUnit

/** Once a day: is a newer app offered ([AppUpdateChecker])? Then a notification, once per version; tapping it opens the update. */
class AppUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val check = runCatching { AppUpdateChecker(applicationContext).check() }.getOrNull() ?: return Result.success()
        val update = check.update ?: return Result.success()
        val preferences = applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        if (preferences.getLong(NOTIFIED_CODE, 0) >= update.versionCode) return Result.success()
        val manager = applicationContext.getSystemService(NotificationManager::class.java) ?: return Result.success()
        AppUpdateNotifications.ensureChannel(applicationContext, manager)
        val open = PendingIntent.getActivity(applicationContext, AppUpdateNotifications.AVAILABLE_ID,
            Intent(applicationContext, HomeActivity::class.java).putExtra(HomeActivity.EXTRA_CHECK_FOR_UPDATES, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(AppUpdateNotifications.AVAILABLE_ID, NotificationCompat.Builder(applicationContext, AppUpdateNotifications.CHANNEL)
            .setSmallIcon(R.drawable.ic_app_update)
            .setContentTitle(applicationContext.getString(R.string.app_update_available, update.versionName))
            .setContentText(applicationContext.getString(R.string.app_update_available_detail, check.installedName))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
        preferences.edit().putLong(NOTIFIED_CODE, update.versionCode).apply()
        return Result.success()
    }

    companion object {
        private const val UNIQUE_NAME = "thoughts-app-update-check"
        private const val PREFERENCES = "app-updates"
        private const val NOTIFIED_CODE = "notified_version_code"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<AppUpdateWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
