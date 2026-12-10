package pianocoach.practice

/** Performance simulation (P20, ux.md "Performance"): what a performance of a piece plays. */
object Performance {
    /**
     * The tempo percent a performance plays at: the piece's target, which is its tempo percent (the ladder's target when the
     * ladder is on, R11.1), clamped as in R6.1.
     */
    fun tempoPercent(settings: PieceSettings): Int = settings.tempoPercent.coerceIn(50, 120)
}
