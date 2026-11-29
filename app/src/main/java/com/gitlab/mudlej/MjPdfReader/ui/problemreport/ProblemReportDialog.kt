// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.problemreport

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Base64
import android.util.Log
import android.view.PixelCopy
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.gitlab.mudlej.MjPdfReader.BuildConfig
import com.gitlab.mudlej.MjPdfReader.data.problemreport.ProblemReports
import com.gitlab.mudlej.MjPdfReader.data.sync.FedoraRepository
import com.gitlab.mudlej.MjPdfReader.data.sync.LocalBuildLogStore
import com.gitlab.mudlej.MjPdfReader.data.sync.SyncDiagnosticBatcher
import com.gitlab.mudlej.MjPdfReader.data.sync.SyncOperationStore
import com.gitlab.mudlej.MjPdfReader.data.sync.loadSavedSyncDetails
import com.gitlab.mudlej.MjPdfReader.data.sync.savedSyncDiagnosticBundle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Report a problem (thoughts-server protocol/problem-reports.md): the screen as it was, the app's own
 * logs and the person's words, for the person who runs the server. The picture and the logs are shown
 * first and each can be left out.
 */
class ProblemReportDialog(private val activity: AppCompatActivity, private val place: String? = null) {
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    /** Takes the picture of the screen first (the dialog would cover it), then opens. */
    fun show() {
        capture { picture ->
            activity.lifecycleScope.launch {
                val logs = withContext(Dispatchers.IO) { runCatching { collectLogs() }.getOrDefault(emptyList()) }
                if (!activity.isFinishing && !activity.isDestroyed) open(picture, ProblemReports.fitted(logs))
            }
        }
    }

    private fun capture(done: (Bitmap?) -> Unit) {
        val window = activity.window
        val view = window?.decorView
        if (view == null || view.width <= 0 || view.height <= 0) return done(null)
        val (width, height) = ProblemReports.scaledSize(view.width, view.height)
        val bitmap = runCatching { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return done(null)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return done(drawn(view, bitmap))
        try {
            PixelCopy.request(window, Rect(0, 0, view.width, view.height), bitmap, { result ->
                done(if (result == PixelCopy.SUCCESS) bitmap else drawn(view, bitmap))
            }, Handler(Looper.getMainLooper()))
        } catch (error: IllegalArgumentException) {
            Log.i(TAG, "the screen could not be copied: ${error.message}")
            done(drawn(view, bitmap))
        }
    }

    private fun drawn(view: View, bitmap: Bitmap): Bitmap? = runCatching {
        val canvas = Canvas(bitmap)
        canvas.scale(bitmap.width / view.width.toFloat(), bitmap.height / view.height.toFloat())
        view.draw(canvas)
        bitmap
    }.getOrNull()

    /** The newest Sync runs in full (as "Copy diagnostics" has them), the rest in short, and this app's logcat. */
    private fun collectLogs(): List<ProblemReports.Log> {
        val context = activity.applicationContext
        val logs = mutableListOf<ProblemReports.Log>()
        runCatching {
            SyncDiagnosticBatcher.flushAll()
            val store = SyncOperationStore(context)
            val runs = store.summaries().sortedByDescending { it.startedAtEpochMillis }
            val latest = runs.take(3).mapNotNull { summary ->
                val run = store.operationWithEvents(summary.id) ?: return@mapNotNull null
                savedSyncDiagnosticBundle(run, loadSavedSyncDetails(context, run, includeRawArchive = false), LocalBuildLogStore()::read)
            }
            if (latest.isNotEmpty()) logs += ProblemReports.Log("sync-latest-runs", latest.joinToString("\n\n--- Earlier run ---\n\n"))
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
            val short = runs.take(60).joinToString("") { run ->
                "${stamp.format(Date(run.startedAtEpochMillis))} ${run.kind} ${run.status} ${run.phase} ${run.target.orEmpty()} ${run.displayMessage}\n"
            }
            if (short.isNotEmpty()) logs += ProblemReports.Log("sync-runs", short)
        }.onFailure { Log.w(TAG, "the Sync runs could not be read", it) }
        runCatching {
            // Only this app's own lines: no permission needed for them.
            val process = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "4000", "--pid", Process.myPid().toString())
                .redirectErrorStream(true).start()
            val text = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()
            if (text.isNotBlank()) logs += ProblemReports.Log("logcat", text)
        }.onFailure { Log.w(TAG, "logcat could not be read", it) }
        return logs
    }

    private fun open(picture: Bitmap?, logs: List<ProblemReports.Log>) {
        val kinds = RadioGroup(activity).apply { orientation = RadioGroup.HORIZONTAL }
        val problem = RadioButton(activity).apply { id = View.generateViewId(); text = "Something does not work"; isChecked = true }
        val idea = RadioButton(activity).apply { id = View.generateViewId(); text = "An idea"; setPadding(paddingLeft, 0, dp(8), 0) }
        kinds.addView(problem); kinds.addView(idea)
        val description = EditText(activity).apply {
            hint = "What happened, and what did you expect? The more exact, the easier to fix."
            minLines = 4; maxLines = 10; gravity = android.view.Gravity.TOP
        }
        val thumbnail = ImageView(activity).apply {
            adjustViewBounds = true; maxHeight = dp(180); scaleType = ImageView.ScaleType.FIT_START
            setImageBitmap(picture); visibility = if (picture == null) View.GONE else View.VISIBLE
            contentDescription = "The screen when you chose Report a problem"
        }
        val includePicture = CheckBox(activity).apply {
            text = "Include this picture of the screen"; isChecked = picture != null; isEnabled = picture != null
            setOnCheckedChangeListener { _, checked -> thumbnail.alpha = if (checked) 1f else 0.35f }
        }
        val logBytes = logs.sumOf { it.text.toByteArray().size.toLong() }
        val includeLogs = CheckBox(activity).apply {
            text = "Include the app's logs (${ProblemReports.size(logBytes)})"; isChecked = logs.isNotEmpty(); isEnabled = logs.isNotEmpty()
        }
        val showLogs = TextView(activity).apply {
            text = "Show the logs"; setTextColor(com.google.android.material.color.MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
            setPadding(0, dp(4), 0, dp(8)); visibility = if (logs.isEmpty()) View.GONE else View.VISIBLE
            setOnClickListener { showLogs(logs) }
        }
        val status = TextView(activity).apply { textSize = 13f; setPadding(0, dp(4), 0, 0) }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), dp(4))
            addView(TextView(activity).apply { text = "Your report goes to the person who runs this Thoughts server."; textSize = 13f })
            addView(kinds); addView(description); addView(thumbnail); addView(includePicture); addView(includeLogs); addView(showLogs); addView(status)
        }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("Report a problem")
            .setView(ScrollView(activity).apply { addView(column) })
            .setNegativeButton("Cancel", null).setPositiveButton("Send", null).create()
        dialog.setOnShowListener {
            val send = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            send.setOnClickListener {
                val words = description.text.toString().trim()
                if (words.isEmpty()) {
                    status.text = "Say in a few words what happened."
                    description.requestFocus()
                    return@setOnClickListener
                }
                send.isEnabled = false
                status.text = "Sending…"
                activity.lifecycleScope.launch {
                    val (code, answer) = try {
                        val body = withContext(Dispatchers.Default) {
                            val encoded = if (includePicture.isChecked) picture?.let(::encoded) else null
                            ProblemReports.body(
                                if (idea.isChecked) "idea" else "problem", words, encoded,
                                if (includeLogs.isChecked) logs else emptyList(),
                                ProblemReports.App(BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")",
                                    "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})", "${Build.MANUFACTURER} ${Build.MODEL}"),
                                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.ROOT).format(Date()),
                                place,
                            )
                        }
                        FedoraRepository(activity.applicationContext).serverJson("POST", "/v1/problem-reports", body)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: IllegalArgumentException) {
                        401 to com.google.gson.JsonObject() // Sync is not configured
                    } catch (error: Exception) {
                        Log.w(TAG, "sending the report failed", error)
                        0 to com.google.gson.JsonObject()
                    }
                    if (code == 201) {
                        dialog.dismiss()
                        Toast.makeText(activity, "Thank you. Your report was sent.", Toast.LENGTH_LONG).show()
                    } else {
                        send.isEnabled = true
                        status.text = ProblemReports.failure(code, answer)
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showLogs(logs: List<ProblemReports.Log>) {
        val text = TextView(activity).apply {
            typeface = android.graphics.Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            // The newest part of each, as much as a screen can hold comfortably.
            text = logs.joinToString("\n\n") { "=== ${it.name} ===\n" + it.text.takeLast(60_000) }
        }
        MaterialAlertDialogBuilder(activity).setTitle("Logs in the report")
            .setView(ScrollView(activity).apply { addView(text) })
            .setPositiveButton("Close", null).show()
    }

    private fun encoded(picture: Bitmap): String {
        val bytes = ByteArrayOutputStream().use { out ->
            picture.compress(Bitmap.CompressFormat.PNG, 100, out)
            if (out.size() <= 6 * 1024 * 1024) out.toByteArray()
            else ByteArrayOutputStream().use { jpeg -> picture.compress(Bitmap.CompressFormat.JPEG, 85, jpeg); jpeg.toByteArray() }
        }
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private companion object {
        const val TAG = "ThoughtsProblemReport"
    }
}

/** Where a report from the reader was made: "Reader: notes.pdf · page 4 of 12" (page is 0-based). */
internal fun readerProblemPlace(title: String?, page: Int, pages: Int, htmlView: Boolean): String = buildString {
    append("Reader")
    title?.trim()?.takeIf(String::isNotEmpty)?.let { append(": ").append(it) }
    if (pages > 0 && page in 0 until pages) append(" · page ").append(page + 1).append(" of ").append(pages)
    if (htmlView) append(" · HTML view")
}
