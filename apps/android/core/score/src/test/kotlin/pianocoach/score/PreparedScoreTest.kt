package pianocoach.score

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** AN35 step 2: one parse gives exactly what the separate decorate, parse and prepare calls give, the performance read on another thread. */
class PreparedScoreTest {
    private val fixtures = File(System.getProperty("fixtures.dir") ?: "../../../fixtures")

    private fun PerformanceScore.summary() =
        listOf(tempo, tempoMap, measures, linear, pianoPartId) + HandSelection.entries.map { events(it) }

    @Test
    fun equalsTheSeparateCallsForEveryFixtureScoreAndDisplay() {
        val scores =
            fixtures
                .walk()
                .filter { it.extension == "musicxml" }
                .sorted()
                .toList()
        assertTrue("library and complex scores found", scores.size >= 45)
        var engraverChanged = 0
        for (file in scores) {
            val raw = file.readText()
            for (display in FingeringDisplay.entries) {
                val label = "${file.name} $display"
                val drawn = Fingering.decorate(raw, emptyMap(), display)
                val separate = runCatching { PerformanceScore.parse(drawn) }
                // On another thread, as the engine reads it while Verovio engraves.
                val prepared =
                    runCatching {
                        PreparedScore.of(raw, emptyMap(), display).also { p ->
                            var read: Result<PerformanceScore?>? = null
                            Thread { read = runCatching { p.performance } }.apply { start() }.join()
                            read!!.getOrThrow()
                        }
                    }
                if (separate.isFailure) {
                    assertEquals(label, separate.exceptionOrNull()?.message, prepared.exceptionOrNull()?.message)
                    continue
                }
                val p = prepared.getOrThrow()
                assertEquals(label, drawn, p.drawn)
                assertEquals(label, RendererXml.prepare(drawn), p.engraved)
                assertEquals(label, separate.getOrThrow()?.summary(), p.performance?.summary())
                if (p.engraved != p.drawn) engraverChanged++
            }
        }
        assertTrue("some scores take the engraver-changed path", engraverChanged > 0)
    }

    @Test
    fun aScoreThatDoesNotParseFailsAsTheSeparateCallsDo() {
        val bad = "<score-partwise><part"
        val separate = runCatching { PerformanceScore.parse(runCatching { Fingering.decorate(bad, emptyMap(), FingeringDisplay.OFF) }.getOrDefault(bad)) }
        val prepared = runCatching { PreparedScore.of(bad, emptyMap(), FingeringDisplay.OFF).performance }
        assertTrue(separate.isFailure)
        assertEquals(separate.exceptionOrNull()!!::class, prepared.exceptionOrNull()?.let { it::class })
    }
}
