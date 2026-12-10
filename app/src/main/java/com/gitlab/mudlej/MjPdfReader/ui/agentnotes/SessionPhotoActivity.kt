// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotes
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Start a session from a picture taken with the phone ([PictureSource.PHONE]): the camera app takes it, and it opens as
 * the session's first note, as a glasses picture does (StudySessionStart.preparePicture). No screen of its own: it only
 * holds the camera app's result. From the gallery ([PictureSource.GALLERY]) the photo picker gives the picture instead.
 */
class SessionPhotoActivity : ComponentActivity() {
    private var file: File? = null

    private val camera = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val shot = file
        file = null
        if (shot == null || !taken || !shot.isFile || shot.length() == 0L) {
            shot?.delete()
            finish()
            return@registerForActivityResult
        }
        open { try { PictureSource.phonePhoto(shot).bytes } finally { shot.delete() } }
    }

    private val gallery = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) {
            finish()
            return@registerForActivityResult
        }
        open { PictureSource.galleryPhoto(applicationContext, uri).bytes }
    }

    /** The picture ([read] gives its JPEG) opens as the session's first note. */
    private fun open(read: () -> ByteArray) {
        val app = applicationContext
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val agent = intent.getStringExtra(EXTRA_AGENT) ?: StudySessionStart.CLAUDE
        val where = intent.getStringExtra(EXTRA_WHERE).orEmpty()
        lifecycleScope.launch {
            val note = withContext(Dispatchers.IO) {
                try {
                    StudySessionStart.preparePicture(app, read(), title, agent, where)
                } catch (error: Exception) {
                    Log.w(AgentNotes.TAG, "session photo not read: ${error.javaClass.simpleName}")
                    null
                }
            }
            if (note == null) {
                Toast.makeText(app, R.string.agent_notes_session_picture_failed, Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(app, R.string.agent_notes_session_picture_ready, Toast.LENGTH_LONG).show()
                startActivity(AgentNoteActivity.intent(this@SessionPhotoActivity, note.noteId))
            }
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        file = savedInstanceState?.getString(STATE_FILE)?.let(::File)
        if (savedInstanceState != null) return
        if (intent.getBooleanExtra(EXTRA_GALLERY, false)) {
            try {
                gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            } catch (_: android.content.ActivityNotFoundException) {
                Toast.makeText(this, R.string.agent_notes_session_picture_failed, Toast.LENGTH_LONG).show()
                finish()
            }
            return
        }
        val target = PictureSource.cameraFile(this)
        file = target
        try {
            camera.launch(FileProvider.getUriForFile(this, "$packageName.fileprovider", target))
        } catch (_: android.content.ActivityNotFoundException) {
            file = null
            Toast.makeText(this, R.string.feedback_picture_no_camera, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        file?.let { outState.putString(STATE_FILE, it.path) }
    }

    companion object {
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_AGENT = "agent"
        private const val EXTRA_WHERE = "where"
        private const val EXTRA_GALLERY = "gallery"
        private const val STATE_FILE = "file"

        fun intent(context: Context, title: String, agent: String, where: String, gallery: Boolean = false): Intent =
            Intent(context, SessionPhotoActivity::class.java)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_AGENT, agent)
                .putExtra(EXTRA_WHERE, where)
                .putExtra(EXTRA_GALLERY, gallery)
    }
}
