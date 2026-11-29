// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Sync that waits for the user's OK to use mobile data, or for Wi-Fi, is not running: the phone
 * must not show "Syncing…" for it (on 26 Nov it did, for hours, while nothing was downloaded).
 */
class WaitingSyncIsNotWorkingTest {
    private fun record(status: String, event: String) = SyncOperationRecord(
        "op", null, SyncOperationKind.SYNC, status, 1, 2, listOf(event),
        phase = syncRunPhase(status, event),
    )

    @Test
    fun aSyncThatWaitsForTheMobileDataAnswerIsNotWorking() {
        val waiting = record(SyncOperationStore.STATUS_WAITING, "Waiting for mobile-data approval or Wi-Fi")
        assertEquals(SyncRunPhase.WAITING_USER, waiting.phase)
        assertFalse(isWorkingSyncOperation(waiting))
        assertEquals("waiting", syncCommandState(waiting))
    }

    @Test
    fun aSyncThatWaitsForWifiIsNotWorking() {
        assertFalse(isWorkingSyncOperation(record(SyncOperationStore.STATUS_WAITING, "Waiting for Wi-Fi")))
        assertFalse(isWorkingSyncOperation(record(SyncOperationStore.STATUS_WAITING, "Waiting for an unmetered network")))
    }

    @Test
    fun aSyncThatTransfersOrIsQueuedIsWorking() {
        assertTrue(isWorkingSyncOperation(record(SyncOperationStore.STATUS_QUEUED, "Synchronization approved for mobile data")))
        assertTrue(isWorkingSyncOperation(record(SyncOperationStore.STATUS_SYNCING, "Downloading 3 PDFs")))
        assertFalse(isWorkingSyncOperation(record(SyncOperationStore.STATUS_SYNCED, "Completed")))
    }
}
