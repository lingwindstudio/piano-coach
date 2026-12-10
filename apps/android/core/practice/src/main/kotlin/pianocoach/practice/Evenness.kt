package pianocoach.practice

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.sqrt

/**
 * Evenness of a scale session (docs/ux.md "Scales"): the population standard deviation of the R6 offsets of
 * every event graded on time, early or late in the finished [passes] together (a stopped pass is left out), rounded half up to whole ms; null with
 * fewer than two such events.
 */
object Evenness {
    fun ms(passes: List<TempoReport>): Int? = ofOffsets(passes.filter { it.finished }.flatMap { r -> r.grades.mapNotNull { it.offsetMs } })

    fun ofOffsets(offsets: List<Double>): Int? {
        if (offsets.size < 2) return null
        val mean = offsets.average()
        val sd = sqrt(offsets.sumOf { (it - mean) * (it - mean) } / offsets.size)
        return BigDecimal(sd).setScale(0, RoundingMode.HALF_UP).toInt()
    }
}
