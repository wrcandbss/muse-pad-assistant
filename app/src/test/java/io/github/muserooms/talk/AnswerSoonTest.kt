package io.github.muserooms.talk

import io.github.muserooms.service.AdminCommandReceiver.Companion.answerSoon
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerSoonTest {
    @Test fun `quick work answers with what it came to`() = runBlocking {
        assertEquals("up to date", answerSoon(CompletableDeferred("up to date")))
    }

    @Test fun `long work goes on after the answer`() = runBlocking {
        val work = CompletableDeferred<String>()
        assertEquals("timed out", answerSoon(work, 20L))
        assertFalse(work.isCancelled)
        assertTrue(work.complete("done"))
    }

    @Test fun `work that fails says so`() {
        val work = CompletableDeferred<String>().apply { completeExceptionally(IllegalStateException("no network")) }
        assertThrows(IllegalStateException::class.java) { runBlocking { answerSoon(work) } }
    }
}
