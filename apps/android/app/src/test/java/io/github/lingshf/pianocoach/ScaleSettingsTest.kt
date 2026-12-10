package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.history.MemoryProfileStore
import io.github.lingshf.pianocoach.score.LoadedScore
import io.github.lingshf.pianocoach.score.ScoreBackend
import io.github.lingshf.pianocoach.score.ScoreInfo
import io.github.lingshf.pianocoach.score.ScorePage
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.Screen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import pianocoach.input.KeyEvent
import pianocoach.score.PerformanceScore
import pianocoach.score.Scales
import java.io.InputStream

/** #337 R1 (ux.md "Scales": last settings): a scale's first-use ladder stays on once it has history. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScaleSettingsTest {
    private val d = Scales.MAJORS.first { it.slug == "d-major" }
    private val piece = fixtureScore("twinkle")

    private inner class Backend : ScoreBackend {
        override suspend fun listScores() = listOf(piece.info)

        override suspend fun load(info: ScoreInfo): LoadedScore {
            val scale = Scales.parseId(info.asset) ?: return piece
            val performance = requireNotNull(PerformanceScore.parse(Scales.musicXml(scale.first, scale.second)))
            return LoadedScore(info, emptyList(), piece.mei, emptyMap(), performance)
        }

        override suspend fun importScore(
            displayName: () -> String,
            open: () -> InputStream,
        ): ScoreInfo = error("unused")

        override suspend fun deleteScore(info: ScoreInfo) = error("unused")

        override suspend fun render(
            score: LoadedScore,
            widthDp: Int,
            heightDp: Int,
            scale: Int,
        ) = emptyList<ScorePage>()

        override suspend fun engraveMei(
            mei: String,
            scale: Int,
        ): String? = null
    }

    private var now = 1000L

    private fun TestScope.core(store: MemoryProfileStore) =
        AppCore(backgroundScope, Backend(), SilentSynth(), MutableSharedFlow(), clockMs = { now }, profileStore = store).also { runCurrent() }

    /** Opens the scale untouched and plays one ladder pass, which puts it in the history. */
    private fun TestScope.firstPass(core: AppCore) {
        core.openScale(d)
        runCurrent()
        assertTrue(core.ui.value.tempoLadder)
        core.navigate(Screen.PRACTICE)
        core.startTempo()
        runCurrent()
        val pass =
            core.ui.value.ladder!!
                .pass
        var hits = 0
        while (core.ui.value.ladder
                ?.pass == pass
        ) {
            check(hits++ < 32)
            val view = core.tempo.view.value!!
            now += (view.nextDueMs!! - view.songMs).toLong().coerceAtLeast(0)
            view.nextEvent!!.pitches.forEach { core.tempo.onKey(KeyEvent.Played(it, 80, now)) }
            runCurrent()
        }
        assertTrue(core.history.value.any { it.scoreId == Scales.id(d, 1) })
        core.navigate(Screen.HOME)
    }

    @Test
    fun anotherPieceThenTheScaleKeepsTheLadderOn() =
        runTest(UnconfinedTestDispatcher()) {
            val core = core(MemoryProfileStore())
            try {
                firstPass(core)
                core.openPiece(piece.info)
                runCurrent()
                core.openScale(d)
                runCurrent()
                assertTrue("the last settings, not the post-history defaults", core.ui.value.tempoLadder)
            } finally {
                core.close()
            }
        }

    @Test
    fun aNewSessionKeepsTheScalesLadderOn() =
        runTest(UnconfinedTestDispatcher()) {
            val store = MemoryProfileStore()
            val first = core(store)
            try {
                firstPass(first)
            } finally {
                first.close()
            }
            runCurrent()
            val again = core(store)
            try {
                again.openScale(d)
                runCurrent()
                assertTrue(again.ui.value.tempoLadder)
            } finally {
                again.close()
            }
        }
}
