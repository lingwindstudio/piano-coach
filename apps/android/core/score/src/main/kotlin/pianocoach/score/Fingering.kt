package pianocoach.score

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.StringWriter
import java.util.TreeMap
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class FingerHand { RIGHT, LEFT }

/** Which suggested fingers are drawn; the user's and the score's own fingering show unless [OFF]. */
enum class FingeringDisplay {
    OFF,

    /** Suggestions only where a phrase starts, after a rest and where the hand moves (thumb-under, crossover, shift). */
    KEY_NOTES,

    /** A suggestion on every note. */
    ALL,
}

/** A suggested finger (docs/fingering.md) for the note at [index] among all the score's `<note>`s. */
data class SuggestedFinger(
    val index: Int,
    val pitch: String,
    val hand: FingerHand,
    val finger: Int,
)

/** The user's own finger for a note, kept with the pitch it was set on; [finger] 0 shows no finger there. */
data class FingerMark(
    val pitch: String,
    val finger: Int,
)

/** A pitched note of a decorated score: its index among all notes, its pitch and the finger shown on it (null for none). */
data class FingeredNote(
    val index: Int,
    val pitch: String,
    val shown: Int?,
)

/**
 * Finger numbers on the score (docs/fingering.md): the user's marks, else the score's own fingering,
 * else a suggestion from simple deterministic rules. Guidance only; nothing is graded.
 */
object Fingering {
    /** The colour of a suggested finger, lighter than the score's black. */
    const val SUGGESTION_COLOR = "#8C8C8C"

    private const val STEPS = "CDEFGAB"
    private val SEMITONES = intArrayOf(0, 2, 4, 5, 7, 9, 11)
    private val RISING_CYCLE = intArrayOf(1, 2, 3, 1, 2, 3, 4)

    /** The suggested finger of every note that gets one, in note order. */
    fun suggest(musicXml: String): List<SuggestedFinger> =
        analyse(parse(musicXml)).filter { it.suggested > 0 }.map { SuggestedFinger(it.index, it.pitch, it.hand, it.suggested) }

    /** The suggestions [FingeringDisplay.KEY_NOTES] draws, in note order. */
    fun keySuggestions(musicXml: String): List<SuggestedFinger> =
        analyse(parse(musicXml)).filter { it.suggested > 0 && it.key }.map { SuggestedFinger(it.index, it.pitch, it.hand, it.suggested) }

    /** The note index of each hand event's outer note (docs/fingering.md), in note order. */
    internal fun outerNotes(musicXml: String): List<Int> = analyse(parse(musicXml)).filter { it.outer }.map { it.index }

    fun decorate(
        musicXml: String,
        marks: Map<Int, FingerMark>,
        show: Boolean,
    ): String = decorate(musicXml, marks, if (show) FingeringDisplay.ALL else FingeringDisplay.OFF)

    /**
     * The score to draw. Every note and measure has an id, so the ids the engraver gives them do not
     * depend on the fingering drawn and a tapped note maps back to its index. Unless [display] is
     * [FingeringDisplay.OFF] pitched notes carry their finger: the user's mark (by note index, if the
     * pitch still matches), else the score's own, else a suggestion in [SUGGESTION_COLOR] (with
     * [FingeringDisplay.KEY_NOTES] only on key notes); right-hand fingers above, left-hand ones below.
     * When off, no fingering is left.
     */
    fun decorate(
        musicXml: String,
        marks: Map<Int, FingerMark>,
        display: FingeringDisplay,
    ): String {
        val doc = parse(musicXml)
        decorateDocument(doc, marks, display)
        return serialize(doc)
    }

    /** [decorate] on a parsed score, in place; a score without fingering drawn off needs no analysis. */
    internal fun decorateDocument(
        doc: Document,
        marks: Map<Int, FingerMark>,
        display: FingeringDisplay,
    ) {
        val show = display != FingeringDisplay.OFF
        ensureIds(doc)
        if (!show && doc.documentElement.all("fingering").isEmpty()) return
        for (n in analyse(doc)) {
            val existing = n.note.all("fingering")
            val own = existing.map { scoreFinger(it.textContent) }.firstOrNull { it > 0 } ?: 0
            for (f in existing) {
                val technical = f.parentNode as Element
                technical.removeChild(f)
                if (technical.elements().isEmpty()) {
                    val notations = technical.parentNode as Element
                    notations.removeChild(technical)
                    if (notations.elements().isEmpty()) notations.parentNode.removeChild(notations)
                }
            }
            if (!show) continue
            val mark = marks[n.index]?.takeIf { it.pitch == n.pitch }
            val (finger, suggested) =
                when {
                    mark != null -> mark.finger to false
                    own > 0 -> own to false
                    display == FingeringDisplay.ALL || n.key -> n.suggested to true
                    else -> 0 to true
                }
            if (finger in 1..5) addFingering(doc, n.note, finger, n.hand, suggested)
        }
    }

    internal fun serialize(doc: Document): String {
        val out = StringWriter()
        TransformerFactory
            .newInstance()
            .newTransformer()
            .apply { setOutputProperty(OutputKeys.ENCODING, "UTF-8") }
            .transform(DOMSource(doc), StreamResult(out))
        return out.toString()
    }

    /** The pitched note with [id] in a [decorate]d score, or null when there is no such note. */
    fun noteOf(
        decoratedXml: String,
        id: String,
    ): FingeredNote? {
        val notes = parse(decoratedXml).documentElement.all("note")
        val i = notes.indexOfFirst { it.getAttribute("id") == id }
        if (i < 0) return null
        val note = notes[i]
        val pitch = note.kid("pitch") ?: return null
        val shown =
            note
                .all("fingering")
                .firstOrNull()
                ?.textContent
                ?.trim()
                ?.toIntOrNull()
        return FingeredNote(i, pitchName(pitch), shown)
    }

    /** The colour of each note's fingering that has one in a [decorate]d score, by note id. */
    fun colors(decoratedXml: String): Map<String, String> {
        if (!decoratedXml.contains("<fingering")) return emptyMap()
        val result = HashMap<String, String>()
        for (note in parse(decoratedXml).documentElement.all("note")) {
            val color =
                note
                    .all("fingering")
                    .firstOrNull()
                    ?.getAttribute("color")
                    .orEmpty()
            val id = note.getAttribute("id")
            if (color.isNotEmpty() && id.isNotEmpty()) result[id] = color
        }
        return result
    }

    /**
     * Paints the fingerings of a Verovio page [svg] in their [colors] (from [colors]); Verovio drops a
     * fingering's colour, so it is set on the `g.fing` it draws with `data-startid` pointing at the note.
     */
    fun colorSvg(
        svg: String,
        colors: Map<String, String>,
    ): String {
        if (colors.isEmpty()) return svg
        // Found by its class rather than by a pattern over every group: a page is hundreds of kilobytes (AN35).
        val out = StringBuilder(svg.length + 1024)
        var copied = 0
        var at = svg.indexOf(FING_CLASS)
        while (at >= 0) {
            val start = svg.lastIndexOf('<', at)
            val end = svg.indexOf('>', at)
            val isGroup =
                start >= 0 &&
                    end > at &&
                    svg.indexOf('>', start) == end &&
                    svg.startsWith("<g", start) &&
                    !svg[start + 2].isWord() &&
                    !svg[at - 1].isWord()
            if (isGroup) {
                val tag = svg.substring(start, end + 1)
                val color =
                    START_ID
                        .find(tag)
                        ?.groupValues
                        ?.get(1)
                        ?.let(colors::get)
                if (color != null && COLOR.matches(color)) {
                    out.append(svg, copied, end).append(" fill=\"$color\" color=\"$color\"")
                    copied = end
                }
            }
            at = svg.indexOf(FING_CLASS, at + FING_CLASS.length)
        }
        return if (copied == 0) svg else out.append(svg, copied, svg.length).toString()
    }

    /** A pitch as in docs/fingering.md: step, then # or b per alter, then octave (C4, F#4, Bb3). */
    fun pitchName(pitch: Element): String {
        val alter =
            (
                pitch
                    .kid("alter")
                    ?.textContent
                    ?.trim()
                    ?.toDoubleOrNull() ?: 0.0
            ).roundToInt()
        val accidental = if (alter > 0) "#".repeat(alter) else "b".repeat(-alter)
        return "${pitch.kid("step")?.textContent?.trim().orEmpty()}$accidental${pitch.kid("octave")?.textContent?.trim().orEmpty()}"
    }

    private class NoteInfo(
        val note: Element,
        val index: Int,
        val pitch: String,
        val hand: FingerHand,
        val diatonic: Int,
        val fingerable: Boolean,
        val midi: Int = 0,
    ) {
        var suggested = 0

        /** Drawn with [FingeringDisplay.KEY_NOTES]. */
        var key = false

        /** The outer note of its hand's event: where a key suggestion would go. */
        var outer = false
    }

    /** The fingerable notes of one hand struck at one onset. */
    private class HandEvent(
        val onset: Long,
    ) {
        val notes = ArrayList<NoteInfo>()
        var phrase = false
    }

    // Every pitched note with its index, pitch and hand; the fingerable ones get their suggestion.
    private fun Char.isWord() = isLetterOrDigit() || this == '_'

    private const val FING_CLASS = "class=\"fing\""
    private val START_ID = Regex("""\bdata-startid="#?([^"]+)"""")
    private val COLOR = Regex("#[0-9A-Fa-f]{6}")

    private fun analyse(doc: Document): List<NoteInfo> {
        val root = doc.documentElement
        val index = HashMap<Element, Int>()
        for (note in root.all("note")) index[note] = index.size
        val all = ArrayList<NoteInfo>()
        for (part in root.kids("part")) {
            val staves = part.all("staves").map { it.textContent.trim().toIntOrNull() ?: 1 }.maxOrNull() ?: 1
            var clefF = false
            val events = mapOf(FingerHand.RIGHT to TreeMap<Long, HandEvent>(), FingerHand.LEFT to TreeMap())
            // Where each hand's pitched notes sound, as (onset, end), to find its rests.
            val sounding = mapOf(FingerHand.RIGHT to ArrayList<LongArray>(), FingerHand.LEFT to ArrayList())
            var furthest = 0L
            for (measure in part.kids("measure")) {
                val start = furthest
                var pos = 0L
                var last = start
                for (el in measure.elements()) {
                    when (el.name) {
                        "attributes" ->
                            for (clef in el.kids("clef").filter { it.getAttribute("number").ifEmpty { "1" } == "1" }) {
                                clefF = clef.kid("sign")?.textContent == "F"
                            }
                        "backup" -> pos -= duration(el)
                        "forward" -> {
                            pos += duration(el)
                            furthest = max(furthest, start + pos)
                        }
                        "note" -> {
                            val onset: Long
                            if (el.kid("chord") != null) {
                                onset = last
                            } else {
                                onset = start + pos
                                last = onset
                                if (el.kid("grace") == null) pos += duration(el)
                            }
                            furthest = max(furthest, start + pos)
                            val pitch = el.kid("pitch") ?: continue
                            val hand =
                                if (staves >= 2) {
                                    if ((el.kid("staff")?.textContent ?: "1").trim() == "1") FingerHand.RIGHT else FingerHand.LEFT
                                } else if (clefF) {
                                    FingerHand.LEFT
                                } else {
                                    FingerHand.RIGHT
                                }
                            val info = NoteInfo(el, index.getValue(el), pitchName(pitch), hand, diatonic(pitch), isFingerable(el), midi(pitch))
                            all += info
                            if (el.kid("grace") == null && el.kid("cue") == null) sounding.getValue(hand) += longArrayOf(onset, onset + duration(el))
                            if (info.fingerable) {
                                val ev = events.getValue(hand).getOrPut(onset) { HandEvent(onset) }
                                ev.notes += info
                                if (el.all("slur").any { it.getAttribute("type") == "start" }) ev.phrase = true
                            }
                        }
                    }
                }
            }
            for ((hand, byOnset) in events) {
                val sign = if (hand == FingerHand.LEFT) -1 else 1
                suggestHand(sign, byOnset.values.map { it.notes })
                markKeyNotes(sign, byOnset.values, sounding.getValue(hand))
            }
        }
        all.sortBy { it.index }
        return all
    }

    private fun suggestHand(
        sign: Int,
        events: Collection<List<NoteInfo>>,
    ) {
        val segment = ArrayList<List<NoteInfo>>()

        fun flush() {
            val fingers = segment(IntArray(segment.size) { sign * segment[it][0].diatonic })
            segment.forEachIndexed { i, ev -> ev.forEach { it.suggested = fingers[i] } }
            segment.clear()
        }
        for (ev in events) {
            val ds = ev.map { sign * it.diatonic }
            if (ds.distinct().size == 1) {
                segment += ev
                continue
            }
            flush()
            val fingers = chord(ds) ?: continue
            ev.forEachIndexed { i, n -> n.suggested = fingers.getValue(ds[i]) }
        }
        flush()
    }

    /**
     * Marks the suggestion of one tone (the outer one) of each key event of a hand: its first, the first
     * after a rest or at a slur start, and where the hand position (the thumb's place) moves.
     */
    private fun markKeyNotes(
        sign: Int,
        events: Collection<HandEvent>,
        sounding: List<LongArray>,
    ) {
        val bySound = sounding.sortedBy { it[0] }
        var next = 0
        var end = Long.MIN_VALUE
        var thumb: Int? = null
        var first = true
        for (ev in events) {
            while (next < bySound.size && bySound[next][0] < ev.onset) end = max(end, bySound[next++][1])
            val fingered = ev.notes.filter { it.suggested > 0 }
            // docs/fingering.md Key notes: events without a suggestion are skipped; the thumb compares with the previous suggested event.
            if (fingered.isEmpty()) continue
            val low = fingered.minBy { sign * it.diatonic }
            val place = sign * low.diatonic - (low.suggested - 1)
            // docs/fingering.md outer note: among notes sharing the outer letter, the higher MIDI pitch (right) or
            // lower (left); an equal pitch keeps note order.
            val outer = fingered.maxWith(compareBy<NoteInfo>({ sign * it.diatonic }, { sign * it.midi }))
            outer.outer = true
            if (first || end < ev.onset || ev.phrase || place != thumb) outer.key = true
            thumb = place
            first = false
        }
    }

    private fun chord(ds: List<Int>): Map<Int, Int>? {
        val distinct = ds.distinct().sorted()
        if (distinct.size > 5) return null
        val d0 = distinct.first()
        val s = distinct.last() - d0
        var prev = 0
        val result = HashMap<Int, Int>()
        for ((i, d) in distinct.withIndex()) {
            var f = if (s <= 4) 1 + (d - d0) else 1 + (8 * (d - d0) + s) / (2 * s)
            f = min(max(f, prev + 1), 5 - (distinct.size - 1 - i))
            result[d] = f
            prev = f
        }
        return result
    }

    private fun rising(n: Int): IntArray {
        val fingers = IntArray(n) { RISING_CYCLE[it % 7] }
        if (n >= 2 && fingers[n - 1] == 1 && fingers[n - 2] in 3..4) fingers[n - 1] = fingers[n - 2] + 1
        return fingers
    }

    // One melodic segment of single-pitch events (mirrored diatonic numbers): scale runs, then hand positions.
    private fun segment(ds: IntArray): IntArray {
        val n = ds.size
        val fingers = IntArray(n)
        val inRun = BooleanArray(n)
        var i = 0
        while (i < n - 1) {
            val step = ds[i + 1] - ds[i]
            var j = i + 1
            if (step == 1 || step == -1) {
                while (j + 1 < n && ds[j + 1] - ds[j] == step) j++
            }
            if ((step == 1 || step == -1) && j - i + 1 >= 6) {
                val run = rising(j - i + 1)
                if (step == -1) run.reverse()
                run.copyInto(fingers, i)
                inRun.fill(true, i, j + 1)
                i = j + 1
            } else {
                i++
            }
        }
        var thumb: Int? = null
        for (k in 0 until n) {
            if (inRun[k]) {
                thumb = if (k + 1 == n || !inRun[k + 1]) ds[k] - (fingers[k] - 1) else null
                continue
            }
            val t = thumb
            if (t == null || ds[k] < t || ds[k] > t + 4) {
                var lo = ds[k]
                var hi = ds[k]
                var m = k + 1
                while (m < n && !inRun[m] && max(hi, ds[m]) - min(lo, ds[m]) <= 4) {
                    lo = min(lo, ds[m])
                    hi = max(hi, ds[m])
                    m++
                }
                thumb = lo
            }
            fingers[k] = 1 + ds[k] - thumb!!
        }
        return fingers
    }

    private fun isFingerable(note: Element): Boolean {
        if (note.kid("pitch") == null || note.kid("grace") != null || note.kid("cue") != null) return false
        val ties = note.kids("tie").map { it.getAttribute("type") }.toSet()
        return !("stop" in ties && "start" !in ties)
    }

    private fun duration(el: Element): Long =
        el
            .kid("duration")
            ?.textContent
            ?.trim()
            ?.toLongOrNull() ?: 0

    private fun midi(pitch: Element): Int {
        val alter =
            (
                pitch
                    .kid("alter")
                    ?.textContent
                    ?.trim()
                    ?.toDoubleOrNull() ?: 0.0
            ).roundToInt()
        val step = SEMITONES[STEPS.indexOf(pitch.kid("step")!!.textContent.trim())]
        return (
            pitch
                .kid("octave")!!
                .textContent
                .trim()
                .toInt() + 1
        ) * 12 + step + alter
    }

    private fun diatonic(pitch: Element): Int =
        pitch
            .kid("octave")!!
            .textContent
            .trim()
            .toInt() * 7 + STEPS.indexOf(pitch.kid("step")!!.textContent.trim())

    // The first finger 1–5 written in a MusicXML <fingering> ("1", "2-1" for a substitution), or 0.
    private fun scoreFinger(text: String): Int =
        text
            .trim()
            .firstOrNull()
            ?.takeIf { it in '1'..'5' }
            ?.let { it - '0' } ?: 0

    private fun addFingering(
        doc: Document,
        note: Element,
        finger: Int,
        hand: FingerHand,
        suggested: Boolean,
    ) {
        val ns = note.namespaceURI
        val fingering = doc.createElementNS(ns, "fingering")
        fingering.setAttribute("placement", if (hand == FingerHand.RIGHT) "above" else "below")
        if (suggested) fingering.setAttribute("color", SUGGESTION_COLOR)
        fingering.textContent = finger.toString()
        val notations =
            note.kid("notations") ?: doc.createElementNS(ns, "notations").also { created ->
                val after = note.elements().firstOrNull { it.name in setOf("lyric", "play", "listen") }
                if (after != null) note.insertBefore(created, after) else note.appendChild(created)
            }
        val technical = notations.kid("technical") ?: doc.createElementNS(ns, "technical").also { notations.appendChild(it) }
        technical.appendChild(fingering)
    }

    // Notes get pcn1, pcn2, … and measures pcm1, pcm2, … where they have no id, skipping ids in use.
    private fun ensureIds(doc: Document) {
        val root = doc.documentElement
        val used = HashSet<String>()
        val everything = root.getElementsByTagName("*")
        for (i in 0 until everything.length) {
            (everything.item(i) as Element).getAttribute("id").takeIf { it.isNotEmpty() }?.let(used::add)
        }
        for ((prefix, name) in listOf("pcn" to "note", "pcm" to "measure")) {
            var next = 0
            for (el in root.all(name).filter { !it.hasAttribute("id") }) {
                var id: String
                do {
                    id = "$prefix${++next}"
                } while (!used.add(id))
                el.setAttribute("id", id)
            }
        }
    }

    internal fun parse(xml: String): Document {
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                trySet("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
                trySet("http://xml.org/sax/features/external-general-entities", false)
                trySet("http://xml.org/sax/features/external-parameter-entities", false)
                isExpandEntityReferences = false
            }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
    }

    private val Element.name: String get() = localName ?: tagName

    private fun Element.elements(): List<Element> = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    private fun Element.kids(name: String): List<Element> = elements().filter { it.name == name }

    private fun Element.kid(name: String): Element? = elements().firstOrNull { it.name == name }

    private fun Element.all(name: String): List<Element> = getElementsByTagNameNS("*", name).let { l -> (0 until l.length).map { l.item(it) as Element } }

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
