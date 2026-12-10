// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateUtils
import android.util.Log
import android.util.LruCache
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.core.ui.AppSnackbar
import com.gitlab.mudlej.MjPdfReader.data.Preferences
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteAnswerState
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteEntry
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteFilter
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteInbox
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteNotifier
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteReplyEntry
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteSelection
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteUnseen
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotes
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotesHttpException
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.agentNoteListMissesArrival
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.agentNoteSampleSize
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.agentNotesDeletedElsewhere
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.mergeAgentNotes
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.unseenListedNotes
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityAgentNotesListBinding
import com.gitlab.mudlej.MjPdfReader.databinding.ItemAgentNoteBinding
import com.gitlab.mudlej.MjPdfReader.ui.agents.AgentConversationLinks
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.io.File
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Agent notes of a review card, of a document, or all of them: the server's list merged with the
 * phone's cache. Tap opens a note; its replies are listed under it and open read-only. Long-press
 * picks notes (selection mode; taps then pick more): Mark as Read, Delete (on the server and here),
 * Select All, and for a single note the conversation that sent it. Mark All as Read (top right)
 * clears the dots of the notes listed. Marking read stays on this phone, as the dots do.
 */
class AgentNotesListActivity : AppCompatActivity() {
    private lateinit var binding: ActivityAgentNotesListBinding
    private val adapter = Adapter()
    private val filter by lazy {
        AgentNoteFilter(intent.getStringExtra(EXTRA_REVIEW_CARD_ID), intent.getStringExtra(EXTRA_DOCUMENT_ID))
    }
    private var loadJob: Job? = null
    /** What the list shows now, and the notes with a dot. */
    private var entries: List<AgentNoteEntry> = emptyList()
    private var unseen: Set<String> = emptySet()
    private var markAllShown = false
    private val selection = AgentNoteSelection()

    /** The bar while notes are picked; null outside selection mode. */
    @VisibleForTesting internal var selectionMode: ActionMode? = null
        private set

    /** The question before picked notes are deleted, while it is shown. */
    @VisibleForTesting internal var deleteQuestion: AlertDialog? = null
        private set

    private val thumbnails = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Opened over a document (its tab's reader): that tab brought forward closes it ([closeOverDocument]).
        if (!isTaskRoot) overDocument.getOrPut(taskId) { mutableListOf() } += java.lang.ref.WeakReference(this)
        binding = ActivityAgentNotesListBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Android 15+ draws the app under the status and navigation bars: keep the title bar and list clear of them.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setSupportActionBar(binding.agentNotesToolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.agent_notes)
        supportActionBar?.subtitle = intent.getStringExtra(EXTRA_SUBTITLE)?.takeIf(String::isNotBlank)
        binding.agentNotesList.layoutManager = LinearLayoutManager(this)
        binding.agentNotesList.adapter = adapter
        // New notes (arrived, not opened yet) carry a dot; it goes once the note is opened or marked as read.
        unseen = AgentNoteUnseen.load(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AgentNoteUnseen.ids.collect { ids ->
                    val before = unseen
                    unseen = ids
                    adapter.setUnseen(ids)
                    updateMarkAll()
                    // A note that arrives while the list is open (the one saying a new study session runs) is
                    // listed at once, not only after leaving and coming back.
                    if (agentNoteListMissesArrival(before, ids, entries.map { it.note.noteId }.toSet())) load()
                }
            }
        }
        // Notes picked before the screen was made again (rotation): picked again, pruned once the list is in.
        savedInstanceState?.getStringArrayList(STATE_SELECTED)?.takeIf { it.isNotEmpty() }?.let { ids ->
            ids.forEach(selection::toggle)
            startSelectionMode()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (selectionMode != null) outState.putStringArrayList(STATE_SELECTED, ArrayList(selection.ids))
    }

    override fun onStart() {
        super.onStart()
        load()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // Top right: Mark All as Read (while a listed note has a dot), and New session: a new study
    // session starts where its notes will appear.
    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.agent_notes_list_menu, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.agentNotesMarkAllRead)?.isVisible = markAllShown
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.agentNotesMarkAllRead -> {
            // Only the notes listed here: a list for one document or card leaves the others' dots.
            markRead(unseenListedNotes(entries, unseen))
            true
        }
        R.id.agentNotesNewSession -> {
            StudyModeControls.startStudySession(this, Preferences(PreferenceManager.getDefaultSharedPreferences(this)))
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    private fun updateMarkAll() {
        val shown = unseenListedNotes(entries, unseen).isNotEmpty()
        if (shown == markAllShown) return
        markAllShown = shown
        invalidateOptionsMenu()
    }

    /**
     * Mark as Read: the notes lose their dot (here and on the Agent notes icon), their notification and
     * their place behind the note screen's New note button, as opening them does on this phone. The
     * server is not told: agents take "opened" to mean the user saw the note.
     */
    private fun markRead(noteIds: Collection<String>) {
        if (noteIds.isEmpty()) return
        noteIds.forEach { noteId ->
            AgentNoteNotifier.cancel(this, noteId)
            AgentNoteInbox.opened(noteId)
        }
        AgentNoteUnseen.markRead(this, noteIds)
    }

    private fun load() {
        loadJob?.cancel()
        val store = AgentNotes.store(this)
        val api = AgentNotes.api(this)
        loadJob = lifecycleScope.launch {
            // The cache first, so the list is there at once; then the server's list.
            val started = SystemClock.elapsedRealtime()
            val local = withContext(Dispatchers.IO) { localEntries() }
            show(local, offline = false, loading = true)
            Log.i(AgentNotes.TAG, "agent-notes cached list notes=${local.size} ms=${SystemClock.elapsedRealtime() - started}")
            val server = withContext(Dispatchers.IO) {
                runCatching { api.list(filter.documentId, filter.reviewCardId, LIST_LIMIT) }
                    .onFailure { Log.i(AgentNotes.TAG, "agent notes list offline: ${it.javaClass.simpleName}") }
                    .getOrNull()
            }
            val merging = SystemClock.elapsedRealtime()
            var gone = emptyList<String>()
            val merged = withContext(Dispatchers.IO) {
                server?.forEach { store.updateNote(it) }
                val notes = store.notes()
                val replies = store.repliesByNote()
                val complete = server != null && server.size < LIST_LIMIT
                if (server != null) {
                    // Deleted on another device, or replaced by the agent's corrected note: forget the cached
                    // copy (unless a reply still waits). A mark's note is never listed by the server: it stays.
                    gone = agentNotesDeletedElsewhere(notes, server, replies, filter, complete)
                    gone.forEach { store.deleteNote(it) }
                }
                if (complete && filter.documentId == null && filter.reviewCardId == null) {
                    // A deleted note's dot goes with it.
                    AgentNoteUnseen.keepOnly(this@AgentNotesListActivity, server.orEmpty().map { it.noteId }.toSet() +
                        store.notes().map { it.noteId })
                }
                mergeAgentNotes(notes, server, replies, filter, complete)
            }
            markRead(gone)
            show(merged, offline = server == null, loading = false)
            Log.i(AgentNotes.TAG, "agent-notes merged list notes=${merged.size} ms=${SystemClock.elapsedRealtime() - merging}")
            // Notes this phone never stored (delivered elsewhere): fetch their images for thumbnails.
            val missing = merged.filter { it.serverOnly }.take(MAX_BACKGROUND_DOWNLOADS)
            if (missing.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    missing.forEach { entry ->
                        runCatching { store.saveNote(entry.note, api.downloadImage(entry.note)) }
                    }
                }
                show(withContext(Dispatchers.IO) {
                    val notes = store.notes()
                    mergeAgentNotes(notes, server, store.repliesByNote(), filter,
                        server != null && server.size < LIST_LIMIT)
                }, offline = server == null, loading = false)
            }
        }
    }

    private fun localEntries(): List<AgentNoteEntry> {
        val store = AgentNotes.store(this)
        val notes = store.notes()
        return mergeAgentNotes(notes, null, store.repliesByNote(), filter)
    }

    private fun show(entries: List<AgentNoteEntry>, offline: Boolean, loading: Boolean) {
        this.entries = entries
        // The cache's list can lack notes only the server has: picked notes are dropped from the full list only.
        if (!loading) keepListedSelection()
        adapter.submit(entries)
        binding.agentNotesProgress.visibility = if (loading && entries.isEmpty()) View.VISIBLE else View.GONE
        binding.agentNotesEmpty.visibility = if (!loading && entries.isEmpty()) View.VISIBLE else View.GONE
        binding.agentNotesOffline.visibility = if (offline) View.VISIBLE else View.GONE
        updateMarkAll()
    }

    /** Long-press on a note outside selection mode: the note is picked and the selection bar shows. */
    private fun beginSelection(noteId: String) {
        selection.clear()
        selection.toggle(noteId)
        startSelectionMode()
    }

    private fun startSelectionMode() {
        if (selectionMode == null) selectionMode = startSupportActionMode(selectionCallback)
        updateSelectionMode()
    }

    /** A tap (or long-press) on a note while notes are picked; the last one unpicked ends selection mode. */
    private fun toggleSelected(noteId: String) {
        selection.toggle(noteId)
        if (selection.isEmpty()) selectionMode?.finish() else updateSelectionMode()
    }

    /** After the list changed: notes no longer listed are no longer picked. */
    private fun keepListedSelection() {
        if (selectionMode == null || !selection.keepListed(entries)) return
        if (selection.isEmpty()) selectionMode?.finish() else updateSelectionMode()
    }

    private fun updateSelectionMode() {
        val mode = selectionMode ?: return
        mode.title = getString(R.string.agent_notes_selected_count, selection.size)
        mode.invalidate()
        adapter.selectionChanged()
    }

    private val selectionCallback = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            mode.menuInflater.inflate(R.menu.agent_notes_selection_menu, menu)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            // One picked note that names its conversation: what its long-press offered before.
            val conversation = selection.conversationNote(entries)
            menu.findItem(R.id.agentNotesSelectionOpenConversation).isVisible = conversation != null
            menu.findItem(R.id.agentNotesSelectionCopyLink).isVisible = conversation?.conversationUrl != null
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val activity = this@AgentNotesListActivity
            when (item.itemId) {
                R.id.agentNotesSelectionMarkRead -> {
                    markRead(selection.ids)
                    mode.finish()
                }
                R.id.agentNotesSelectionDelete -> confirmDelete(selection.of(entries))
                R.id.agentNotesSelectionSelectAll -> {
                    selection.selectAll(entries)
                    updateSelectionMode()
                }
                R.id.agentNotesSelectionOpenConversation -> selection.conversationNote(entries)?.let { note ->
                    mode.finish()
                    AgentConversationLinks.openOrExplain(activity, note)
                }
                R.id.agentNotesSelectionCopyLink -> selection.conversationNote(entries)?.conversationUrl?.let { url ->
                    mode.finish()
                    AgentConversationLinks.copyLink(activity, url)
                }
                else -> return false
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            selectionMode = null
            selection.clear()
            adapter.selectionChanged()
        }
    }

    /** Delete in the selection bar: asks first; one note is named, several are counted. */
    private fun confirmDelete(picked: List<AgentNoteEntry>) {
        if (picked.isEmpty()) return
        val single = picked.singleOrNull()
        val builder = MaterialAlertDialogBuilder(this)
        if (single != null) {
            builder.setTitle(R.string.agent_note_delete_title)
                .setMessage(getString(R.string.agent_note_delete_message, single.note.title.ifBlank { getString(R.string.agent_note) }))
        } else {
            builder.setTitle(resources.getQuantityString(R.plurals.agent_notes_delete_title, picked.size, picked.size))
                .setMessage(R.string.agent_notes_delete_message)
        }
        deleteQuestion = builder
            .setPositiveButton(R.string.delete) { _, _ ->
                selectionMode?.finish()
                delete(picked)
            }
            .setNegativeButton(R.string.cancel, null)
            // Dismissed after its button's answer, maybe once the next question is up: forget only itself.
            .setOnDismissListener { dialog -> if (deleteQuestion === dialog) deleteQuestion = null }
            .show()
    }

    /** Deletes each note on the server and here (one already gone from the server counts as deleted). */
    private fun delete(picked: List<AgentNoteEntry>) {
        val api = AgentNotes.api(this)
        val store = AgentNotes.store(this)
        lifecycleScope.launch {
            val deleted = withContext(Dispatchers.IO) {
                picked.map { it.note.noteId }.filter { noteId ->
                    val result = runCatching { api.delete(noteId) }
                    val gone = result.isSuccess ||
                        (result.exceptionOrNull() as? AgentNotesHttpException)?.statusCode == 404
                    if (gone) store.deleteNote(noteId)
                    gone
                }
            }
            // A deleted note's dot and notification go with it, in a list for one document or card too.
            markRead(deleted)
            if (deleted.size < picked.size) {
                AppSnackbar.make(binding.root, R.string.agent_note_delete_failed, Snackbar.LENGTH_LONG).show()
            }
            load()
        }
    }

    private fun thumbnailFile(row: Row): File? {
        val store = AgentNotes.store(this)
        return when (row) {
            is Row.Note -> store.imageFile(row.entry.note.noteId)
            is Row.Reply -> store.replyImageFile(row.reply.replyId).takeIf(File::isFile)
        }
    }

    private fun bindThumbnail(holder: Holder, row: Row) {
        val key = row.key
        holder.binding.agentNoteThumbnail.tag = key
        thumbnails.get(key)?.let {
            holder.binding.agentNoteThumbnail.setImageBitmap(it)
            return
        }
        holder.binding.agentNoteThumbnail.setImageDrawable(null)
        val size = (56 * resources.displayMetrics.density).toInt()
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                thumbnailFile(row)?.let { decodeThumbnail(it, size) }
            } ?: return@launch
            thumbnails.put(key, bitmap)
            if (holder.binding.agentNoteThumbnail.tag == key) holder.binding.agentNoteThumbnail.setImageBitmap(bitmap)
        }
    }

    private fun relativeTime(createdAt: String, millis: Long?): String {
        val time = millis ?: runCatching { Instant.parse(createdAt).toEpochMilli() }.getOrNull() ?: return ""
        return DateUtils.getRelativeTimeSpanString(time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
    }

    private sealed interface Row {
        val key: String
        class Note(val entry: AgentNoteEntry) : Row {
            override val key get() = "note:" + entry.note.noteId
        }
        class Reply(val noteId: String, val reply: AgentNoteReplyEntry) : Row {
            override val key get() = "reply:" + reply.replyId
        }
    }

    private class Holder(val binding: ItemAgentNoteBinding) : RecyclerView.ViewHolder(binding.root)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        private var rows: List<Row> = emptyList()
        private var unseen: Set<String> = emptySet()

        fun setUnseen(ids: Set<String>) {
            if (ids == unseen) return
            unseen = ids
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        /** Selection mode began or ended, or a note was picked or unpicked. */
        fun selectionChanged() {
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        fun submit(entries: List<AgentNoteEntry>) {
            rows = entries.flatMap { entry ->
                listOf<Row>(Row.Note(entry)) + entry.replies.map { Row.Reply(entry.note.noteId, it) }
            }
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemAgentNoteBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = rows[position]
            val context = holder.itemView.context
            val indent = (if (row is Row.Reply) 40 else 0) * context.resources.displayMetrics.density
            holder.itemView.setPaddingRelative((16 * context.resources.displayMetrics.density + indent).toInt(),
                holder.itemView.paddingTop, holder.itemView.paddingEnd, holder.itemView.paddingBottom)
            when (row) {
                is Row.Note -> {
                    val note = row.entry.note
                    holder.binding.agentNoteTitle.text = note.title.ifBlank { context.getString(R.string.agent_note) }
                    val state = context.getString(when (row.entry.state) {
                        AgentNoteAnswerState.ANSWERED -> R.string.agent_note_answered
                        AgentNoteAnswerState.NOT_ANSWERED -> R.string.agent_note_not_answered
                        AgentNoteAnswerState.NOT_SENT_YET -> R.string.agent_note_not_sent_yet
                    })
                    holder.binding.agentNoteSubtitle.text = listOf(relativeTime(note.createdAt, null), state)
                        .filter(String::isNotBlank).joinToString(" · ")
                    val new = note.noteId in unseen
                    holder.binding.agentNoteUnseenDot.visibility = if (new) View.VISIBLE else View.GONE
                    holder.itemView.contentDescription = if (new) {
                        context.getString(R.string.agent_note_new_prefix, holder.binding.agentNoteTitle.text)
                    } else null
                    // Picked: the row is tinted and its thumbnail checked; screen readers say "selected".
                    val picked = selectionMode != null && note.noteId in selection
                    holder.itemView.isActivated = picked
                    holder.itemView.isSelected = picked
                    holder.binding.agentNoteSelectedCheck.visibility = if (picked) View.VISIBLE else View.GONE
                    holder.itemView.setOnClickListener {
                        if (selectionMode != null) {
                            toggleSelected(note.noteId)
                        } else {
                            startActivity(AgentNoteActivity.intent(this@AgentNotesListActivity, note.noteId))
                        }
                    }
                    holder.itemView.setOnLongClickListener {
                        if (selectionMode != null) toggleSelected(note.noteId) else beginSelection(note.noteId)
                        true
                    }
                }
                is Row.Reply -> {
                    val reply = row.reply
                    holder.binding.agentNoteTitle.text = context.getString(
                        if (reply.pending) R.string.agent_note_reply_not_sent else R.string.agent_note_your_reply,
                    )
                    // "Linked PDF only" only when the reply did not leave the agent everything it uses by default.
                    holder.binding.agentNoteSubtitle.text = listOf(relativeTime(reply.createdAt, reply.createdAtMillis),
                        agentNoteReplySourcesNote(reply.sources)?.let(context::getString).orEmpty(),
                        reply.message.orEmpty()).filter(String::isNotBlank).joinToString(" · ")
                    holder.itemView.isActivated = false
                    holder.itemView.isSelected = false
                    holder.binding.agentNoteSelectedCheck.visibility = View.GONE
                    // Replies are never picked: while notes are, a tap on one does nothing.
                    holder.itemView.setOnClickListener {
                        if (selectionMode != null) return@setOnClickListener
                        startActivity(AgentNoteActivity.replyIntent(this@AgentNotesListActivity, row.noteId, reply.replyId))
                    }
                    holder.itemView.isClickable = selectionMode == null
                    holder.itemView.setOnLongClickListener(null)
                    holder.itemView.isLongClickable = false
                    holder.binding.agentNoteUnseenDot.visibility = View.GONE
                    holder.itemView.contentDescription = null
                }
            }
            bindThumbnail(holder, row)
        }
    }

    override fun onDestroy() {
        overDocument[taskId]?.let { lists ->
            lists.removeAll { it.get() == null || it.get() === this }
            if (lists.isEmpty()) overDocument.remove(taskId)
        }
        super.onDestroy()
    }

    companion object {
        /** The lists open over a tab's document, by the tab's task id (main thread only). */
        private val overDocument = mutableMapOf<Int, MutableList<java.lang.ref.WeakReference<AgentNotesListActivity>>>()

        /**
         * The tab [taskId] is brought forward to show its document (its tab tapped, Back on a note, the
         * viewer button): a list opened over that document closes first, so the document shows and not the
         * list (tapping the PDF's tab on a note opened from the list showed the list).
         * Back from a note opened from the list still leads to the list. Main thread.
         */
        fun closeOverDocument(taskId: Int) {
            overDocument.remove(taskId)?.forEach { reference ->
                reference.get()?.takeIf { !it.isFinishing && !it.isTaskRoot }?.finish()
            }
        }

        const val EXTRA_REVIEW_CARD_ID = "agent_notes_review_card_id"
        const val EXTRA_DOCUMENT_ID = "agent_notes_document_id"
        const val EXTRA_SUBTITLE = "agent_notes_subtitle"
        private const val STATE_SELECTED = "agent_notes_selected"
        private const val LIST_LIMIT = 200
        private const val MAX_BACKGROUND_DOWNLOADS = 20

        /** All notes, or those of a review card or a document; [subtitle] names what is filtered. */
        fun intent(context: Context, reviewCardId: String? = null, documentId: String? = null, subtitle: String? = null): Intent =
            Intent(context, AgentNotesListActivity::class.java)
                .putExtra(EXTRA_REVIEW_CARD_ID, reviewCardId?.takeIf(String::isNotBlank))
                .putExtra(EXTRA_DOCUMENT_ID, documentId?.takeIf(String::isNotBlank))
                .putExtra(EXTRA_SUBTITLE, subtitle)

        fun decodeThumbnail(file: File, sizePx: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            // Center-cropped into a square: decode to at least the square's side along the short edge.
            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= sizePx) sample *= 2
            sample = maxOf(sample, agentNoteSampleSize(bounds.outWidth, bounds.outHeight, 4_000_000))
            return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
}
