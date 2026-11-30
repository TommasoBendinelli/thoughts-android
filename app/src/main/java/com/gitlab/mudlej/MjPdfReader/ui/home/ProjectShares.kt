// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.home

import com.google.gson.JsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What the Share… dialog of a Project shows and sends (thoughts-server protocol/project-links.md 14, 16):
 * the server's answers read into plain values, and the request a typed name or address makes. A Project is
 * shared with several people at once, one link per person.
 */
internal object ProjectShares {
    data class Share(val linkId: String, val username: String)
    data class Invitation(val id: String, val email: String, val expiresAt: String, val createdAt: String = "")
    /** Someone shared with before (or who joined from an invitation), without this project now: one tap shares. */
    data class Person(val username: String, val email: String?)
    data class Listing(
        val name: String,
        val sharedWithYouBy: String?,
        val shares: List<Share>,
        val invitations: List<Invitation>,
        val spareLibraries: Int,
        val people: List<Person> = emptyList(),
        /** For a Project shared with you: the other people its owner shares it with. */
        val alsoSharedWith: List<String> = emptyList(),
    )

    /** A username shares at once; an email address makes an invitation (14.2). */
    sealed interface Target {
        data class Username(val name: String) : Target
        data class Email(val address: String) : Target
    }

    private val USERNAME = Regex("^[a-z0-9][a-z0-9._-]{2,31}$")
    private val EMAIL = Regex("^[^@\\s<>\"',;:()\\[\\]\\\\]{1,64}@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+$")

    /** The typed text as a target, or null with nothing usable. */
    fun target(typed: String): Target? {
        val text = typed.trim()
        if ('@' in text) return text.takeIf { EMAIL.matches(it) }?.let { Target.Email(it) }
        val name = text.lowercase()
        return name.takeIf { USERNAME.matches(it) }?.let { Target.Username(it) }
    }

    fun request(projectId: String, target: Target): JsonObject = JsonObject().apply {
        addProperty("project_id", projectId)
        when (target) {
            is Target.Username -> addProperty("username", target.name)
            is Target.Email -> addProperty("email", target.address)
        }
    }

    private fun JsonObject.text(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString

    fun listing(answer: JsonObject): Listing = Listing(
        name = answer.text("name").orEmpty(),
        sharedWithYouBy = answer.text("shared_with_you_by"),
        shares = answer.getAsJsonArray("shares")?.mapNotNull { value ->
            val share = value.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            Share(share.text("link_id") ?: return@mapNotNull null, share.text("username").orEmpty())
        }.orEmpty(),
        invitations = answer.getAsJsonArray("invitations")?.mapNotNull { value ->
            val invitation = value.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            Invitation(invitation.text("invitation_id") ?: return@mapNotNull null, invitation.text("email").orEmpty(),
                invitation.text("expires_at").orEmpty(), invitation.text("created_at").orEmpty())
        }.orEmpty(),
        spareLibraries = runCatching { answer.get("spare_libraries").asInt }.getOrDefault(0),
        people = answer.getAsJsonArray("people")?.mapNotNull { value ->
            val person = value.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            Person(person.text("username") ?: return@mapNotNull null, person.text("email"))
        }.orEmpty(),
        alsoSharedWith = answer.getAsJsonArray("also_shared_with")?.mapNotNull { value ->
            value.takeIf { it.isJsonPrimitive }?.asString?.takeIf(String::isNotBlank)
        }.orEmpty(),
    )

    /** The invitation the owner sends themselves (the server sends nothing): to, subject, body and the link (14.2). */
    data class Mail(val to: String, val subject: String, val body: String, val link: String)

    fun mail(answer: JsonObject): Mail? {
        val email = answer.getAsJsonObject("email") ?: return null
        val to = email.text("to") ?: return null
        return Mail(to, email.text("subject").orEmpty(), email.text("body").orEmpty(), answer.text("invite_url").orEmpty())
    }

    /** What a refusal means to the owner, by its error_code. */
    fun refusal(status: Int, answer: JsonObject): String = when (answer.text("error_code")) {
        "project_link_unknown_member" -> "No Thoughts account has this username. To invite someone new, type their email address."
        "project_link_unknown_project" -> "The server does not have this project yet. Tap Sync, then share it."
        // The server names who has it (the same person twice, or a project shared with you).
        "project_link_exists", "invitation_pending" -> answer.text("detail")
            ?: "This project is already shared with this person, or it was shared with you; only its owner can share it."
        "project_link_limit" -> answer.text("detail")
            ?: "This project is shared with as many people as it can be. Stop sharing it with someone first."
        "project_link_collision" -> "That person's Library already has a project or files with the same names, so it cannot get this one."
        "project_link_sandbox_off" -> "The server cannot share this project safely right now (its builds run without the sandbox)."
        "invalid_email" -> "Type a valid email address, e.g. name@example.org."
        "sharing_unavailable" -> "This server cannot share projects between people yet."
        else -> answer.text("detail") ?: "The server answered HTTP $status."
    }

    /** Said under the invitations when no account could be made for an invited person yet. */
    fun noRoomNote(spareLibraries: Int): String? = if (spareLibraries > 0) null else
        "The server has no room prepared for a new account. The invited person can open the link, but can make " +
            "their account only after the server's admin prepares one (create-library.sh spare-N --apply --spare)."

    /**
     * A Project's link to the other person's copy (GET /v1/project-links, protocol/project-links.md 9): live while
     * `seeding` or `active`; once it ended the owner's row is `ended` and the member's `frozen`.
     */
    data class LinkState(
        val linkId: String,
        val projectId: String,
        val role: String,
        val status: String,
        val peer: String,
        val endedAt: String?,
        val endReason: String?,
        val createdAt: String? = null,
        /** The people of every live link of the Project, oldest first (one link per person); empty when none is live. */
        val peers: List<String> = emptyList(),
    ) {
        val live: Boolean get() = status == "seeding" || status == "active"
        val ended: Boolean get() = status == "ended" || status == "frozen"
    }

    private fun instant(text: String?): Instant =
        text?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: Instant.EPOCH

    /** Every link of the answer, live or ended, in the server's order. */
    fun allLinks(answer: JsonObject): List<LinkState> =
        answer.get("links")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { value ->
            val link = value.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            LinkState(
                linkId = link.text("link_id") ?: return@mapNotNull null,
                projectId = link.text("project_id") ?: return@mapNotNull null,
                role = link.text("role").orEmpty(),
                status = link.text("status").orEmpty(),
                peer = link.text("peer_username").orEmpty(),
                endedAt = link.text("ended_at"),
                endReason = link.text("end_reason"),
                createdAt = link.text("created_at"),
            ).takeIf { it.live || it.ended }
        }.orEmpty()

    /**
     * One state per Project id: its newest live link, with the people of every live link in [LinkState.peers]
     * (the owner shares it with several people), else the link that ended last.
     */
    fun linkStates(answer: JsonObject): Map<String, LinkState> = linkStates(allLinks(answer))

    fun linkStates(links: List<LinkState>): Map<String, LinkState> =
        links.groupBy { it.projectId }.mapValues { (_, own) ->
            val live = own.filter { it.live }.sortedBy { instant(it.createdAt) }
            val peers = live.map { it.peer }.filter(String::isNotBlank).distinct()
            (live.lastOrNull() ?: own.maxBy { instant(it.endedAt) }).copy(peers = peers)
        }

    /** "sam", "sam and alex", "sam, alex and kim". */
    fun names(people: List<String>): String = when (people.size) {
        0 -> ""
        1 -> people[0]
        else -> people.dropLast(1).joinToString(", ") + " and " + people.last()
    }

    /** A day as "24 Nov" (with the year when it is not this year's), or null without a readable time. */
    fun shortDate(iso: String?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault(),
                  today: LocalDate = LocalDate.now(zone)): String? {
        val day = iso?.takeIf(String::isNotBlank)?.let { runCatching { Instant.parse(it) }.getOrNull() }
            ?.atZone(zone)?.toLocalDate() ?: return null
        return DateTimeFormatter.ofPattern(if (day.year == today.year) "d MMM" else "d MMM yyyy", locale).format(day)
    }

    /** What a Project's link means to this person (the Mac and Windows apps say the same); null with nothing to say. */
    fun linkSentence(state: LinkState, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault(),
                     today: LocalDate = LocalDate.now(zone)): String? {
        val peer = state.peer
        val owner = state.role == "owner"
        if (state.live) return if (owner) "Shared with ${names(state.peers.ifEmpty { listOf(peer) })}." else "$peer shared this project with you."
        if (!state.ended) return null
        val on = shortDate(state.endedAt, zone, locale, today)?.let { " on $it" }.orEmpty()
        return if (owner) {
            val after = " Changes either of you make now stay on your own side."
            when (state.endReason) {
                "leave" -> "$peer left this project$on.$after"
                // The owner removed the Project: it is no longer in this Library.
                "owner_removed_project" -> null
                else -> "Sharing with $peer ended$on.$after"
            }
        } else {
            val after = " This is your own copy now: your changes stay here and no longer reach $peer."
            when (state.endReason) {
                "revoke" -> "$peer stopped sharing this project$on.$after"
                "leave" -> "You left this project$on.$after"
                "owner_removed_project" -> "$peer removed this project$on.$after"
                else -> "Sharing with $peer ended$on.$after"
            }
        }
    }

    /**
     * The sentence at the top of the Share… dialog when nothing is shared now and the Project's link ended; the owner
     * learns that one tap on the same person shares again, with what both changed meanwhile.
     */
    fun endedNote(state: LinkState?, listing: Listing, zone: ZoneId = ZoneId.systemDefault(),
                  locale: Locale = Locale.getDefault(), today: LocalDate = LocalDate.now(zone)): String? {
        if (state == null || !state.ended || listing.shares.isNotEmpty()) return null
        val sentence = linkSentence(state, zone, locale, today) ?: return null
        val again = state.role == "owner" && listing.people.any { it.username == state.peer }
        return if (!again) sentence
            else "$sentence\nTap ${state.peer} below to share again: what either of you changed since then comes over."
    }

    /** The line above the people of the Share… dialog; null when only [endedNote] has something to say. */
    fun header(listing: Listing, endedNoteShown: Boolean): String? = when {
        listing.shares.isNotEmpty() -> "Shared with:"
        listing.invitations.size == 1 -> "Not shared yet. Invitation waiting:"
        listing.invitations.isNotEmpty() -> "Not shared yet. ${listing.invitations.size} invitations waiting:"
        endedNoteShown -> null
        else -> "Only you have this project."
    }

    /** An invitation's row: nobody has the Project from it yet, and an address that has an account is better shared with by name. */
    fun invitationLabel(invitation: Invitation, people: List<Person>, zone: ZoneId = ZoneId.systemDefault(),
                        locale: Locale = Locale.getDefault(), today: LocalDate = LocalDate.now(zone)): String {
        val date = shortDate(invitation.createdAt, zone, locale, today)?.let { " $it" }.orEmpty()
        val address = invitation.email.trim()
        val account = people.firstOrNull { it.email?.trim()?.equals(address, ignoreCase = true) == true }
        return "${invitation.email} · invited$date, not accepted yet" +
            account?.let { " · already has the account ${it.username}: share with it instead" }.orEmpty()
    }

    /** What a notice of [state]'s ending is remembered by: the link and when it ended (a link shared again can end again). */
    fun noticeKey(state: LinkState): String = "${state.linkId}@${state.endedAt.orEmpty()}"

    /**
     * The links whose ending may be told about: each Project's shown state, and any other link (a Project shared with
     * several people has one per person, and one may end while the others stay) that ended within the last week.
     */
    fun noticeCandidates(links: List<LinkState>, states: Map<String, LinkState>, now: Instant = Instant.now()): List<LinkState> {
        val week = now.minusSeconds(7L * 24 * 3600)
        val shown = states.values.map { it.linkId }.toSet()
        return states.values.toList() + links.filter { it.linkId !in shown && it.ended && instant(it.endedAt).isAfter(week) }
    }

    /**
     * The ended links to tell about once, oldest first: a member's copy that froze, and the owner's links the member
     * left (the owner who stopped sharing knows it already).
     */
    fun notices(states: Collection<LinkState>, shown: Set<String>): List<LinkState> = states.filter { state ->
        val told = state.role == "member" && state.status == "frozen" ||
            state.role == "owner" && state.status == "ended" && state.endReason == "leave"
        told && noticeKey(state) !in shown
    }.sortedBy { instant(it.endedAt) }
}
