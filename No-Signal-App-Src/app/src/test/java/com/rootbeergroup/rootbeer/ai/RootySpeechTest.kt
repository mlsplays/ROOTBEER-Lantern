package com.rootbeergroup.rootbeer.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootySpeechTest {

    @Test
    fun `markdown markers are removed before speaking`() {
        assertEquals(
            "Root is active and Secure.",
            RootySpeech.cleanForSpeech("**Root** is `active` and **Secure**."),
        )
    }

    @Test
    fun `code blocks become a short spoken note`() {
        val spoken = RootySpeech.cleanForSpeech(
            "Run this:\n```sh\nsu -c id\n```\nThen check the result.",
        )
        assertEquals("Run this: Code block omitted. Then check the result.", spoken)
        assertFalse(spoken.contains("su -c"))
    }

    @Test
    fun `links keep their label and whitespace is collapsed`() {
        assertEquals(
            "See the guide for details.",
            RootySpeech.cleanForSpeech("See [the guide](https://example.com/a)  for\n\ndetails."),
        )
    }

    @Test
    fun `long answers are capped so a code dump cannot read for minutes`() {
        val spoken = RootySpeech.cleanForSpeech("word ".repeat(1_000))
        assertEquals(2_000, spoken.length)
        assertTrue(spoken.startsWith("word word"))
    }
}
