// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.annotation

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

/** The server-set `shared_author` of a copy from a shared Project (project-links.md §15.4). */
class SharedAuthorTest {
    private fun record(json: String) = JsonParser.parseString(json).asJsonObject

    @Test fun aCopyFromTheOtherPersonShowsTheirUsernameInPlaceOfTheAuthor() {
        val copy = record("""{"author":"Laptop account","shared_author":{"username":"alex"}}""")
        assertEquals("alex", sharedAuthorUsername(copy))
        assertEquals("alex", commentDisplayAuthor(copy))
        // Spaces around the username are not shown.
        assertEquals("alex", commentDisplayAuthor(record("""{"author":"x","shared_author":{"username":"  alex "}}""")))
    }

    @Test fun ownCommentsAndBrokenFieldsKeepTheAuthor() {
        listOf(
            """{"author":"Me"}""",
            """{"author":"Me","shared_author":null}""",
            """{"author":"Me","shared_author":"alex"}""",
            """{"author":"Me","shared_author":{}}""",
            """{"author":"Me","shared_author":{"username":""}}""",
            """{"author":"Me","shared_author":{"username":"   "}}""",
            """{"author":"Me","shared_author":{"username":42}}""",
            """{"author":"Me","shared_author":{"username":{"name":"alex"}}}""",
        ).forEach { json ->
            assertEquals(json, "", sharedAuthorUsername(record(json)))
            assertEquals(json, "Me", commentDisplayAuthor(record(json)))
        }
        assertEquals("", sharedAuthorUsername(null))
        assertEquals("", commentDisplayAuthor(record("""{}""")))
        assertEquals("", commentDisplayAuthor(record("""{"author":null}""")))
    }
}
