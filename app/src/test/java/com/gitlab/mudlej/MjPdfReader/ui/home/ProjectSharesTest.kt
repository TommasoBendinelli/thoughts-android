// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.home

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** Share… of a Project (thoughts-server protocol/project-links.md 14, 16). */
class ProjectSharesTest {
    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    @Test
    fun aUsernameSharesAndAnEmailAddressInvites() {
        assertEquals(ProjectShares.Target.Username("robin"), ProjectShares.target("  Robin "))
        assertEquals(ProjectShares.Target.Email("jordan@example.org"), ProjectShares.target("jordan@example.org"))
        assertNull(ProjectShares.target("ab"))
        assertNull(ProjectShares.target("jordan@"))
        assertNull(ProjectShares.target("two words"))
        val request = ProjectShares.request("new:1", ProjectShares.Target.Email("jordan@example.org"))
        assertEquals("""{"project_id":"new:1","email":"jordan@example.org"}""", request.toString())
        assertEquals("""{"project_id":"new:1","username":"robin"}""",
            ProjectShares.request("new:1", ProjectShares.Target.Username("robin")).toString())
    }

    @Test
    fun theListingReadsSharesInvitationsAndTheOwnerOfAReplica() {
        val listing = ProjectShares.listing(json("""{"project_id":"new:1","name":"Course notes","shared_with_you_by":null,
            "shares":[{"link_id":"l1","username":"robin","status":"active"}],
            "invitations":[{"invitation_id":"i1","email":"jordan@example.org","created_at":"2026-11-24T10:00:00Z","expires_at":"2026-12-08T10:00:00Z"}],
            "spare_libraries":0}"""))
        assertEquals("Course notes", listing.name)
        assertNull(listing.sharedWithYouBy)
        assertEquals(listOf(ProjectShares.Share("l1", "robin")), listing.shares)
        assertEquals(listOf(ProjectShares.Invitation("i1", "jordan@example.org", "2026-12-08T10:00:00Z", "2026-11-24T10:00:00Z")),
            listing.invitations)
        assertTrue(ProjectShares.noRoomNote(listing.spareLibraries)!!.contains("--spare"))
        assertNull(ProjectShares.noRoomNote(2))
        assertEquals("taylor", ProjectShares.listing(json("""{"name":"Course notes","shared_with_you_by":"taylor"}""")).sharedWithYouBy)
        assertEquals(emptyList<ProjectShares.Person>(), listing.people)
    }

    @Test
    fun peopleSharedWithBeforeAreOfferedForOneTap() {
        val listing = ProjectShares.listing(json("""{"name":"Notes","shares":[],"invitations":[],
            "people":[{"username":"sam","email":"sam@example.org"},{"username":"alex","email":null},{"email":"x@example.org"}]}"""))
        assertEquals(listOf(ProjectShares.Person("sam", "sam@example.org"), ProjectShares.Person("alex", null)), listing.people)
    }

    @Test
    fun anInvitationIsSentFromTheOwnersEmailAppAndRefusalsAreSaidPlainly() {
        val mail = ProjectShares.mail(json("""{"state":"invited","invite_url":"https://x/app/join.html#abc","email":{"to":"jordan@example.org",
            "subject":"taylor shared “Course notes” with you on Thoughts","body":"Open https://x/app/join.html#abc"}}"""))!!
        assertEquals("jordan@example.org", mail.to)
        assertEquals("https://x/app/join.html#abc", mail.link)
        assertTrue(mail.body.contains("join.html#"))
        assertTrue(ProjectShares.refusal(404, json("""{"error_code":"project_link_unknown_member"}""")).contains("email address"))
        assertTrue(ProjectShares.refusal(404, json("""{"error_code":"project_link_unknown_project"}""")).contains("Sync"))
        assertEquals("Odd.", ProjectShares.refusal(500, json("""{"detail":"Odd."}""")))
        assertEquals("This Project is already shared with jordan.",
            ProjectShares.refusal(409, json("""{"error_code":"project_link_exists","detail":"This Project is already shared with jordan."}""")))
        assertTrue(ProjectShares.refusal(409, json("""{"error_code":"invitation_pending"}""")).contains("already shared"))
        assertEquals("The server answered HTTP 502.", ProjectShares.refusal(502, json("{}")))
    }

    private val zone = ZoneId.of("Europe/Zurich")
    private val today = LocalDate.of(2026, 11, 26)
    private fun sentence(state: ProjectShares.LinkState) = ProjectShares.linkSentence(state, zone, Locale.ENGLISH, today)
    private fun link(role: String, status: String, reason: String? = null, ended: String? = "2026-11-24T16:30:00.123456Z") =
        ProjectShares.LinkState("l1", "p1", role, status, "robin", if (status == "ended" || status == "frozen") ended else null, reason)

    @Test
    fun aLiveLinkWinsElseTheLinkThatEndedLast() {
        val states = ProjectShares.linkStates(json("""{"schema_version":1,"links":[
            {"link_id":"a","project_id":"p1","role":"owner","status":"ended","peer_username":"sam",
             "created_at":"2026-11-01T10:00:00Z","ended_at":"2026-11-20T10:00:00Z","end_reason":"revoke"},
            {"link_id":"b","project_id":"p1","role":"owner","status":"active","peer_username":"alex",
             "created_at":"2026-11-02T10:00:00Z","ended_at":null,"end_reason":null},
            {"link_id":"c","project_id":"p1","role":"owner","status":"seeding","peer_username":"kim",
             "created_at":"2026-11-03T10:00:00.5Z","ended_at":null,"end_reason":null},
            {"link_id":"d","project_id":"p2","role":"owner","status":"ended","peer_username":"sam",
             "created_at":"2026-11-01T10:00:00Z","ended_at":"2026-11-10T10:00:00Z","end_reason":"revoke"},
            {"link_id":"e","project_id":"p2","role":"owner","status":"ended","peer_username":"robin",
             "created_at":"2026-11-02T10:00:00Z","ended_at":"2026-11-24T10:00:00.25Z","end_reason":"leave"},
            {"link_id":"f","project_id":"p3","role":"member","status":"frozen","peer_username":"taylor",
             "created_at":"2026-11-02T10:00:00Z","ended_at":"2026-11-24T10:00:00Z","end_reason":"revoke"},
            {"link_id":"g","project_id":"p4","role":"owner","status":"unknown","peer_username":"x"},
            {"project_id":"p5","role":"owner","status":"active"}]}"""))
        assertEquals(setOf("p1", "p2", "p3"), states.keys)
        assertEquals("c", states.getValue("p1").linkId)
        assertTrue(states.getValue("p1").live)
        assertEquals(ProjectShares.LinkState("e", "p2", "owner", "ended", "robin", "2026-11-24T10:00:00.25Z", "leave",
            "2026-11-02T10:00:00Z"), states.getValue("p2"))
        assertEquals("member", states.getValue("p3").role)
        // An older server has no list: nothing new.
        assertEquals(emptyMap<String, ProjectShares.LinkState>(), ProjectShares.linkStates(json("""{"detail":"Not Found"}""")))
    }

    @Test
    fun eachStateSaysWhatItMeans() {
        val ownSide = " Changes either of you make now stay on your own side."
        val ownCopy = " This is your own copy now: your changes stay here and no longer reach robin."
        assertEquals("Sharing with robin ended on 24 Nov.$ownSide", sentence(link("owner", "ended", "revoke")))
        assertEquals("robin left this project on 24 Nov.$ownSide", sentence(link("owner", "ended", "leave")))
        assertEquals("robin stopped sharing this project on 24 Nov.$ownCopy", sentence(link("member", "frozen", "revoke")))
        assertEquals("You left this project on 24 Nov.$ownCopy", sentence(link("member", "frozen", "leave")))
        assertEquals("robin removed this project on 24 Nov.$ownCopy", sentence(link("member", "frozen", "owner_removed_project")))
        assertEquals("Shared with robin.", sentence(link("owner", "active")))
        assertEquals("robin shared this project with you.", sentence(link("member", "seeding")))
        // The owner who removed the Project no longer has it; a day nobody can read is left out.
        assertNull(sentence(link("owner", "ended", "owner_removed_project")))
        assertEquals("Sharing with robin ended.$ownSide", sentence(link("owner", "ended", "revoke", ended = null)))
        assertEquals("Sharing with robin ended on 24 Nov 2025.$ownSide",
            sentence(link("owner", "ended", "revoke", ended = "2025-11-24T10:00:00Z")))
        // The local day: late on 24 Nov in UTC is 25 Nov in Zurich.
        assertEquals("25 Nov", ProjectShares.shortDate("2026-11-24T23:30:00Z", zone, Locale.ENGLISH, today))
    }

    @Test
    fun theShareDialogSaysThatAnEndedShareEndedAndThatAnInvitationIsNoShare() {
        val people = listOf(ProjectShares.Person("robin", "Robin@Example.org"))
        val invitation = ProjectShares.Invitation("i1", "robin@example.org", "2026-12-08T10:00:00Z", "2026-11-24T11:00:00Z")
        val waiting = ProjectShares.Listing("Course notes", null, emptyList(), listOf(invitation), 1, people)
        val ended = link("owner", "ended", "revoke")
        val note = ProjectShares.endedNote(ended, waiting, zone, Locale.ENGLISH, today)!!
        assertEquals("Sharing with robin ended on 24 Nov. Changes either of you make now stay on your own side.\n" +
            "Tap robin below to share again: what either of you changed since then comes over.", note)
        assertEquals("Not shared yet. Invitation waiting:", ProjectShares.header(waiting, endedNoteShown = true))
        assertEquals("robin@example.org · invited 24 Nov, not accepted yet · already has the account robin: share with it instead",
            ProjectShares.invitationLabel(invitation, people, zone, Locale.ENGLISH, today))
        assertEquals("jordan@example.org · invited 24 Nov, not accepted yet",
            ProjectShares.invitationLabel(invitation.copy(email = "jordan@example.org"), people, zone, Locale.ENGLISH, today))

        val alone = waiting.copy(invitations = emptyList(), people = emptyList())
        // Nobody to tap: the sentence alone, and no "Only you have this project." beside it.
        assertEquals(sentence(ended), ProjectShares.endedNote(ended, alone, zone, Locale.ENGLISH, today))
        assertNull(ProjectShares.header(alone, endedNoteShown = true))
        assertEquals("Only you have this project.", ProjectShares.header(alone, endedNoteShown = false))
        // The member's copy: no tap hint, even when the owner is among the people.
        val frozen = link("member", "frozen", "revoke")
        assertEquals(sentence(frozen), ProjectShares.endedNote(frozen, waiting, zone, Locale.ENGLISH, today))

        // Shared again, or still live: nothing above "Shared with:".
        val shared = waiting.copy(shares = listOf(ProjectShares.Share("l1", "robin")))
        assertNull(ProjectShares.endedNote(ended, shared, zone, Locale.ENGLISH, today))
        assertNull(ProjectShares.endedNote(link("owner", "active"), alone, zone, Locale.ENGLISH, today))
        assertNull(ProjectShares.endedNote(null, alone, zone, Locale.ENGLISH, today))
        assertEquals("Shared with:", ProjectShares.header(shared, endedNoteShown = false))
    }

    @Test
    fun aMemberIsToldOnceThatTheCopyFrozeAndAnOwnerThatTheMemberLeft() {
        val frozen = link("member", "frozen", "revoke").copy(linkId = "m", endedAt = "2026-11-24T10:00:00Z")
        val left = link("owner", "ended", "leave").copy(linkId = "o", endedAt = "2026-11-20T10:00:00Z")
        val revoked = link("owner", "ended", "revoke").copy(linkId = "r")
        val live = link("member", "active").copy(linkId = "a")
        assertEquals(listOf(left, frozen), ProjectShares.notices(listOf(frozen, left, revoked, live), emptySet()))
        assertEquals(listOf(left), ProjectShares.notices(listOf(frozen, left), setOf(ProjectShares.noticeKey(frozen))))
        // Shared again and ended again: told again.
        assertEquals(listOf(frozen), ProjectShares.notices(listOf(frozen),
            setOf(ProjectShares.noticeKey(frozen.copy(endedAt = "2026-11-01T10:00:00Z")))))
    }

    @Test
    fun aProjectIsSharedWithSeveralPeopleAtOnce() {
        val answer = json("""{"schema_version":1,"links":[
            {"link_id":"a","project_id":"p1","role":"owner","status":"active","peer_username":"alex",
             "created_at":"2026-11-25T10:00:00Z","ended_at":null,"end_reason":null},
            {"link_id":"k","project_id":"p1","role":"owner","status":"ended","peer_username":"kim",
             "created_at":"2026-11-23T10:00:00Z","ended_at":"2026-11-28T10:00:00Z","end_reason":"leave"},
            {"link_id":"s","project_id":"p1","role":"owner","status":"active","peer_username":"sam",
             "created_at":"2026-11-24T10:00:00Z","ended_at":null,"end_reason":null}]}""")
        assertEquals(3, ProjectShares.allLinks(answer).size)
        val state = ProjectShares.linkStates(answer).getValue("p1")
        // The newest live link, and everyone live, oldest first: the Library says all of them.
        assertEquals("a", state.linkId)
        assertEquals(listOf("sam", "alex"), state.peers)
        assertEquals("Shared with sam and alex.", sentence(state))
        assertEquals("Shared with sam, alex and kim.", sentence(state.copy(peers = listOf("sam", "alex", "kim"))))
        // kim left while the others stay: told once, within a week of it.
        val links = ProjectShares.allLinks(answer)
        val now = java.time.Instant.parse("2026-11-29T10:00:00Z")
        val candidates = ProjectShares.noticeCandidates(links, ProjectShares.linkStates(answer), now)
        assertEquals(listOf("k"), ProjectShares.notices(candidates, emptySet()).map { it.linkId })
        assertEquals(emptyList<String>(), ProjectShares.notices(
            ProjectShares.noticeCandidates(links, ProjectShares.linkStates(answer), now.plusSeconds(30L * 24 * 3600)), emptySet()).map { it.linkId })
        // The dialog: two people, two invitations; a member sees who else has it; the limit is said plainly.
        val listing = ProjectShares.listing(json("""{"name":"Team","shared_with_you_by":null,
            "shares":[{"link_id":"s","username":"sam"},{"link_id":"a","username":"alex"}],
            "invitations":[{"invitation_id":"i1","email":"a@example.org"},{"invitation_id":"i2","email":"b@example.org"}],
            "spare_libraries":1000,"people":[{"username":"kim","email":null}],"also_shared_with":[]}"""))
        assertEquals(listOf("sam", "alex"), listing.shares.map { it.username })
        assertEquals("Shared with:", ProjectShares.header(listing, endedNoteShown = false))
        assertEquals("Not shared yet. 2 invitations waiting:",
            ProjectShares.header(listing.copy(shares = emptyList()), endedNoteShown = false))
        val member = ProjectShares.listing(json("""{"name":"Team","shared_with_you_by":"robin","shares":[],
            "invitations":[],"spare_libraries":0,"people":[],"also_shared_with":["alex","kim"]}"""))
        assertEquals(listOf("alex", "kim"), member.alsoSharedWith)
        assertEquals("alex and kim", ProjectShares.names(member.alsoSharedWith))
        assertEquals("This project is shared with as many people as it can be. Stop sharing it with someone first.",
            ProjectShares.refusal(409, json("""{"error_code":"project_link_limit"}""")))
        assertEquals("The Project is already shared with sam",
            ProjectShares.refusal(409, json("""{"error_code":"project_link_exists","detail":"The Project is already shared with sam"}""")))
    }
}
