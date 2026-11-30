// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.home

import android.content.Context
import android.os.SystemClock
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.gitlab.mudlej.MjPdfReader.data.sync.FedoraRepository
import com.gitlab.mudlej.MjPdfReader.data.sync.LibraryProjectStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * This Library's Project links (GET /v1/project-links) by Project id, asked at most once a minute and kept while the
 * app runs. The Library shows each shared Project's state from it; a server without the list (404) shows nothing new,
 * and a failure keeps what was known.
 */
internal object ProjectLinkCache {
    private const val INTERVAL_MS = 60_000L
    private val lock = Mutex()
    @Volatile private var states: Map<String, ProjectShares.LinkState> = emptyMap()
    // Every link (one per person a Project is shared with): the notices read them.
    @Volatile private var links: List<ProjectShares.LinkState> = emptyList()
    @Volatile private var askedAt: Long? = null

    fun current(): Map<String, ProjectShares.LinkState> = states

    fun currentLinks(): List<ProjectShares.LinkState> = links

    /** What the Share… dialog just read: every link of the Library. */
    fun remember(fresh: List<ProjectShares.LinkState>) {
        links = fresh
        states = ProjectShares.linkStates(fresh)
        askedAt = SystemClock.elapsedRealtime()
    }

    suspend fun refresh(context: Context): Map<String, ProjectShares.LinkState> = lock.withLock {
        val now = SystemClock.elapsedRealtime()
        val last = askedAt
        if (last != null && now - last < INTERVAL_MS) return@withLock states
        askedAt = now
        try {
            val (code, answer) = withContext(Dispatchers.IO) {
                FedoraRepository(context.applicationContext).serverJson("GET", "/v1/project-links")
            }
            if (code in 200..299) ProjectShares.allLinks(answer).let { links = it; states = ProjectShares.linkStates(it) }
            else if (code == 404) { links = emptyList(); states = emptyMap() }
        } catch (error: CancellationException) { throw error } catch (error: Exception) {
            // Offline, or Sync is not set up: nothing new to show.
        }
        states
    }
}

/**
 * Tells once per ended link that a Project is no longer shared (ProjectShares.notices): the member whose copy froze,
 * and the owner whose member left. Home checks after each Sync and whenever it shows.
 */
internal class ProjectLinkNotices(private val activity: AppCompatActivity) {
    private val preferences = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private var busy = false

    private fun shown(): Set<String> = preferences.getStringSet(SHOWN, emptySet()).orEmpty()

    fun check() {
        if (busy) return
        busy = true
        activity.lifecycleScope.launch {
            val queue: List<Pair<ProjectShares.LinkState, String>> = try {
                val states = ProjectLinkCache.refresh(activity)
                val pending = ProjectShares.notices(ProjectShares.noticeCandidates(ProjectLinkCache.currentLinks(), states), shown())
                if (pending.isEmpty()) emptyList() else {
                    val names = withContext(Dispatchers.IO) {
                        runCatching {
                            LibraryProjectStore(activity).projects().mapNotNull { value ->
                                val project = value.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                                val id = project.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
                                id to project.get("name")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                            }.toMap()
                        }.getOrDefault(emptyMap())
                    }
                    // A Project this Library does not have (yet) is told about once it has it.
                    pending.mapNotNull { state -> names[state.projectId]?.let { state to it } }
                }
            } catch (error: CancellationException) { busy = false; throw error }
            showNext(queue)
        }
    }

    private fun showNext(queue: List<Pair<ProjectShares.LinkState, String>>) {
        val alive = !activity.isFinishing && !activity.isDestroyed &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val (state, name) = queue.firstOrNull()?.takeIf { alive } ?: run { busy = false; return }
        val key = ProjectShares.noticeKey(state)
        val sentence = ProjectShares.linkSentence(state)
        if (sentence == null || key in shown()) return showNext(queue.drop(1))
        preferences.edit().putStringSet(SHOWN, shown() + key).apply()
        // Others may still share it: then the title says who left, not that the Project is no longer shared.
        val othersStay = ProjectLinkCache.current()[state.projectId]?.let { it.live && it.linkId != state.linkId } == true
        MaterialAlertDialogBuilder(activity)
            .setTitle(if (othersStay) "${state.peer} left “$name”" else "“$name” is no longer shared")
            .setMessage(sentence)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { showNext(queue.drop(1)) }
            .show()
    }

    private companion object {
        const val PREFERENCES = "project_link_notices"
        /** The links told about, as ProjectShares.noticeKey. */
        const val SHOWN = "shown"
    }
}
