package io.github.lingshf.pianocoach

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.lingshf.pianocoach.playback.NativeSynth
import io.github.lingshf.pianocoach.playback.PianoSamples
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * AN37: the sampled piano rendered offline by the same native engine the Oboe stream uses, checked for pitch (including
 * the pitch-shifted keys between sampled roots), envelope, damper and pedal, velocity and the additive fallback.
 */
@RunWith(AndroidJUnit4::class)
class PianoSoundTest {
    companion object {
        private const val RATE = 48_000
        private const val PEDAL = -2

        @BeforeClass
        @JvmStatic
        fun loadSamples() {
            val started = SystemClock.elapsedRealtime()
            assertNull(PianoSamples.load(InstrumentationRegistry.getInstrumentation().targetContext.assets))
            Log.i("PianoSoundTest", "piano samples loaded in ${SystemClock.elapsedRealtime() - started} ms")
            assertTrue(PianoSamples.loaded)
        }
    }

    private fun render(
        seconds: Double,
        vararg events: Triple<Double, Int, Int>,
        samples: Boolean = true,
    ): FloatArray {
        val flat = events.flatMap { (t, p, v) -> listOf((t * RATE).toInt(), p, v) }.toIntArray()
        val out = NativeSynth.render(RATE, flat, (seconds * RATE).toInt(), samples)
        assertNotNull(out)
        return out!!
    }

    private fun note(
        pitch: Int,
        velocity: Int = 100,
        off: Double = 1.0,
    ) = arrayOf(Triple(0.0, pitch, velocity), Triple(off, pitch, 0))

    private fun rms(
        x: FloatArray,
        from: Double,
        to: Double,
    ): Double {
        val a = (from * RATE).toInt()
        val b = (to * RATE).toInt()
        return sqrt((a until b).sumOf { x[it].toDouble() * x[it] } / (b - a))
    }

    private fun peak(x: FloatArray) = x.maxOf { abs(it) }

    /**
     * The strongest frequency within half a semitone of [expected] over 0.15–0.45 s (Hann-windowed DFT in 0.05 % steps);
     * a key shifted by a wrong semitone peaks at the edge of the search and fails the tolerance.
     */
    private fun pitchHz(
        x: FloatArray,
        expected: Double,
    ): Double {
        val start = (0.15 * RATE).toInt()
        val n = (0.3 * RATE).toInt()
        val w = DoubleArray(n) { x[start + it] * (0.5 - 0.5 * cos(2 * PI * it / (n - 1))) }
        return (-60..60).map { expected * (1 + it * 0.0005) }.maxBy { f ->
            var re = 0.0
            var im = 0.0
            val step = 2 * PI * f / RATE
            for (k in 0 until n) {
                re += w[k] * cos(step * k)
                im += w[k] * sin(step * k)
            }
            re * re + im * im
        }
    }

    private fun hz(pitch: Int) = 440.0 * 2.0.pow((pitch - 69) / 12.0)

    @Test
    fun sampledKeysKeepTheirTuningAndTheKeysBetweenAreShiftedASemitone() {
        // The recordings are stretch-tuned like any grand (about -5 cents at A2 to +23 at C7), so roots are checked
        // against equal temperament loosely and each shifted key exactly against its own root.
        for ((root, shifted) in listOf(57 to 58, 69 to 70, 72 to 71, 84 to 85)) {
            val rootHz = pitchHz(render(0.6, *note(root)), hz(root))
            val cents = 1200 * ln(rootHz / hz(root)) / ln(2.0)
            assertTrue("root $root: $rootHz Hz, $cents cents", abs(cents) < 30)
            val want = rootHz * 2.0.pow((shifted - root) / 12.0)
            val got = pitchHz(render(0.6, *note(shifted)), want)
            assertEquals("key $shifted from root $root", want, got, want * 0.002)
        }
    }

    @Test
    fun aHeldNoteStrikesDecaysAndIsDampedOnRelease() {
        val x = render(2.0, *note(69, off = 1.0))
        val loudest = (0 until RATE).maxBy { abs(x[it]) }
        assertTrue("attack peak at ${loudest * 1000 / RATE} ms", loudest < RATE / 20)
        val early = rms(x, 0.05, 0.3)
        val held = rms(x, 0.9, 1.0)
        assertTrue("decays while held: $held vs $early", held < early)
        assertTrue("sounding before release: $held vs $early", held > early * 0.01)
        assertTrue("damped 0.4 s after release: ${rms(x, 1.4, 1.5)} vs $held", rms(x, 1.4, 1.5) < held * 0.02)
    }

    @Test
    fun theTopKeysHaveNoDampers() {
        val x = render(1.6, *note(96, off = 0.5))
        assertTrue(rms(x, 0.9, 1.0) > rms(x, 0.4, 0.5) * 0.2)
    }

    @Test
    fun theSustainPedalHoldsReleasedNotesUntilItIsLifted() {
        val dry = render(1.3, *note(69, off = 0.5))
        val wet = render(2.6, Triple(0.0, 69, 100), Triple(0.05, 1, PEDAL), Triple(0.5, 69, 0), Triple(1.5, 0, PEDAL))
        val sustained = rms(wet, 1.0, 1.2)
        assertTrue("sustained by the pedal: $sustained vs ${rms(dry, 1.0, 1.2)}", sustained > rms(dry, 1.0, 1.2) * 10)
        val lifted = rms(wet, 1.4, 1.5)
        assertTrue("damped when the pedal lifts: ${rms(wet, 2.0, 2.1)} vs $lifted", rms(wet, 2.0, 2.1) < lifted * 0.02)
    }

    @Test
    fun softerVelocitiesArePlayedQuieterAndAChordStaysBounded() {
        val peaks = listOf(30, 60, 90, 127).map { peak(render(0.4, *note(60, velocity = it))) }
        assertEquals(peaks.sorted(), peaks)
        assertTrue("$peaks", peaks.first() < peaks.last() * 0.6)
        val chord = listOf(36, 48, 55, 60, 64, 67, 72, 76, 79, 84).map { Triple(0.0, it, 127) }
        val x = render(0.5, *chord.toTypedArray())
        assertTrue(x.all { it.isFinite() && abs(it) <= 1f })
        assertTrue(peak(x) > peak(render(0.5, *note(60, velocity = 127))))
    }

    @Test
    fun renderingIsDeterministic() {
        val events = arrayOf(Triple(0.0, 60, 80), Triple(0.1, 64, 70), Triple(0.2, 60, 0), Triple(0.25, 60, 90))
        assertArrayEquals(render(0.5, *events), render(0.5, *events), 0f)
    }

    @Test
    fun theAdditiveFallbackStillPlaysInTune() {
        val x = render(2.0, *note(69, off = 1.0), samples = false)
        assertEquals(440.0, pitchHz(x, 440.0), 440.0 * 0.005)
        assertTrue(rms(x, 1.6, 1.7) < rms(x, 0.9, 1.0) * 0.02)
        assertTrue(!render(0.2, *note(69), samples = false).contentEquals(render(0.2, *note(69))))
    }
}
