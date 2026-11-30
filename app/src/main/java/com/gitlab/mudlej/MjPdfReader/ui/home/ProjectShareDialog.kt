// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.home

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/**
 * Share… in a Project's menu (thoughts-server protocol/project-links.md 14, 16): everyone who has the Project,
 * each with Stop sharing, and sharing with one more username or inviting an email address (a Project is shared
 * with several people at once). An invitation goes out from the owner's own email app; the server sends no email.
 *
 * [request] is FedoraRepository.serverJson: (method, path, body) to (HTTP status, answer). [onLinks] gets the
 * Library's links (GET /v1/project-links, every one) each time the dialog reads them, so the Library shows the same.
 */
internal class ProjectShareDialog(
    private val context: Context,
    private val scope: CoroutineScope,
    private val project: JsonObject,
    private val onLinks: (List<ProjectShares.LinkState>) -> Unit = {},
    private val request: suspend (String, String, JsonObject?) -> Pair<Int, JsonObject>,
) {
    private val projectId = project.get("id")?.asString.orEmpty()
    private val name = project.get("name")?.asString.orEmpty()
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    // That the Project's share ended, and what that means; shown while nothing is shared.
    private val ended = TextView(context).apply { visibility = android.view.View.GONE; setPadding(0, 0, 0, dp(12)) }
    private val status = TextView(context).apply { text = "Loading…"; setPadding(0, 0, 0, dp(8)) }
    private val people = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val note = TextView(context).apply { textSize = 13f; visibility = android.view.View.GONE; setPadding(0, dp(4), 0, dp(8)) }
    // The people shared with before: one tap shares with them (no name to remember).
    private val known = com.google.android.material.chip.ChipGroup(context).apply { visibility = android.view.View.GONE; setPadding(0, 0, 0, dp(8)) }
    private val input = EditText(context).apply {
        setSingleLine(); hint = "Username or email address"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
    }
    private val help = TextView(context).apply {
        textSize = 13f
        text = "Someone with a Thoughts account: type their username. Anyone else: type their email address, and " +
            "your email app opens with an invitation to send."
        setPadding(0, dp(4), 0, 0)
    }
    private lateinit var dialog: AlertDialog

    fun show() {
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(12), dp(24), dp(4))
            addView(ended); addView(status); addView(people); addView(note); addView(known); addView(input); addView(help)
        }
        dialog = MaterialAlertDialogBuilder(context).setTitle("Share $name").setView(column)
            .setNegativeButton("Close", null).setPositiveButton("Share", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { share() } }
        dialog.show()
        load()
    }

    private fun path(id: String) = Uri.encode(id)

    private fun load() {
        scope.launch {
            val links = async { links() }
            val (code, answer) = try {
                request("GET", "/v1/project-shares?project_id=" + path(projectId), null)
            } catch (error: CancellationException) { throw error } catch (error: Exception) {
                links.cancel()
                say("The server could not be reached: ${error.message ?: error.javaClass.simpleName}")
                return@launch
            }
            if (code !in 200..299) {
                links.cancel()
                say(ProjectShares.refusal(code, answer))
                setSharing(false)
                return@launch
            }
            render(ProjectShares.listing(answer), links.await()?.get(projectId))
        }
    }

    private fun say(text: String) {
        ended.visibility = android.view.View.GONE
        status.text = text
        status.visibility = android.view.View.VISIBLE
    }

    /** The Library's links by Project; null when the server does not list them (an older server) or cannot be reached. */
    private suspend fun links(): Map<String, ProjectShares.LinkState>? = try {
        val (code, answer) = request("GET", "/v1/project-links", null)
        if (code in 200..299) ProjectShares.allLinks(answer).also(onLinks).let(ProjectShares::linkStates) else null
    } catch (error: CancellationException) { throw error } catch (error: Exception) { null }

    private fun setSharing(enabled: Boolean) {
        input.isEnabled = enabled
        if (::dialog.isInitialized) dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = enabled
    }

    private fun render(listing: ProjectShares.Listing, link: ProjectShares.LinkState?) {
        people.removeAllViews()
        listing.sharedWithYouBy?.let { owner ->
            val others = listing.alsoSharedWith.takeIf { it.isNotEmpty() }?.let { "\n\nAlso shared with ${ProjectShares.names(it)}." }
            say("$owner shared this project with you. Only $owner can share it with others." + others.orEmpty())
            setSharing(false)
            return
        }
        setSharing(true)
        // A share that ended reads as one: a waiting invitation is not a share (26 Nov: it looked like one).
        val endedNote = ProjectShares.endedNote(link, listing)
        ended.text = endedNote.orEmpty()
        ended.visibility = if (endedNote == null) android.view.View.GONE else android.view.View.VISIBLE
        val header = ProjectShares.header(listing, endedNoteShown = endedNote != null)
        status.text = header.orEmpty()
        status.visibility = if (header == null) android.view.View.GONE else android.view.View.VISIBLE
        // Shared or invited already: the field adds one more person (several people share one Project).
        input.hint = if (listing.shares.isEmpty() && listing.invitations.isEmpty()) "Username or email address"
            else "Add someone else: username or email address"
        listing.shares.forEach { share ->
            people.addView(row(share.username, "Stop sharing", { confirmStop(share) }))
        }
        listing.invitations.forEach { invitation ->
            // The link of an invitation is shown once; Send again makes a new one for the same address.
            people.addView(row(ProjectShares.invitationLabel(invitation, listing.people), "Send again",
                { invite(invitation.email) }, "Withdraw") { withdraw(invitation) })
        }
        known.removeAllViews()
        listing.people.forEach { person ->
            known.addView(com.google.android.material.chip.Chip(context).apply {
                text = "Share with ${person.username}"
                contentDescription = "Share with ${person.username}" + (person.email?.let { " ($it)" } ?: "")
                setOnClickListener { shareWith(person.username) }
            })
        }
        known.visibility = if (listing.people.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        val room = if (listing.invitations.isNotEmpty()) ProjectShares.noRoomNote(listing.spareLibraries) else null
        note.text = room.orEmpty()
        note.visibility = if (room == null) android.view.View.GONE else android.view.View.VISIBLE
    }

    private fun row(label: String, action: String, onClick: () -> Unit, second: String? = null, onSecond: (() -> Unit)? = null) =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply { text = label; textSize = 16f },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(MaterialButton(context, null, android.R.attr.borderlessButtonStyle).apply {
                text = action; isAllCaps = false; setOnClickListener { onClick() }
            })
            if (second != null && onSecond != null) addView(MaterialButton(context, null, android.R.attr.borderlessButtonStyle).apply {
                text = second; isAllCaps = false; setOnClickListener { onSecond() }
            })
        }

    private fun invite(email: String) {
        setSharing(false)
        scope.launch {
            try {
                val (code, answer) = request("POST", "/v1/project-shares",
                    ProjectShares.request(projectId, ProjectShares.Target.Email(email)))
                if (code !in 200..299) {
                    Toast.makeText(context, ProjectShares.refusal(code, answer), Toast.LENGTH_LONG).show()
                    return@launch
                }
                ProjectShares.mail(answer)?.let(::chooseHowToSend)
                load()
            } catch (error: CancellationException) { throw error } catch (error: Exception) {
                Toast.makeText(context, "The server could not be reached: ${error.message ?: error.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            } finally {
                setSharing(true)
            }
        }
    }

    private fun shareWith(username: String) {
        setSharing(false)
        scope.launch {
            try {
                val (code, answer) = request("POST", "/v1/project-shares",
                    ProjectShares.request(projectId, ProjectShares.Target.Username(username)))
                if (code !in 200..299) {
                    Toast.makeText(context, ProjectShares.refusal(code, answer), Toast.LENGTH_LONG).show()
                    return@launch
                }
                Toast.makeText(context, "Shared with $username. They get it with their next Sync.", Toast.LENGTH_LONG).show()
                load()
            } catch (error: CancellationException) { throw error } catch (error: Exception) {
                Toast.makeText(context, "The server could not be reached: ${error.message ?: error.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            } finally {
                setSharing(true)
            }
        }
    }

    private fun share() {
        val target = ProjectShares.target(input.text.toString())
        if (target == null) {
            input.error = "Type a username (3 to 32 letters, digits, '.', '_' or '-') or an email address"
            return
        }
        setSharing(false)
        scope.launch {
            try {
                val (code, answer) = request("POST", "/v1/project-shares", ProjectShares.request(projectId, target))
                if (code !in 200..299) {
                    input.error = ProjectShares.refusal(code, answer)
                    return@launch
                }
                input.setText("")
                when (target) {
                    is ProjectShares.Target.Username ->
                        Toast.makeText(context, "Shared with ${target.name}. They get it with their next Sync.", Toast.LENGTH_LONG).show()
                    is ProjectShares.Target.Email -> ProjectShares.mail(answer)?.let(::chooseHowToSend)
                }
                load()
            } catch (error: CancellationException) { throw error } catch (error: Exception) {
                input.error = "The server could not be reached: ${error.message ?: error.javaClass.simpleName}"
            } finally {
                setSharing(true)
            }
        }
    }

    /**
     * The server sends no email: the owner sends the invitation, by email, any app (WhatsApp, Messages…), or a
     * copied link. Until it is sent nobody receives anything, which the dialog says.
     */
    private fun chooseHowToSend(mail: ProjectShares.Mail) {
        val choices = arrayOf("Email", "Share link… (WhatsApp, Messages…)", "Copy link")
        MaterialAlertDialogBuilder(context)
            .setTitle("Send the invitation to ${mail.to}")
            .setItems(choices) { _, which ->
                when (which) {
                    0 -> sendInvitation(mail)
                    1 -> shareInvitation(mail)
                    else -> copyLink(mail)
                }
            }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun shareInvitation(mail: ProjectShares.Mail) {
        val text = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, mail.subject)
            putExtra(Intent.EXTRA_TEXT, mail.body)
        }
        context.startActivity(Intent.createChooser(text, "Send the invitation to ${mail.to}"))
    }

    private fun copyLink(mail: ProjectShares.Mail) {
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Thoughts invitation", mail.link.ifEmpty { mail.body }))
        Toast.makeText(context, "Invitation link copied. Paste it to ${mail.to}; it works once.", Toast.LENGTH_LONG).show()
    }

    /** Opens the owner's email app with the invitation; without one, the share sheet. */
    private fun sendInvitation(mail: ProjectShares.Mail) {
        val email = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
            putExtra(Intent.EXTRA_EMAIL, arrayOf(mail.to))
            putExtra(Intent.EXTRA_SUBJECT, mail.subject)
            putExtra(Intent.EXTRA_TEXT, mail.body)
        }
        try {
            context.startActivity(email)
        } catch (_: ActivityNotFoundException) {
            val text = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, mail.subject)
                putExtra(Intent.EXTRA_TEXT, mail.body)
            }
            context.startActivity(Intent.createChooser(text, "Send the invitation to ${mail.to}"))
        }
    }

    private fun confirmStop(share: ProjectShares.Share) {
        MaterialAlertDialogBuilder(context).setTitle("Stop sharing with ${share.username}?")
            .setMessage("${share.username} keeps a copy of $name, but it no longer changes with yours, and their changes no longer reach you.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Stop sharing") { _, _ -> act("DELETE", "/v1/project-shares/" + path(share.linkId)) }
            .show()
    }

    private fun withdraw(invitation: ProjectShares.Invitation) =
        act("DELETE", "/v1/project-invitations/" + path(invitation.id))

    private fun act(method: String, path: String) {
        scope.launch {
            try {
                val (code, answer) = request(method, path, null)
                if (code !in 200..299) Toast.makeText(context, ProjectShares.refusal(code, answer), Toast.LENGTH_LONG).show()
            } catch (error: CancellationException) { throw error } catch (error: Exception) {
                Toast.makeText(context, "The server could not be reached: ${error.message ?: error.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            }
            load()
        }
    }
}
