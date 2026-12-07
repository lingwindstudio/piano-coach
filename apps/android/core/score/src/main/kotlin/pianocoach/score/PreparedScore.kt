package pianocoach.score

/**
 * A score ready to load, from one parse of its MusicXML (AN35): the [drawn] score ([Fingering.decorate]),
 * its [performance] ([PerformanceScore.parse] of the drawn score) and the engraver's copy
 * ([RendererXml.prepare] of the drawn score). Each equals what the separate calls give.
 */
class PreparedScore private constructor(
    val drawn: String,
    val engraved: String,
    read: () -> PerformanceScore?,
) {
    /**
     * Read on first use, so it can run on another thread while the engraver loads [engraved];
     * throws [ScoreRejectedException] as [PerformanceScore.parse] does.
     */
    val performance: PerformanceScore? by lazy(read)

    companion object {
        /** Throws [ScoreRejectedException] as [PerformanceScore.parse] does, here or from [performance]. */
        fun of(
            musicXml: String,
            marks: Map<Int, FingerMark>,
            display: FingeringDisplay,
        ): PreparedScore {
            val doc =
                try {
                    Fingering.parse(musicXml).also { Fingering.decorateDocument(it, marks, display) }
                } catch (_: Exception) {
                    // Drawn as it is, like a failed decorate.
                    return PreparedScore(musicXml, RendererXml.prepare(musicXml)) { PerformanceScore.parse(musicXml) }
                }
            val drawn = Fingering.serialize(doc)
            val engraved = RendererXml.prepare(doc, drawn)
            // Unchanged by the engraver's preparation, the parsed score is only read from here on.
            if (engraved === drawn) return PreparedScore(drawn, engraved) { PerformanceScore.parse(doc.documentElement) }
            return PreparedScore(drawn, engraved) { PerformanceScore.parse(drawn) }
        }
    }
}
