// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.html

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A note's web link names its passage with a text fragment; the page view finds it after loading. */
class TextFragmentTest {
    @Test
    fun startEndPrefixAndSuffixAreRead() {
        assertEquals(TextFragment("many facets"), TextFragment.of("https://example.org/notes/memo.htm#:~:text=many%20facets"))
        assertEquals(TextFragment("raters", "severity"), TextFragment.of("https://example.org/a#:~:text=raters,severity"))
        assertEquals(TextFragment("judge", null, "the", "effect"),
            TextFragment.of("https://example.org/a#:~:text=the-,judge,-effect"))
        // A page anchor before the directive, and a second directive, do not matter.
        assertEquals(TextFragment("a+b"), TextFragment.of("https://example.org/a#section-2:~:text=a+b&text=other"))
    }

    @Test
    fun noDirectiveOrNoTextIsNothing() {
        assertNull(TextFragment.of("https://example.org/abs/1234.56789"))
        assertNull(TextFragment.of("https://example.org/README.md#how-the-model-was-run"))
        assertNull(TextFragment.of("https://example.org/a#:~:text="))
        assertNull(TextFragment.of("https://example.org/a#:~:text=a,b,c"))
        assertNull(TextFragment.of("https://example.org/a#:~:text=%E0%A4%A"))
    }

    @Test
    fun theShownAddressLeavesTheDirectiveOut() {
        assertEquals("https://example.org/notes/memo.htm", TextFragment.withoutDirective("https://example.org/notes/memo.htm#:~:text=many%20facets"))
        assertEquals("https://example.org/a#top", TextFragment.withoutDirective("https://example.org/a#top:~:text=x"))
        assertEquals("https://example.org/a#top", TextFragment.withoutDirective("https://example.org/a#top"))
    }

    @Test
    fun theScriptQuotesThePassageSafely() {
        assertEquals("\"say \\\"hi\\\" \\\\ \\u000a \\u003c/script>\"", TextFragment.jsString("say \"hi\" \\ \n </script>"))
        val script = TextFragment("Many-Facet Model", "facets").script()
        assertTrue(script, script.endsWith("})(\"Many-Facet Model\", \"facets\")"))
        assertTrue(script.contains("window.find(start"))
    }
}
