// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.problemreport

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProblemReportsTest {
    @Test fun aLargeScreenIsScaledToTheLongestSide() {
        assertEquals(2560 to 1280, ProblemReports.scaledSize(5120, 2560))
        assertEquals(1080 to 2400, ProblemReports.scaledSize(1080, 2400))
        assertEquals(1152 to 2560, ProblemReports.scaledSize(1440, 3200))
    }

    @Test fun logsKeepTheirNewestLinesWithinTheLimit() {
        val lines = (0 until 200).joinToString("") { "line $it\n" }
        val kept = ProblemReports.fitted(listOf(
            ProblemReports.Log("big", "x".repeat(900)),
            ProblemReports.Log("lines", lines),
            ProblemReports.Log("empty", ""),
            ProblemReports.Log("after", "never"),
        ), limit = 1000)
        assertEquals(listOf("big", "lines"), kept.map { it.name })
        assertTrue(kept[1].text.endsWith("line 199\n"))
        assertTrue(kept[1].text.startsWith("line "))
        assertTrue(kept.sumOf { it.text.toByteArray().size } <= 1000)
    }

    @Test fun theBodyNamesTheAppAndLeavesOutWhatWasUnticked() {
        val app = ProblemReports.App("3.0.2127", "Android 16", "Pixel 9")
        val full = ProblemReports.body("problem", "  Sync never ends.\n", "iVBORw0KGgo=",
            listOf(ProblemReports.Log("logcat", "E x\n")), app, "2026-11-26T10:00:00+01:00")
        assertEquals("Sync never ends.", full["description"].asString)
        assertEquals("thoughts-android", full["app"].asJsonObject["name"].asString)
        assertEquals("android", full["app"].asJsonObject["platform"].asString)
        assertEquals("iVBORw0KGgo=", full["screenshot"].asJsonObject["data"].asString)
        assertEquals("logcat", full["logs"].asJsonArray[0].asJsonObject["name"].asString)
        val bare = ProblemReports.body("idea", "An idea", null, emptyList(), app, "t")
        assertTrue(bare["screenshot"].isJsonNull)
        assertEquals(0, bare["logs"].asJsonArray.size())
        assertEquals("idea", bare["kind"].asString)
        assertTrue(!bare.has("context"))
    }

    @Test fun aReportFromTheReaderSaysWhichDocumentAndPage() {
        val app = ProblemReports.App("3.0.2129", "Android 16", "Pixel 9")
        val place = com.gitlab.mudlej.MjPdfReader.ui.problemreport.readerProblemPlace("AgentsVsNetwork", 3, 12, htmlView = false)
        assertEquals("Reader: AgentsVsNetwork · page 4 of 12", place)
        val body = ProblemReports.body("problem", "x", null, emptyList(), app, "t", place)
        assertEquals("Reader: AgentsVsNetwork · page 4 of 12", body["context"].asString)
        assertEquals("Reader · HTML view",
            com.gitlab.mudlej.MjPdfReader.ui.problemreport.readerProblemPlace(" ", 0, 0, htmlView = true))
        assertTrue(!ProblemReports.body("problem", "x", null, emptyList(), app, "t", "  ").has("context"))
    }

    @Test fun refusalsAreSaidInTheServersWords() {
        val tooMany = JsonParser.parseString("""{"detail":"This device sent 30 reports today. Try again tomorrow.","error_code":"too_many_reports"}""").asJsonObject
        assertEquals("This device sent 30 reports today. Try again tomorrow.", ProblemReports.failure(429, tooMany))
        assertEquals("This Thoughts server cannot take problem reports yet.", ProblemReports.failure(404, JsonObject()))
        assertEquals("Could not reach the Thoughts server. Check the connection and try again.", ProblemReports.failure(0, JsonObject()))
        assertEquals("1.5 MB", ProblemReports.size(1536L * 1024))
    }
}
