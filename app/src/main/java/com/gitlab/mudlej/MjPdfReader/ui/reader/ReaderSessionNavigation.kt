// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent

internal object ReaderSessionNavigation {
    const val EXTRA_SHOW_EMPTY_VIEWER = "showEmptyViewer"
    private const val PREFERENCES = "reader_navigation"
    private const val LAST_TASK = "last_reader_task"

    fun remember(activity: Activity) {
        activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putInt(LAST_TASK, activity.taskId).apply()
    }

    fun open(activity: Activity) {
        val lastTask = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getInt(LAST_TASK, -1)
        val tasks = activity.getSystemService(ActivityManager::class.java).appTasks
            .filter { it.taskInfo.baseActivity?.className == MainActivity::class.java.name }
        val ordered = tasks.sortedByDescending { it.taskInfo.taskId == lastTask }
        for (task in ordered) {
            // A task may have been closed between enumeration and navigation. The document shows, not a list over it.
            if (runCatching {
                    @Suppress("DEPRECATION")
                    val info = task.taskInfo
                    com.gitlab.mudlej.MjPdfReader.ui.agentnotes.AgentNotesListActivity.closeOverDocument(
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) info.taskId else info.id)
                    task.moveToFront()
                }.isSuccess) return
        }
        // No reader, but a note or page tab still open: it comes back, rather than an empty viewer ("Pick File")
        // that leads nowhere. The most recent first.
        val pages = activity.getSystemService(ActivityManager::class.java).appTasks
            .filter { runCatching { it.taskInfo.baseActivity?.className }.getOrNull() in TAB_ACTIVITIES }
        for (task in pages) {
            if (runCatching { task.moveToFront() }.isSuccess) return
        }
        activity.startActivity(Intent(activity, MainActivity::class.java)
            .putExtra(EXTRA_SHOW_EMPTY_VIEWER, true))
    }

    /** The tabs of the viewer that are no reader: an agent note, an HTML page, a live page. */
    private val TAB_ACTIVITIES = setOf(
        com.gitlab.mudlej.MjPdfReader.ui.agentnotes.AgentNoteActivity::class.java.name,
        com.gitlab.mudlej.MjPdfReader.ui.html.HtmlAttachmentActivity::class.java.name,
        com.gitlab.mudlej.MjPdfReader.ui.html.LivePageActivity::class.java.name,
    )
}
