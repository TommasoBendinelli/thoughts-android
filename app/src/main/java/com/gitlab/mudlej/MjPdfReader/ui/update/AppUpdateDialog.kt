// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.update

import android.text.format.Formatter
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.update.AppUpdateChecker
import com.gitlab.mudlej.MjPdfReader.data.update.AppUpdateInstaller
import com.gitlab.mudlej.MjPdfReader.data.update.AppUpdates
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Check for Updates: asks [AppUpdateChecker], says whether a newer version is offered and where from,
 * and on Update downloads, checks and installs it ([AppUpdateInstaller]).
 */
class AppUpdateDialog(private val activity: AppCompatActivity) {
    private val checker = AppUpdateChecker(activity.applicationContext)

    fun show() {
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.app_update_title)
            .setMessage(R.string.app_update_checking)
            .setNegativeButton(R.string.app_update_close, null)
            .show()
        activity.lifecycleScope.launch {
            val check = try { checker.check() } catch (error: CancellationException) { throw error } catch (error: Exception) {
                dialog.setMessage(activity.getString(R.string.app_update_check_failed, error.message ?: error.javaClass.simpleName)); return@launch
            }
            if (!dialog.isShowing) return@launch
            val update = check.update
            if (update == null) {
                dialog.setMessage(activity.getString(R.string.app_update_up_to_date, check.installedName) +
                    (check.problem?.let { "\n\n" + activity.getString(R.string.app_update_check_failed, it) } ?: ""))
                return@launch
            }
            dialog.dismiss()
            offer(update, check.installedName)
        }
    }

    private fun offer(update: AppUpdates.Update, installedName: String) {
        val from = activity.getString(if (update.source == AppUpdates.Source.SERVER) R.string.app_update_from_server else R.string.app_update_from_github)
        val size = if (update.sizeBytes > 0) " · " + Formatter.formatShortFileSize(activity, update.sizeBytes) else ""
        val message = activity.getString(R.string.app_update_offer, update.versionName, installedName, from) + size +
            update.notes.trim().takeIf(String::isNotEmpty)?.let { "\n\n" + it.take(1200) }.orEmpty()
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.app_update_title)
            .setMessage(message)
            .setPositiveButton(R.string.app_update_install) { _, _ -> start(update) }
            .setNegativeButton(R.string.app_update_later, null)
            .show()
    }

    private fun start(update: AppUpdates.Update) {
        if (!AppUpdateInstaller.allowed(activity)) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.app_update_title)
                .setMessage(R.string.app_update_allow)
                .setPositiveButton(R.string.app_update_open_settings) { _, _ -> activity.startActivity(AppUpdateInstaller.allowIntent(activity)) }
                .setNegativeButton(R.string.app_update_later, null)
                .show()
            return
        }
        val progress: AlertDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.app_update_title)
            .setMessage(activity.getString(R.string.app_update_downloading, update.versionName))
            .setCancelable(false)
            .show()
        activity.lifecycleScope.launch {
            try {
                var shown = -1
                val apk = checker.download(update) { done, total ->
                    val percent = if (total > 0) (done * 100 / total).toInt() else -1
                    if (percent != shown && (percent < 0 || percent % 5 == 0)) {
                        shown = percent
                        activity.runOnUiThread {
                            progress.setMessage(activity.getString(R.string.app_update_downloading, update.versionName) +
                                if (percent >= 0) " $percent%" else " " + Formatter.formatShortFileSize(activity, done))
                        }
                    }
                }
                progress.setMessage(activity.getString(R.string.app_update_installing))
                withContext(Dispatchers.IO) { AppUpdateInstaller.install(activity.applicationContext, apk) }
                progress.dismiss()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                progress.dismiss()
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.app_update_failed)
                    .setMessage(error.message ?: error.javaClass.simpleName)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
    }
}
