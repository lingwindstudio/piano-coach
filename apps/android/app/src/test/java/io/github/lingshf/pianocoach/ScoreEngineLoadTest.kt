package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.score.readWhile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pianocoach.score.ScoreRejectedException

/** AN35 (M0 on #249): the performance read alongside Verovio fails a rejected score as before. */
class ScoreEngineLoadTest {
    @Test
    fun aScoreRejectedWhileVerovioEngravesFailsAsAPractiseError() {
        var engraved = false
        val error =
            runCatching {
                runBlocking {
                    withContext(Dispatchers.IO) {
                        readWhile({ throw ScoreRejectedException("the score has no parts") }) {
                            Thread.sleep(200)
                            engraved = true
                        }
                    }
                }
            }.exceptionOrNull()
        assertTrue("$error", error is IllegalStateException)
        assertEquals("This score cannot be practised: the score has no parts", error?.message)
        assertTrue(generateSequence(error) { it.cause }.any { it is ScoreRejectedException })
        assertTrue("the engraving is not cancelled", engraved)
    }

    @Test
    fun theReadAndTheWorkBothArrive() {
        assertEquals("work" to 42, runBlocking { readWhile({ 42 }) { "work" } })
    }
}
