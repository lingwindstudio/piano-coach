package pianocoach.score

/** Major or harmonic minor (docs/ux.md "Scales"). */
enum class ScaleMode(
    val wire: String,
    internal val intervals: IntArray,
) {
    MAJOR("major", intArrayOf(0, 2, 4, 5, 7, 9, 11)),
    HARMONIC_MINOR("minor", intArrayOf(0, 2, 3, 5, 7, 8, 11)),
}

/**
 * The key of a scale: its tonic's letter [step] (one of `CDEFGAB`) and [alter] (-1 flat, 1 sharp), its [mode]
 * and its key signature in [fifths] (negative for flats).
 */
data class ScaleKey(
    val step: Char,
    val alter: Int,
    val mode: ScaleMode,
    val fifths: Int,
) {
    /** "F♯" or "e♭" for the minor keys, as the grid shows them. */
    val label: String
        get() {
            val letter = if (mode == ScaleMode.MAJOR) step.toString() else step.lowercase()
            return letter + ACCIDENTAL_SIGNS.getValue(alter)
        }

    /** "F♯ major" or "F♯ minor". */
    val name: String get() = "$step${ACCIDENTAL_SIGNS.getValue(alter)} ${if (mode == ScaleMode.MAJOR) "major" else "minor"}"

    /** "fs-major", "eb-minor": stable, ASCII, used in ids. */
    val slug: String get() = step.lowercase() + ACCIDENTAL_SLUGS.getValue(alter) + "-" + mode.wire

    private companion object {
        val ACCIDENTAL_SIGNS = mapOf(-1 to "♭", 0 to "", 1 to "♯")
        val ACCIDENTAL_SLUGS = mapOf(-1 to "b", 0 to "", 1 to "s")
    }
}

/** Which hand a scale note belongs to: the right on the treble staff (1), the left on the bass staff (2). */
enum class ScaleHand(val staff: Int) {
    RIGHT(1),
    LEFT(2),
}

/** One note of a scale: its spelling, MIDI pitch and finger. */
data class ScaleNote(
    val step: Char,
    val alter: Int,
    val octave: Int,
    val finger: Int,
) {
    val midi: Int get() = (octave + 1) * 12 + NATURALS.getValue(step) + alter
}

/**
 * Standard fingering of one key (docs/ux.md "Scales"): the fingers for degrees 1–7 going up, plus the right
 * hand's top tonic and the left hand's bottom tonic.
 */
internal data class ScaleFingering(
    val right: String,
    val rightTop: Int,
    val leftBottom: Int,
    val left: String,
)

/**
 * Generated scales (backlog P11 part 1, docs/ux.md "Scales"): major and harmonic minor in all 24 keys, 1 or 2
 * octaves, as a grand-staff MusicXML score with standard fingering. Pure and deterministic.
 */
object Scales {
    /** Majors in circle-of-fifths order: C G D A E B F♯ D♭ A♭ E♭ B♭ F. */
    val MAJORS: List<ScaleKey> =
        listOf(
            ScaleKey('C', 0, ScaleMode.MAJOR, 0),
            ScaleKey('G', 0, ScaleMode.MAJOR, 1),
            ScaleKey('D', 0, ScaleMode.MAJOR, 2),
            ScaleKey('A', 0, ScaleMode.MAJOR, 3),
            ScaleKey('E', 0, ScaleMode.MAJOR, 4),
            ScaleKey('B', 0, ScaleMode.MAJOR, 5),
            ScaleKey('F', 1, ScaleMode.MAJOR, 6),
            ScaleKey('D', -1, ScaleMode.MAJOR, -5),
            ScaleKey('A', -1, ScaleMode.MAJOR, -4),
            ScaleKey('E', -1, ScaleMode.MAJOR, -3),
            ScaleKey('B', -1, ScaleMode.MAJOR, -2),
            ScaleKey('F', 0, ScaleMode.MAJOR, -1),
        )

    /** Harmonic minors in circle-of-fifths order: a e b f♯ c♯ g♯ e♭ b♭ f c g d. */
    val MINORS: List<ScaleKey> =
        listOf(
            ScaleKey('A', 0, ScaleMode.HARMONIC_MINOR, 0),
            ScaleKey('E', 0, ScaleMode.HARMONIC_MINOR, 1),
            ScaleKey('B', 0, ScaleMode.HARMONIC_MINOR, 2),
            ScaleKey('F', 1, ScaleMode.HARMONIC_MINOR, 3),
            ScaleKey('C', 1, ScaleMode.HARMONIC_MINOR, 4),
            ScaleKey('G', 1, ScaleMode.HARMONIC_MINOR, 5),
            ScaleKey('E', -1, ScaleMode.HARMONIC_MINOR, -6),
            ScaleKey('B', -1, ScaleMode.HARMONIC_MINOR, -5),
            ScaleKey('F', 0, ScaleMode.HARMONIC_MINOR, -4),
            ScaleKey('C', 0, ScaleMode.HARMONIC_MINOR, -3),
            ScaleKey('G', 0, ScaleMode.HARMONIC_MINOR, -2),
            ScaleKey('D', 0, ScaleMode.HARMONIC_MINOR, -1),
        )

    val ALL: List<ScaleKey> = MAJORS + MINORS

    const val TEMPO_BPM = 60
    private const val ID_PREFIX = "scale:"

    private const val STANDARD = "1231234"
    private const val LEFT_STANDARD = "1432132"
    private const val FLAT_LEFT = "3214321"

    private fun fingering(key: ScaleKey): ScaleFingering {
        val major = key.mode == ScaleMode.MAJOR
        return when ("${key.step}${key.alter}") {
            "F0" -> ScaleFingering("1234123", 4, 5, LEFT_STANDARD)
            "B0" -> ScaleFingering(STANDARD, 5, 4, "1321432")
            "F1" -> if (major) ScaleFingering("2341231", 2, 4, "4321321") else ScaleFingering("3412312", 3, 4, "4321321")
            "D-1" -> ScaleFingering("2312341", 2, 3, FLAT_LEFT)
            "A-1" -> ScaleFingering("3412312", 3, 3, FLAT_LEFT)
            "E-1" -> if (major) ScaleFingering("3123412", 3, 3, FLAT_LEFT) else ScaleFingering("3123412", 3, 2, "2143213")
            "B-1" -> if (major) ScaleFingering("4123123", 4, 3, FLAT_LEFT) else ScaleFingering("4123123", 4, 2, "2132143")
            "C1", "G1" -> ScaleFingering("3412312", 3, 3, FLAT_LEFT)
            else -> ScaleFingering(STANDARD, 5, 5, LEFT_STANDARD)
        }
    }

    /**
     * The notes of one [hand] going up [octaves] octaves from the tonic (C4–B4 for the right hand, an octave
     * lower for the left) and back down, with their fingers.
     */
    fun notes(
        key: ScaleKey,
        hand: ScaleHand,
        octaves: Int,
    ): List<ScaleNote> {
        require(octaves in 1..2) { "octaves must be 1 or 2" }
        val tonicIndex = STEPS.indexOf(key.step)
        val tonicPc = NATURALS.getValue(key.step) + key.alter
        val tonicOctave = if (hand == ScaleHand.RIGHT) 4 else 3
        val f = fingering(key)
        val inner = if (hand == ScaleHand.RIGHT) f.right else f.left
        val top = 7 * octaves
        val up =
            (0..top).map { d ->
                val stepIndex = tonicIndex + d
                val step = STEPS[stepIndex % 7]
                val target = tonicPc + key.mode.intervals[d % 7]
                val alter = Math.floorMod(target - NATURALS.getValue(step) + 6, 12) - 6
                val finger =
                    when {
                        hand == ScaleHand.RIGHT && d == top -> f.rightTop
                        hand == ScaleHand.LEFT && d == 0 -> f.leftBottom
                        else -> inner[d % 7].digitToInt()
                    }
                ScaleNote(step, alter, tonicOctave + stepIndex / 7, finger)
            }
        return up + up.dropLast(1).reversed()
    }

    /** "scale:fs-minor:2", the scale's piece id. */
    fun id(
        key: ScaleKey,
        octaves: Int,
    ): String = "$ID_PREFIX${key.slug}:$octaves"

    /** The key and octaves of a scale [id], or null when [id] is not one. */
    fun parseId(id: String): Pair<ScaleKey, Int>? {
        if (!id.startsWith(ID_PREFIX)) return null
        val parts = id.removePrefix(ID_PREFIX).split(':')
        if (parts.size != 2) return null
        val key = ALL.firstOrNull { it.slug == parts[0] } ?: return null
        val octaves = parts[1].toIntOrNull()?.takeIf { it in 1..2 } ?: return null
        return key to octaves
    }

    fun isScale(id: String): Boolean = parseId(id) != null

    /** "D major scale", "F♯ minor scale (harmonic) · 2 octaves". */
    fun title(
        key: ScaleKey,
        octaves: Int,
    ): String {
        val base = if (key.mode == ScaleMode.MAJOR) "${key.name} scale" else "${key.name} scale (harmonic)"
        return if (octaves == 2) "$base · 2 octaves" else base
    }

    /**
     * The score: one piano part on a grand staff, the key signature, 4/4, quarter = [TEMPO_BPM], eighth notes up
     * and down with the last note lasting to the end of its measure, accidentals where the key signature or an
     * earlier note in the measure does not give the pitch, and every note's finger (right above, left below).
     */
    fun musicXml(
        key: ScaleKey,
        octaves: Int,
    ): String {
        val right = notes(key, ScaleHand.RIGHT, octaves)
        val left = notes(key, ScaleHand.LEFT, octaves)
        val durations = durations(right.size)
        val measures = durations.sum() / MEASURE
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.append("""<score-partwise version="4.0">""")
        sb.append("<work><work-title>").append(xml(title(key, octaves))).append("</work-title></work>")
        sb.append("""<part-list><score-part id="P1"><part-name>Piano</part-name></score-part></part-list>""")
        sb.append("""<part id="P1">""")
        val starts = durations.runningFold(0) { a, b -> a + b }
        for (m in 0 until measures) {
            sb.append("""<measure number="${m + 1}">""")
            if (m == 0) {
                sb.append("<attributes><divisions>$DIVISIONS</divisions>")
                sb.append("<key><fifths>${key.fifths}</fifths></key>")
                sb.append("<time><beats>4</beats><beat-type>4</beat-type></time><staves>2</staves>")
                sb.append("""<clef number="1"><sign>G</sign><line>2</line></clef>""")
                sb.append("""<clef number="2"><sign>F</sign><line>4</line></clef></attributes>""")
                sb.append("""<direction placement="above"><direction-type><metronome><beat-unit>quarter</beat-unit>""")
                sb.append("<per-minute>$TEMPO_BPM</per-minute></metronome></direction-type>")
                sb.append("""<sound tempo="$TEMPO_BPM"/></direction>""")
            }
            val inMeasure = right.indices.filter { starts[it] / MEASURE == m }
            appendHand(sb, key, right, durations, inMeasure, ScaleHand.RIGHT)
            sb.append("<backup><duration>$MEASURE</duration></backup>")
            appendHand(sb, key, left, durations, inMeasure, ScaleHand.LEFT)
            if (m == measures - 1) sb.append("""<barline location="right"><bar-style>light-heavy</bar-style></barline>""")
            sb.append("</measure>")
        }
        sb.append("</part></score-partwise>")
        return sb.toString()
    }

    /** Eighths, with the last note lasting to the end of its measure. */
    internal fun durations(count: Int): List<Int> {
        val before = count - 1
        val last = MEASURE - before % MEASURE
        return List(before) { 1 } + last
    }

    private fun appendHand(
        sb: StringBuilder,
        key: ScaleKey,
        notes: List<ScaleNote>,
        durations: List<Int>,
        indices: List<Int>,
        hand: ScaleHand,
    ) {
        val signature = signatureAlters(key.fifths)
        val shown = HashMap<Pair<Char, Int>, Int>()
        for ((pos, i) in indices.withIndex()) {
            val n = notes[i]
            val d = durations[i]
            val current = shown[n.step to n.octave] ?: signature.getValue(n.step)
            sb.append("<note><pitch><step>${n.step}</step>")
            if (n.alter != 0) sb.append("<alter>${n.alter}</alter>")
            sb.append("<octave>${n.octave}</octave></pitch><duration>$d</duration>")
            sb.append("<voice>${if (hand == ScaleHand.RIGHT) 1 else 5}</voice><type>${TYPES.getValue(d)}</type>")
            if (n.alter != current) {
                sb.append("<accidental>${ACCIDENTALS.getValue(n.alter)}</accidental>")
                shown[n.step to n.octave] = n.alter
            }
            sb.append("<staff>${hand.staff}</staff>")
            if (d == 1) sb.append("""<beam number="1">${if (pos % 2 == 0) "begin" else "end"}</beam>""")
            val placement = if (hand == ScaleHand.RIGHT) "above" else "below"
            sb.append("""<notations><technical><fingering placement="$placement">${n.finger}</fingering></technical></notations>""")
            sb.append("</note>")
        }
    }

    /** The alter the key signature with [fifths] gives each step. */
    internal fun signatureAlters(fifths: Int): Map<Char, Int> {
        val result = STEPS.associateWith { 0 }.toMutableMap()
        if (fifths > 0) SHARP_ORDER.take(fifths).forEach { result[it] = 1 }
        if (fifths < 0) SHARP_ORDER.reversed().take(-fifths).forEach { result[it] = -1 }
        return result
    }

    private fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;")

    private const val DIVISIONS = 2
    private const val MEASURE = 8
    private const val STEPS = "CDEFGAB"
    private const val SHARP_ORDER = "FCGDAEB"
    private val TYPES = mapOf(1 to "eighth", 2 to "quarter", 4 to "half", 6 to "half", 8 to "whole")
    private val ACCIDENTALS = mapOf(-2 to "flat-flat", -1 to "flat", 0 to "natural", 1 to "sharp", 2 to "double-sharp")
}

private val NATURALS = mapOf('C' to 0, 'D' to 2, 'E' to 4, 'F' to 5, 'G' to 7, 'A' to 9, 'B' to 11)
