package pianocoach.score

import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.math.BigInteger
import javax.xml.parsers.DocumentBuilderFactory

/** A score whose repeat or jump structure cannot be expanded unambiguously (R8.3 step 4). */
class ScoreRejectedException(
    message: String,
) : Exception(message)

/** A measure as played, in performance order (R8.5); [index] is its 0-based `<measure>` element. */
data class PlayedMeasure(
    val measure: Int,
    val occurrence: Int,
    val quarter: Double,
    val length: Double,
    val index: Int = -1,
)

/** From [quarter] on (performance order) the score runs at [bpm] quarter notes per minute (R8.7). */
data class TempoPoint(
    val quarter: Double,
    val bpm: Double,
)

/**
 * Expected events read straight from MusicXML in performance order (R8): repeats, voltas and
 * D.C./D.S./Coda expanded, with graces, ornaments, arpeggios, measures and the tempo map. Pure
 * Kotlin, independent of Verovio.
 */
class PerformanceScore internal constructor(
    /** The first marked tempo, 120 if none (R6's `markedBpm`). */
    val tempo: Double,
    val tempoMap: List<TempoPoint>,
    val measures: List<PlayedMeasure>,
    private val byHand: Map<HandSelection, List<ExpectedEvent>>,
    /** True when the written order is the played order (no repeat or jump was taken). */
    val linear: Boolean,
    /** The MusicXML `id` of the piano part (R8.1), if it has one. */
    val pianoPartId: String? = null,
) {
    fun events(hands: HandSelection): List<ExpectedEvent> = byHand.getValue(hands)

    /** Milliseconds from quarter 0 to quarter [q] at 100 %, following [tempoMap] (R8.7). */
    fun timeMs(q: Double): Double = timeMs(tempoMap, q)

    companion object {
        const val DEFAULT_BPM = 120.0

        /** The slowest demo speed the app offers, as a factor of the marked tempo. */
        const val MIN_DEMO_SPEED = 0.25

        /** The longest schedule, in ms, kept exact as a Double and as a Long millisecond timestamp (2^53). */
        const val MAX_SCHEDULE_MS = 9_007_199_254_740_992.0
        const val MAX_MEASURES_PLAYED = 100_000

        fun timeMs(
            tempoMap: List<TempoPoint>,
            q: Double,
        ): Double {
            var ms = 0.0
            for ((k, entry) in tempoMap.withIndex()) {
                val end = tempoMap.getOrNull(k + 1)?.quarter ?: Double.POSITIVE_INFINITY
                if (q <= entry.quarter) break
                ms += (minOf(q, end) - entry.quarter) * 60000.0 / entry.bpm
            }
            return ms
        }

        fun bpmAt(
            tempoMap: List<TempoPoint>,
            q: Double,
        ): Double = tempoMap.lastOrNull { it.quarter <= q + 1e-9 }?.bpm ?: tempoMap.first().bpm

        /**
         * Reads a `score-partwise` MusicXML document; null for other documents (`score-timewise`).
         * Throws [ScoreRejectedException] when its structure cannot be expanded (R8.3 step 4).
         */
        fun parse(musicXml: String): PerformanceScore? {
            val factory =
                DocumentBuilderFactory.newInstance().apply {
                    isNamespaceAware = true
                    trySet("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
                    trySet("http://xml.org/sax/features/external-general-entities", false)
                    trySet("http://xml.org/sax/features/external-parameter-entities", false)
                    isExpandEntityReferences = false
                }
            return parse(factory.newDocumentBuilder().parse(ByteArrayInputStream(musicXml.toByteArray(Charsets.UTF_8))).documentElement)
        }

        /** [parse] on an already parsed document's [root]; it is only read. */
        internal fun parse(root: Element): PerformanceScore? {
            if (root.local != "score-partwise") return null
            val piano = choosePiano(root)
            val measures = ArrayList<Measure>()
            for (p in root.kids("part")) readPart(p, measures, p === piano)
            return build(measures, partStaves(piano) == 2, piano.getAttribute("id").takeIf { it.isNotEmpty() })
        }

        private fun DocumentBuilderFactory.trySet(
            name: String,
            value: Boolean,
        ) {
            try {
                setFeature(name, value)
            } catch (_: Exception) {
            }
        }
    }
}

// ---------------------------------------------------------------- exact quarters

internal class Q private constructor(
    val n: BigInteger,
    val d: BigInteger,
) : Comparable<Q> {
    operator fun plus(o: Q) = of(n * o.d + o.n * d, d * o.d)

    operator fun minus(o: Q) = of(n * o.d - o.n * d, d * o.d)

    operator fun div(o: Q) = of(n * o.d, d * o.n)

    override fun compareTo(other: Q) = (n * other.d).compareTo(other.n * d)

    override fun equals(other: Any?) = other is Q && n == other.n && d == other.d

    override fun hashCode() = 31 * n.hashCode() + d.hashCode()

    fun toDouble() = BigDecimal(n).divide(BigDecimal(d), java.math.MathContext.DECIMAL64).toDouble()

    companion object {
        val ZERO = Q(BigInteger.ZERO, BigInteger.ONE)
        val ONE = Q(BigInteger.ONE, BigInteger.ONE)

        fun of(
            n: BigInteger,
            d: BigInteger,
        ): Q {
            require(d.signum() != 0) { "zero denominator" }
            val g = n.gcd(d).let { if (it.signum() == 0) BigInteger.ONE else it }
            val s = if (d.signum() < 0) BigInteger.ONE.negate() else BigInteger.ONE
            return Q(n / g * s, d / g * s)
        }

        /** A decimal or `a/b` text; null if it is neither. */
        fun parse(text: String?): Q? {
            val t = text?.trim().orEmpty()
            if (t.isEmpty()) return null
            return try {
                if ('/' in t) {
                    val (a, b) = t.split('/', limit = 2)
                    of(BigInteger(a.trim()), BigInteger(b.trim()))
                } else {
                    val v = BigDecimal(t)
                    if (v.scale() <= 0) {
                        of(v.toBigIntegerExact(), BigInteger.ONE)
                    } else {
                        of(v.unscaledValue(), BigInteger.TEN.pow(v.scale()))
                    }
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}

// ---------------------------------------------------------------- MusicXML reading (R8.1, R8.2)

private class Note(
    val offset: Q,
    val staff: Int,
    val midi: Int,
    val grace: Boolean,
    val tieStop: Boolean,
    val ornament: Boolean,
    val arpeggio: Boolean,
    val voice: String = "1",
    /** R8.4 effective x: default-x + relative-x, each 0 when absent. */
    val x: Double = 0.0,
    val hidden: Boolean = false,
)

private class Measure(
    val number: Int,
) {
    var length: Q = Q.ZERO
    var forward = false
    var backward: Int? = null
    var endingStart: List<Int>? = null
    var endingStop = false
    var segno: String? = null
    var coda: String? = null
    var tocoda: String? = null
    var dacapo = false
    var dalsegno: String? = null
    var fine = false
    val tempos = ArrayList<Pair<Q, Double>>()
    val notes = ArrayList<Note>()
}

private val Element.local: String get() = (localName ?: nodeName).substringAfter(':')

private fun Element.kids(name: String? = null): List<Element> {
    val out = ArrayList<Element>()
    var c = firstChild
    while (c != null) {
        if (c is Element && (name == null || c.local == name)) out += c
        c = c.nextSibling
    }
    return out
}

private fun Element.kid(name: String): Element? = kids(name).firstOrNull()

private fun Element.text(name: String): String? = kid(name)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

private fun Element.descendants(name: String): List<Element> {
    val out = ArrayList<Element>()

    fun walk(e: Element) {
        if (e.local == name) out += e
        for (k in e.kids()) walk(k)
    }
    walk(this)
    return out
}

/** Python's `a or b` for optional strings: an empty value counts as absent. */
private fun String?.or(b: String?): String? = if (isNullOrEmpty()) b else this

private fun partStaves(part: Element): Int = part.descendants("staves").mapNotNull { it.textContent.trim().toIntOrNull() }.maxOrNull() ?: 1

private fun choosePiano(root: Element): Element {
    val parts = root.kids("part")
    if (parts.isEmpty()) throw ScoreRejectedException("the score has no parts")
    parts.firstOrNull { partStaves(it) == 2 }?.let { return it }
    val names = HashMap<String, String>()
    for (sp in root.descendants("score-part")) {
        var label = (sp.text("part-name") ?: "").lowercase()
        for (snd in sp.descendants("instrument-sound")) label += " " + snd.textContent.lowercase()
        names[sp.getAttribute("id")] = label
    }
    return parts.firstOrNull { p ->
        val label = names[p.getAttribute("id")].orEmpty()
        "piano" in label || "keyboard.piano" in label
    } ?: parts.first()
}

private fun readPart(
    part: Element,
    measures: MutableList<Measure>,
    piano: Boolean,
) {
    var divisions = Q.ONE
    var number = 0
    for ((i, m) in part.kids("measure").withIndex()) {
        number = m.getAttribute("number").trim().toIntOrNull() ?: number
        if (i == measures.size) measures += Measure(number)
        val ms = measures[i]
        var cursor = Q.ZERO
        var lastOnset = Q.ZERO
        var longest = Q.ZERO

        fun duration(c: Element) = (Q.parse(c.text("duration")) ?: Q.ZERO) / divisions
        for (c in m.kids()) {
            when (c.local) {
                "attributes" -> Q.parse(c.text("divisions"))?.takeIf { it > Q.ZERO }?.let { divisions = it }
                "backup" -> cursor -= duration(c)
                "forward" -> cursor += duration(c)
                "direction" -> for (s in c.descendants("sound")) readSound(s, ms, cursor)
                "sound" -> readSound(c, ms, cursor)
                "barline" -> readBarline(c, ms)
                "note" -> {
                    val grace = c.kid("grace") != null
                    val chord = c.kid("chord") != null
                    val onset = if (chord) lastOnset else cursor
                    lastOnset = onset
                    if (!grace && !chord) cursor += duration(c)
                    if (piano) readNote(c, onset, grace)?.let { ms.notes += it }
                }
            }
            if (cursor > longest) longest = cursor
        }
        if (longest > ms.length) ms.length = longest
    }
}

private fun readNote(
    c: Element,
    onset: Q,
    grace: Boolean,
): Note? {
    val pitch = c.kid("pitch") ?: return null
    if (c.kid("cue") != null) return null
    val step = STEP_OF[pitch.text("step") ?: "C"] ?: 0
    val alter = Math.rint(pitch.text("alter")?.toDoubleOrNull() ?: 0.0).toInt()
    val octave = pitch.text("octave")?.toIntOrNull() ?: 4
    return Note(
        offset = onset,
        staff = c.text("staff")?.toIntOrNull() ?: 1,
        midi = (octave + 1) * 12 + step + alter,
        grace = grace,
        tieStop = c.kids("tie").any { it.getAttribute("type") == "stop" },
        ornament = c.descendants("ornaments").any { o -> o.kids().any { it.local in ORNAMENT_NAMES } },
        arpeggio = c.descendants("arpeggiate").isNotEmpty(),
        voice = c.text("voice") ?: "1",
        x =
            (c.getAttribute("default-x").trim().toDoubleOrNull() ?: 0.0) +
                (c.getAttribute("relative-x").trim().toDoubleOrNull() ?: 0.0),
        hidden = c.getAttribute("print-object").trim() == "no" || c.text("notehead") == "none",
    )
}

private val STEP_OF = mapOf("C" to 0, "D" to 2, "E" to 4, "F" to 5, "G" to 7, "A" to 9, "B" to 11)
private val ORNAMENT_NAMES =
    setOf(
        "trill-mark",
        "mordent",
        "inverted-mordent",
        "turn",
        "delayed-turn",
        "inverted-turn",
        "delayed-inverted-turn",
        "vertical-turn",
        "inverted-vertical-turn",
        "shake",
        "haydn",
    )

private fun readSound(
    s: Element,
    ms: Measure,
    cursor: Q,
) {
    fun mark(name: String): String? {
        if (!s.hasAttribute(name)) return null
        val v = s.getAttribute(name).trim()
        return if (v.lowercase() == "no") null else v
    }
    s.getAttribute("tempo").takeIf { it.isNotEmpty() }?.trim()?.toDoubleOrNull()?.let { bpm ->
        if (bpm > 0 &&
            !bpm.isFinite()
        ) {
            throw ScoreRejectedException("measure ${ms.number}: tempo ${s.getAttribute("tempo").trim().take(12)}… cannot be represented")
        }
        if (bpm > 0 && ms.tempos.none { it.first == cursor }) ms.tempos += cursor to bpm
    }
    ms.segno = ms.segno.or(mark("segno"))
    ms.coda = ms.coda.or(mark("coda"))
    ms.tocoda = ms.tocoda.or(mark("tocoda"))
    ms.dalsegno = ms.dalsegno.or(mark("dalsegno"))
    ms.dacapo = ms.dacapo || mark("dacapo") != null
    ms.fine = ms.fine || mark("fine") != null
}

private fun readBarline(
    b: Element,
    ms: Measure,
) {
    b.kid("repeat")?.let { rep ->
        when (rep.getAttribute("direction")) {
            "forward" -> ms.forward = true
            "backward" -> if (ms.backward == null) ms.backward = rep.getAttribute("times").trim().toIntOrNull() ?: 0
        }
    }
    b.kid("ending")?.let { end ->
        when (end.getAttribute("type")) {
            "start" ->
                if (ms.endingStart == null) {
                    ms.endingStart =
                        end
                            .getAttribute("number")
                            .replace(',', ' ')
                            .split(' ')
                            .mapNotNull { it.trim().toIntOrNull() }
                }
            "stop", "discontinue" -> ms.endingStop = true
        }
    }
}

// ---------------------------------------------------------------- Performance order (R8.3)

private class Ending(
    val first: Int,
    val last: Int,
    val numbers: List<Int>,
    var final: Boolean,
)

private class Group(
    val first: Int,
    val last: Int,
    val spans: List<Ending>,
)

private class Repeat(
    val start: Int,
    val extent: Int,
)

private class Frame(
    val repeat: Repeat,
    var passes: Int,
)

private fun endings(ms: List<Measure>): Map<Int, Ending> {
    val spans = ArrayList<Ending>()
    var i = 0
    while (i < ms.size) {
        val e = ms[i].endingStart
        if (e == null) {
            i++
            continue
        }
        var j = i
        while (j + 1 < ms.size && !ms[j].endingStop && ms[j + 1].endingStart == null) j++
        spans += Ending(i, j, e, true)
        i = j + 1
    }
    for (k in 0 until spans.size - 1) if (spans[k + 1].first == spans[k].last + 1) spans[k].final = false
    val out = HashMap<Int, Ending>()
    for (s in spans) for (k in s.first..s.last) out[k] = s
    return out
}

private fun groups(
    ms: List<Measure>,
    ends: Map<Int, Ending>,
): Map<Int, Group> {
    val out = HashMap<Int, Group>()
    var i = 0
    while (i < ms.size) {
        val first = ends[i]
        if (first == null) {
            i++
            continue
        }
        val spans = arrayListOf(first)
        while (true) spans += ends[spans.last().last + 1] ?: break
        val g = Group(spans.first().first, spans.last().last, spans)
        for (k in g.first..g.last) out[k] = g
        i = g.last + 1
    }
    return out
}

private fun repeats(
    ms: List<Measure>,
    vg: Map<Int, Group>,
): Pair<Map<Int, Repeat>, Map<Int, Repeat>> {
    val byBack = HashMap<Int, Repeat>()
    val byGroup = HashMap<Int, Repeat>()
    val forwards = ArrayList<Int>()
    var after = 0
    for ((i, m) in ms.withIndex()) {
        if (m.forward) forwards += i
        if (m.backward == null) continue
        val g = vg[i]
        if (g != null && g.first in byGroup) {
            byBack[i] = byGroup.getValue(g.first)
            continue
        }
        val start = if (forwards.isNotEmpty()) forwards.removeAt(forwards.lastIndex) else after
        val r =
            if (g != null && start < g.first) {
                Repeat(start, g.last).also { byGroup[g.first] = it }
            } else {
                Repeat(start, i)
            }
        byBack[i] = r
        if (forwards.isEmpty()) after = r.extent + 1
    }
    for (g in vg.values.distinct().sortedBy { it.first }) {
        if (g.first !in byGroup) throw ScoreRejectedException("measure ${ms[g.first].number}: a volta group without a backward repeat")
    }
    return byBack to byGroup
}

private fun times(
    ms: List<Measure>,
    ends: Map<Int, Ending>,
    i: Int,
): Int {
    val given = ms[i].backward
    if (given != null && given != 0) return given
    return ends[i]?.let { (it.numbers.maxOrNull() ?: 1) + 1 } ?: 2
}

private fun findMark(
    ms: List<Measure>,
    kind: String,
    value: String,
    at: Int,
): Int {
    val marks =
        ms.withIndex().mapNotNull { (j, m) ->
            val v = if (kind == "segno") m.segno else m.coda
            if (v.isNullOrEmpty()) null else j to v
        }
    val exact = marks.filter { it.second == value }.map { it.first }
    if (exact.size == 1) return exact[0]
    if (exact.isEmpty() && marks.size == 1) return marks[0].first
    throw ScoreRejectedException("measure $at: no unambiguous $kind for '$value' (${marks.size} $kind marks)")
}

private fun performanceOrder(ms: List<Measure>): List<Int> {
    val ends = endings(ms)
    val vg = groups(ms, ends)
    val (byBack, byGroup) = repeats(ms, vg)
    val starts = HashMap<Int, MutableList<Repeat>>()
    for (r in byBack.values.distinct()) starts.getOrPut(r.start) { ArrayList() } += r
    for (rs in starts.values) rs.sortByDescending { it.extent }
    val order = ArrayList<Int>()
    val frames = ArrayList<Frame>()
    var jumped = false
    val used = HashSet<Pair<String, Int>>()

    fun enter(j: Int): Int {
        frames.retainAll { it.repeat.start <= j && j <= it.repeat.extent }
        if (!jumped) {
            val active = frames.map { it.repeat }
            for (r in starts[j].orEmpty()) if (active.none { it === r }) frames += Frame(r, 1)
        }
        return j
    }

    fun passes(r: Repeat): Frame = frames.firstOrNull { it.repeat === r } ?: Frame(r, 1).also { frames += it }

    var i = enter(0)
    while (i < ms.size) {
        val g = vg[i]
        if (g != null && g.first == i && !jumped) {
            val k = passes(byGroup.getValue(i)).passes
            if (g.spans.none { k in it.numbers }) {
                throw ScoreRejectedException("measure ${ms[i].number}: no volta for pass $k of its repeat")
            }
        }
        val span = ends[i]
        if (span != null && span.first == i) {
            val k = if (!jumped) passes(byGroup.getValue(vg.getValue(i).first)).passes else 0
            if (!(if (jumped) span.final else k in span.numbers)) {
                i = enter(span.last + 1)
                continue
            }
        }
        if (order.size == PerformanceScore.MAX_MEASURES_PLAYED) {
            throw ScoreRejectedException(
                "measure ${ms[i].number}: the performance order passes ${PerformanceScore.MAX_MEASURES_PLAYED} played measures",
            )
        }
        order += i
        val m = ms[i]
        if (m.backward != null && !jumped) {
            val r = byBack.getValue(i)
            val f = passes(r)
            if (f.passes < times(ms, ends, i)) {
                f.passes++
                i = enter(r.start)
                continue
            }
        }
        if (m.fine && jumped) break
        val tocoda = m.tocoda
        if (tocoda != null && jumped) {
            i = enter(findMark(ms, "coda", tocoda, m.number))
            continue
        }
        if (m.dacapo && used.add("dc" to i)) {
            jumped = true
            i = enter(0)
            continue
        }
        val ds = m.dalsegno
        if (ds != null && used.add("ds" to i)) {
            jumped = true
            i = enter(findMark(ms, "segno", ds, m.number))
            continue
        }
        i = enter(i + 1)
    }
    return order
}

// ---------------------------------------------------------------- Expected events (R8.4-R8.7)

private class Placed(
    val quarter: Q,
    val played: Int,
    val note: Note,
)

private fun build(
    ms: List<Measure>,
    twoStaves: Boolean,
    pianoPartId: String?,
): PerformanceScore {
    val order = performanceOrder(ms)
    val seen = HashMap<Int, Int>()
    val measures = ArrayList<PlayedMeasure>()
    val tempoChanges = ArrayList<Pair<Q, Double>>()
    val notes = ArrayList<Placed>()
    val starts = ArrayList<Q>()
    var q = Q.ZERO
    for (i in order) {
        val m = ms[i]
        val occ = seen.merge(i, 1, Int::plus)!!
        starts += q
        measures += PlayedMeasure(m.number, occ, q.toDouble(), m.length.toDouble(), i)
        for ((off, bpm) in m.tempos.sortedWith(compareBy<Pair<Q, Double>> { it.first }.thenBy { it.second })) tempoChanges += (q + off) to bpm
        for (n in m.notes) notes += Placed(q + n.offset, measures.lastIndex, n)
        q += m.length
    }
    val marked = tempoChanges.firstOrNull()?.second ?: PerformanceScore.DEFAULT_BPM
    val tempoMap = arrayListOf(TempoPoint(0.0, marked))
    for ((at, bpm) in tempoChanges) {
        if (bpm == tempoMap.last().bpm) continue
        if (tempoMap.last().quarter == at.toDouble()) {
            tempoMap[tempoMap.lastIndex] = tempoMap.last().copy(bpm = bpm)
        } else {
            tempoMap += TempoPoint(at.toDouble(), bpm)
        }
    }

    // A tiny tempo can still make the score's length unrepresentable as a schedule, even at the slowest demo speed.
    val totalMs = PerformanceScore.timeMs(tempoMap, q.toDouble())
    if (!totalMs.isFinite() ||
        totalMs / PerformanceScore.MIN_DEMO_SPEED > PerformanceScore.MAX_SCHEDULE_MS
    ) {
        throw ScoreRejectedException("the score's tempo makes its length too long to play")
    }

    fun select(hands: HandSelection) =
        events(notes.filter { (if (twoStaves) it.note.staff else 1) in hands.staves }, measures, starts)
    val linear = order.withIndex().all { (k, i) -> k == i }
    return PerformanceScore(marked, tempoMap, measures, HandSelection.entries.associateWith(::select), linear, pianoPartId)
}

private fun events(
    notes: List<Placed>,
    measures: List<PlayedMeasure>,
    starts: List<Q>,
): List<ExpectedEvent> {
    val byOnset = LinkedHashMap<Q, MutableList<Placed>>()
    val tieEnds = notes.filter { !it.note.grace && it.note.tieStop }.groupBy { Triple(it.quarter, it.note.staff, it.note.midi) }

    // R8.4 shared tie ends: another voice's note drawn on (or hidden under) a held note is part of it, not struck.
    fun sharesTieEnd(p: Placed): Boolean =
        tieEnds[Triple(p.quarter, p.note.staff, p.note.midi)].orEmpty().any { t ->
            t.note.voice != p.note.voice &&
                (p.note.hidden || kotlin.math.abs(t.note.x - p.note.x) <= 0.5)
        }
    for (p in notes) if (!p.note.grace && !p.note.tieStop && !sharesTieEnd(p)) byOnset.getOrPut(p.quarter) { ArrayList() } += p
    val onsets = byOnset.keys.sorted()
    val graces = HashMap<Int, java.util.TreeSet<Int>>()
    for (p in notes) {
        if (!p.note.grace) continue
        val target = onsets.indexOfFirst { it >= p.quarter }
        if (target >= 0) graces.getOrPut(target) { java.util.TreeSet() } += p.note.midi
    }
    return onsets.mapIndexed { k, pq ->
        val group = byOnset.getValue(pq)
        val mi = group.first().played
        val m = measures[mi]
        ExpectedEvent(
            measure = m.measure,
            beat = (pq - starts[mi] + Q.ONE).toDouble(),
            pitches = group.map { it.note.midi }.toSortedSet().toList(),
            quarter = pq.toDouble(),
            occurrence = m.occurrence,
            graces = graces[k]?.toList().orEmpty(),
            ornaments =
                group
                    .filter { it.note.ornament }
                    .map { it.note.midi }
                    .toSortedSet()
                    .toList(),
            arpeggio = group.any { it.note.arpeggio },
            measureIndex = m.index,
        )
    }
}
