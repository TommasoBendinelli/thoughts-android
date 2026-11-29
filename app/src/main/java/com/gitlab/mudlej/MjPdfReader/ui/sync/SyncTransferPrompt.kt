// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.sync

import androidx.appcompat.app.AppCompatActivity
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.sync.SyncCommandResult
import com.gitlab.mudlej.MjPdfReader.data.sync.SyncTransferCoordinator
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsNetworkPolicy
import com.gitlab.mudlej.MjPdfReader.data.sync.SyncTransferPlan
import com.gitlab.mudlej.MjPdfReader.data.sync.SyncTransferStateStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder

fun showSyncTransferPrompt(activity: AppCompatActivity, plan: SyncTransferPlan) {
    if (activity.isFinishing || plan.canRunOnMetered) return
    val current = SyncTransferStateStore(activity).load()
        ?.takeIf { it.planId == plan.planId && !it.canRunOnMetered }
        ?: return
    MaterialAlertDialogBuilder(activity)
        .setTitle(R.string.sync_transfer_prompt_title)
        .setMessage(SyncTransferCoordinator.promptMessage(activity, current))
        .setNegativeButton(R.string.sync_transfer_wait_wifi) { _, _ ->
            SyncTransferCoordinator.waitForWifi(activity, current.planId)
        }
        .setPositiveButton(R.string.sync_transfer_continue_mobile) { _, _ ->
            SyncTransferCoordinator.approve(activity, current.planId)
        }
        .setOnCancelListener {
            SyncTransferCoordinator.waitForWifi(activity, current.planId)
        }
        .show()
}

/**
 * A Sync the user starts again on mobile data while that Sync waits for their OK to use it (or for
 * Wi-Fi, which they chose before) asks the question again (true), so the tap neither says "already
 * queued" nor leaves the Sync waiting unseen; false when there is no such question.
 */
fun askAgainForMobileData(activity: AppCompatActivity, result: SyncCommandResult): Boolean {
    // A Sync that waited for Wi-Fi is restarted by the tap and so comes back queued.
    if (!result.reused || result.state !in setOf("waiting", "queued")) return false
    if (ThoughtsNetworkPolicy.isUnmetered(activity)) return false
    val plan = SyncTransferStateStore(activity).load()
        ?.takeIf { it.operationId == result.operationId && !it.canRunOnMetered }
        ?: return false
    showSyncTransferPrompt(activity, plan)
    return true
}
