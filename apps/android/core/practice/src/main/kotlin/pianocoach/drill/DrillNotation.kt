package pianocoach.drill

/** MEI for one drill prompt: one clef, one whole note or chord, no time signature or bar line, for Verovio. */
object DrillNotation {
    /** The xml:id of the prompt's [index]th note, lowest first, so the screen can tint it. */
    fun noteId(index: Int) = "drill-n$index"

    fun mei(prompt: DrillPrompt): String {
        require(prompt.clef != null) { "Only a prompt on a clef is engraved" }
        val clef = if (prompt.clef == Clef.TREBLE) """clef.shape="G" clef.line="2"""" else """clef.shape="F" clef.line="4""""
        val notes =
            prompt.notes.sortedBy { it.midi }.mapIndexed { i, n ->
                val accid =
                    if (n.alter > 0) {
                        """ accid="s""""
                    } else if (n.alter < 0) {
                        """ accid="f""""
                    } else {
                        ""
                    }
                """<note xml:id="${noteId(i)}" pname="${n.step.lowercaseChar()}" oct="${n.octave}"$accid${if (prompt.isChord) "" else """ dur="1""""}/>"""
            }
        val body = if (prompt.isChord) """<chord xml:id="drill-chord" dur="1">${notes.joinToString("")}</chord>""" else notes.single()
        return document(clef, body)
    }

    /** The xml:id of a Play it back phrase's [index]th note, in playing order. */
    fun phraseNoteId(index: Int) = "ear-n$index"

    /** A Play it back phrase (docs/ux.md "Play it back"): its notes in order as quarter notes on one clef, no time signature. */
    fun mei(phrase: EarPhrase): String {
        val clef = if (phrase.clef == Clef.TREBLE) """clef.shape="G" clef.line="2"""" else """clef.shape="F" clef.line="4""""
        val body =
            phrase.notes
                .mapIndexed { i, n -> """<note xml:id="${phraseNoteId(i)}" pname="${n.step.lowercaseChar()}" oct="${n.octave}" dur="4"/>""" }
                .joinToString("")
        return document(clef, body)
    }

    /** The xml:id of an Intervals and chords prompt's [index]th note, lowest first. */
    fun intervalNoteId(index: Int) = "interval-n$index"

    /**
     * An Intervals and chords prompt (docs/ux.md "Intervals and chords"): its notes as quarter notes in sounding
     * order, or one chord when played together, on one clef with no time signature.
     */
    fun mei(prompt: IntervalPrompt): String {
        val clef = if (prompt.clef == Clef.TREBLE) """clef.shape="G" clef.line="2"""" else """clef.shape="F" clef.line="4""""
        val lowFirst = prompt.notes.sortedBy { it.midi }
        val order = if (prompt.together) lowFirst else prompt.pitches.map { p -> lowFirst.first { it.midi == p } }
        val notes =
            order.map { n ->
                val accid =
                    if (n.alter > 0) {
                        """ accid="s""""
                    } else if (n.alter < 0) {
                        """ accid="f""""
                    } else {
                        ""
                    }
                """<note xml:id="${intervalNoteId(
                    lowFirst.indexOf(n),
                )}" pname="${n.step.lowercaseChar()}" oct="${n.octave}"$accid${if (prompt.together) "" else """ dur="4""""}/>"""
            }
        val body = if (prompt.together) """<chord xml:id="interval-chord" dur="2">${notes.joinToString("")}</chord>""" else notes.joinToString("")
        return document(clef, body)
    }

    private fun document(
        clef: String,
        body: String,
    ): String = """<?xml version="1.0" encoding="UTF-8"?>
<mei xmlns="http://www.music-encoding.org/ns/mei" meiversion="5.0"><music><body><mdiv><score>
<scoreDef><staffGrp><staffDef n="1" lines="5" $clef/></staffGrp></scoreDef>
<section><measure n="1" right="invis"><staff n="1"><layer n="1">$body</layer></staff></measure></section>
</score></mdiv></body></music></mei>
"""
}
