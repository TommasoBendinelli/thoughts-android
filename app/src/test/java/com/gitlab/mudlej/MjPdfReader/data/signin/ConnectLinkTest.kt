// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.signin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectLinkTest {
    @Test fun aLinkWithAnInviteFillsInServerUsernameAndInvite() {
        assertEquals(
            ConnectLink("https://thoughts.example.org", "alex", "aW52aXRl-Y29kZQ_x"),
            ConnectLink.parse("thoughts://connect?server=https%3A%2F%2Fthoughts.example.org&username=alex&invite=aW52aXRl-Y29kZQ_x"),
        )
    }

    @Test fun aLinkWithoutAnInviteAsksForThePassword() {
        assertEquals(
            ConnectLink("https://thoughts.example.org", "alex", null),
            ConnectLink.parse("thoughts://connect?server=https://thoughts.example.org/&username=alex"),
        )
        assertEquals(
            ConnectLink("https://thoughts.example.org:8443", "", null),
            ConnectLink.parse("THOUGHTS://Connect/?server=https%3A%2F%2Fthoughts.example.org%3A8443"),
        )
    }

    @Test fun otherSchemesAndHostsAreRefused() {
        val query = "?server=https%3A%2F%2Fthoughts.example.org&username=alex"
        assertNull(ConnectLink.parse("https://connect$query"))
        assertNull(ConnectLink.parse("http://thoughts.example.org/app/connect.html$query"))
        assertNull(ConnectLink.parse("thoughts://open$query"))
        assertNull(ConnectLink.parse("thoughts://connect.example.org$query"))
        assertNull(ConnectLink.parse("thoughts://alex@connect$query"))
        assertNull(ConnectLink.parse("thoughts://connect:80$query"))
        assertNull(ConnectLink.parse("thoughts://connect/document/x$query"))
        assertNull(ConnectLink.parse("thoughts:connect$query"))
        assertNull(ConnectLink.parse("thoughts://connect"))
        assertNull(ConnectLink.parse(""))
        assertNull(ConnectLink.parse(null))
    }

    @Test fun theServerMustBeAnHttpsAddress() {
        assertNull(ConnectLink.parse("thoughts://connect?username=alex"))
        assertNull(ConnectLink.parse("thoughts://connect?server=&username=alex"))
        assertNull(ConnectLink.parse("thoughts://connect?server=http%3A%2F%2Fthoughts.example.org&username=alex"))
        assertNull(ConnectLink.parse("thoughts://connect?server=thoughts.example.org&username=alex"))
        assertNull(ConnectLink.parse("thoughts://connect?server=javascript%3Aalert(1)&username=alex"))
        assertNull(ConnectLink.parse("thoughts://connect?server=https%3A%2F%2Fthoughts.example.org%3Fx%3D1&username=alex"))
    }

    @Test fun aRepeatedFieldIsRefused() {
        assertNull(ConnectLink.parse(
            "thoughts://connect?server=https%3A%2F%2Fthoughts.example.org&server=https%3A%2F%2Fother.example.org&username=alex"))
        assertNull(ConnectLink.parse(
            "thoughts://connect?server=https%3A%2F%2Fthoughts.example.org&username=alex&username=sam"))
    }

    @Test fun oddFieldsAreRefused() {
        val server = "server=https%3A%2F%2Fthoughts.example.org"
        assertNull(ConnectLink.parse("thoughts://connect?$server&username=al%20ex"))
        assertNull(ConnectLink.parse("thoughts://connect?$server&username=alex%0A"))
        assertNull(ConnectLink.parse("thoughts://connect?$server&username=${"a".repeat(65)}"))
        assertNull(ConnectLink.parse("thoughts://connect?$server&username=alex&invite=a%20b"))
        assertNull(ConnectLink.parse("thoughts://connect?$server&username=alex&invite=${"a".repeat(513)}"))
        // An invite is for one login: without a username it cannot be used.
        assertNull(ConnectLink.parse("thoughts://connect?$server&invite=code"))
        assertNull(ConnectLink.parse("thoughts://connect?$server&username=alex&invite=%ZZ"))
    }

    @Test fun unknownFieldsAndAnEmptyInviteAreIgnored() {
        assertEquals(
            ConnectLink("https://thoughts.example.org", "alex", null),
            ConnectLink.parse("thoughts://connect?server=https%3A%2F%2Fthoughts.example.org&username=alex&invite=&lang=en"),
        )
    }
}
