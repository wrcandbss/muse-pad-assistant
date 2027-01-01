package io.github.muserooms.ui.call

import io.github.muserooms.service.USER_LINE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionTextTest {
    @Test
    fun `Muse's newest reply and what follows it are the latest`() {
        val text = listOf("Good morning", "${USER_LINE}And today?", "Sunny", "${USER_LINE}Thanks").joinToString("\n\n")
        assertEquals(
            listOf(
                CaptionParagraph("Good morning", user = false, latest = false),
                CaptionParagraph("And today?", user = true, latest = false),
                CaptionParagraph("Sunny", user = false, latest = true),
                CaptionParagraph("Thanks", user = true, latest = true),
            ),
            captionParagraphs(text),
        )
    }

    @Test
    fun `before Muse's first reply all of it is the latest`() {
        assertTrue(captionParagraphs("${USER_LINE}One\n\n${USER_LINE}Two").all { it.latest && it.user })
    }

    @Test
    fun `AI-only caption helper excludes user turns, keeps punctuation attached, and flags latest`() {
        val raw = "${USER_LINE}Hi\n\nFirst reply.\n\n${USER_LINE}Next?\n\nSecond reply。"
        val ai = aiCaptionParagraphs(raw)
        assertEquals(2, ai.size)
        assertFalse(ai[0].latest)
        assertTrue(ai[0].text.contains("First reply\u2060."))
        assertTrue(ai[1].latest)
        assertTrue(ai[1].text.contains("Second reply\u2060。"))
        assertEquals("Second reply。", latestAiCaptionLine(raw))
    }
}
