package pianocoach.drill

/** The clef a drill prompt is written on (docs/ux.md "Note reading drill"). */
enum class Clef { TREBLE, BASS }

/** A written note: [step] is C…B, [alter] −1 flat, 0 natural, +1 sharp. */
data class DrillNote(
    val step: Char,
    val alter: Int,
    val octave: Int,
) {
    init {
        require(step in STEPS) { "Bad step $step" }
        require(alter in -1..1) { "Bad alter $alter" }
    }

    val midi: Int get() = 12 * (octave + 1) + SEMITONES.getValue(step) + alter

    /** Position on the staff: one per line or space. */
    val diatonic: Int get() = 7 * octave + STEPS.indexOf(step)

    /** "C4", "F#4", "Bb3". */
    val name: String get() = "$step${if (alter > 0) {
        "#"
    } else if (alter < 0) {
        "b"
    } else {
        ""
    }}$octave"

    companion object {
        const val STEPS = "CDEFGAB"
        private val SEMITONES = mapOf('C' to 0, 'D' to 2, 'E' to 4, 'F' to 5, 'G' to 7, 'A' to 9, 'B' to 11)

        fun natural(diatonic: Int) = DrillNote(STEPS[Math.floorMod(diatonic, 7)], 0, Math.floorDiv(diatonic, 7))

        /** "C4" → C4; null when it is not a note name. */
        fun parse(name: String): DrillNote? {
            val m = Regex("([A-G])([#b]?)(\\d)").matchEntire(name) ?: return null
            val alter =
                if (m.groupValues[2] == "#") {
                    1
                } else if (m.groupValues[2] == "b") {
                    -1
                } else {
                    0
                }
            return DrillNote(m.groupValues[1][0], alter, m.groupValues[3].toInt())
        }

        /** The name of any played key, spelt with sharps: 64 → "E4", 61 → "C#4". */
        fun nameOf(midi: Int): String {
            val names = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
            return names[Math.floorMod(midi, 12)] + (Math.floorDiv(midi, 12) - 1)
        }
    }
}

/** One thing to read and play: a note or a chord on one clef. */
data class DrillPrompt(
    val clef: Clef,
    val notes: List<DrillNote>,
) {
    init {
        require(notes.isNotEmpty())
    }

    val pitches: Set<Int> get() = notes.mapTo(mutableSetOf()) { it.midi }

    /** "C4", or a chord low to high "C4 E4 G4"; what misses are counted by. */
    val label: String get() = notes.sortedBy { it.midi }.joinToString(" ") { it.name }

    /** Unique within the drill: C4 on the treble clef is not C4 on the bass clef. */
    val id: String get() = "${clef.name.lowercase()}:$label"

    val isChord: Boolean get() = notes.size > 1
}

/** The five levels; each adds to the notes of the levels before it (docs/ux.md "Note reading drill"). */
object DrillLevels {
    const val MAX = 5

    val names = listOf("Treble", "Bass", "Ledger lines", "Accidentals", "Chords")

    fun name(level: Int): String = names[level.coerceIn(1, MAX) - 1]

    private fun naturals(
        from: String,
        to: String,
    ) = (DrillNote.parse(from)!!.diatonic..DrillNote.parse(to)!!.diatonic).map(DrillNote::natural)

    private val treble = naturals("C4", "G5")
    private val bass = naturals("F2", "C4")
    private val trebleLedger = naturals("A5", "C6")
    private val bassLedger = naturals("C2", "E2")

    private fun singles(
        clef: Clef,
        notes: List<DrillNote>,
    ) = notes.map { DrillPrompt(clef, listOf(it)) }

    private val level1 = singles(Clef.TREBLE, treble)
    private val level2 = singles(Clef.BASS, bass)
    private val level3 = singles(Clef.TREBLE, trebleLedger) + singles(Clef.BASS, bassLedger)

    /** Each natural of levels 1–3 a semitone up with a sharp or down with a flat, when that is a black key. */
    private val level4 =
        (level1 + level2 + level3).flatMap { p ->
            val n = p.notes.single()
            listOf(1, -1)
                .map { DrillNote(n.step, it, n.octave) }
                .filter { isBlack(it.midi) }
                .map { DrillPrompt(p.clef, listOf(it)) }
        }

    /** Thirds to octaves and root-position triads from each clef's naturals, at most an octave wide. */
    private val level5 =
        listOf(Clef.TREBLE to treble + trebleLedger, Clef.BASS to bassLedger + bass).flatMap { (clef, notes) ->
            val steps = notes.map { it.diatonic }.toSortedSet()
            val dyads = listOf(2, 3, 4, 5, 7).flatMap { gap -> steps.filter { it + gap in steps }.map { listOf(it, it + gap) } }
            val triads = steps.filter { it + 2 in steps && it + 4 in steps }.map { listOf(it, it + 2, it + 4) }
            (dyads + triads).map { s -> DrillPrompt(clef, s.map(DrillNote::natural)) }
        }

    private val added = listOf(level1, level2, level3, level4, level5)

    /** What [level] adds. */
    fun newAt(level: Int): List<DrillPrompt> = added[level.coerceIn(1, MAX) - 1]

    /** Everything up to and including [level]. */
    fun upTo(level: Int): List<DrillPrompt> = added.take(level.coerceIn(1, MAX)).flatten()

    fun isBlack(midi: Int) = Math.floorMod(midi, 12) in setOf(1, 3, 6, 8, 10)
}
