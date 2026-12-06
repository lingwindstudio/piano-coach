package pianocoach.score

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Builds the ordered expected events of a score from Verovio output (rule R1).
 *
 * Inputs are Verovio's timemap JSON (`includeRests: false`, `includeMeasures: true`),
 * the MEI export, and a pitch lookup (the MEI's own, [MeiIndex.pitches]), all produced with
 * `xmlIdSeed: 1`. This class has no Verovio or Android dependency.
 */
object ExpectedEventBuilder {
    /**
     * Facts about one MEI note that R1 needs. [staff] is the hand within the piano part (R8.1): 1 for
     * its upper (or only) staff, 2 for its lower one and 0 for notes of other parts; a cross-staff
     * note (`note@staff` or `chord@staff`) counts for the staff it is drawn on. [grace] marks grace notes.
     */
    data class MeiNote(
        val staff: Int,
        val measureId: String,
        val measureNumber: Int,
        val tieEnd: Boolean,
        val grace: Boolean = false,
    )

    /**
     * The notes, every measure's number by id (also measures without notes) and the measure ids in
     * written order, so the k-th `<measure>` of the MusicXML (R8.2) is `measureOrder[k]`.
     * [together] gives each note in a chord, or under an arpeggio, all the notes written to start
     * with it; Verovio's timemap spreads an arpeggio's notes out (R8.4 keeps them one event).
     * [pitches] holds each note's MIDI pitch as Verovio's `getMIDIValuesForElement` gives it
     * ([meiPitch]), read in the same pass instead of one Verovio lookup per note (AN35).
     */
    data class MeiIndex(
        val notes: Map<String, MeiNote>,
        val measureNumbers: Map<String, Int> = emptyMap(),
        val measureOrder: List<String> = emptyList(),
        val together: Map<String, List<String>> = emptyMap(),
        val pitches: Map<String, Int> = emptyMap(),
        val marks: List<MeiMark> = emptyList(),
        val meterUnits: Map<String, Int> = emptyMap(),
        val articulations: Map<String, Set<String>> = emptyMap(),
    ) {
        /**
         * The pitch of the timemap note [id]. Repeat expansion copies a note as `<id>-rend<N>`, once per
         * level (Verovio's `ExpansionMap`), and the copy keeps the pitch; the nearest written id wins, so a
         * written `foo-rend1` is never read as `foo`. Null when no written note matches.
         */
        fun pitchOf(id: String): Int? {
            var key = id
            while (true) {
                pitches[key]?.let { return it }
                key = EXPANDED_COPY.find(key)?.let { key.substring(0, it.range.first) } ?: return null
            }
        }
    }

    private val EXPANDED_COPY = Regex("-rend\\d+$")

    /** What a performance mark asks of playback (AN36). */
    enum class MarkKind { PEDAL_DOWN, PEDAL_UP, PEDAL_CHANGE, DYNAMIC, CRESCENDO, DIMINUENDO }

    /**
     * A pedal, dynamic or hairpin of the piano, written in [measureId] at MEI `tstamp` (in beats of the
     * measure's meter, from 1) or on note [startId]; a hairpin ends at [tstamp2] (`Xm+B`) or [endId].
     * A dynamic keeps its [text] and the score's own playback [velocity] (`dynam@val`) if it has one.
     */
    data class MeiMark(
        val kind: MarkKind,
        val measureId: String,
        val tstamp: Double? = null,
        val startId: String? = null,
        val tstamp2: String? = null,
        val endId: String? = null,
        val text: String = "",
        val velocity: Int? = null,
    )

    fun build(
        timemapJson: String,
        mei: String,
        hands: HandSelection,
        pitchOf: (noteId: String) -> Int?,
    ): List<ExpectedEvent> = build(parseTimemap(timemapJson), parseMei(mei), hands, pitchOf)

    /** One timemap entry; [tstampMs] and [off] are used by demo playback, [tempo] (BPM) where it is set. */
    data class TimemapEntry(
        val qstamp: Double,
        val on: List<String>,
        val measureOn: String?,
        val tstampMs: Double = 0.0,
        val off: List<String> = emptyList(),
        val tempo: Double? = null,
    )

    /** The score's first marked tempo in quarter notes per minute, 120 if none (R6.1). */
    fun markedBpm(timemap: List<TimemapEntry>): Double =
        timemap.sortedBy { it.qstamp }.firstNotNullOfOrNull { e -> e.tempo?.takeIf { it > 0 } } ?: 120.0

    /**
     * Length in quarters of each measure (by measure number) from the timemap's measure starts; the
     * last measure ends at the timemap's last time. Measures without notes in [mei] are left out.
     */
    fun measureQuarters(
        timemap: List<TimemapEntry>,
        mei: MeiIndex,
    ): Map<Int, Double> {
        val numberOf = mei.notes.values.associate { it.measureId to it.measureNumber }
        val starts = timemap.filter { it.measureOn != null }.distinctBy { it.measureOn }.sortedBy { it.qstamp }
        val end = timemap.maxOfOrNull { it.qstamp } ?: return emptyMap()
        return starts
            .withIndex()
            .mapNotNull { (i, e) ->
                val number = numberOf[e.measureOn] ?: return@mapNotNull null
                val next = starts.getOrNull(i + 1)?.qstamp ?: end
                (number to next - e.qstamp).takeIf { it.second > 0 }
            }.toMap()
    }

    fun parseTimemap(json: String): List<TimemapEntry> =
        Json.parseToJsonElement(json).jsonArray.map { e ->
            val o = e as JsonObject
            TimemapEntry(
                qstamp = o.getValue("qstamp").jsonPrimitive.double,
                on = (o["on"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList(),
                measureOn = o["measureOn"]?.jsonPrimitive?.content,
                tstampMs = o["tstamp"]?.jsonPrimitive?.double ?: 0.0,
                off = (o["off"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList(),
                tempo = o["tempo"]?.jsonPrimitive?.double,
            )
        }

    fun build(
        timemap: List<TimemapEntry>,
        mei: MeiIndex,
        hands: HandSelection,
        pitchOf: (noteId: String) -> Int?,
    ): List<ExpectedEvent> {
        val measureStart = HashMap<String, Double>()
        for (entry in timemap) {
            entry.measureOn?.let { measureStart.putIfAbsent(it, entry.qstamp) }
        }
        val events = ArrayList<ExpectedEvent>()
        for (entry in timemap.sortedBy { it.qstamp }) {
            if (entry.on.isEmpty()) continue
            val ids = ArrayList<String>()
            val pitches = sortedSetOf<Int>()
            var note: MeiNote? = null
            for (id in entry.on) {
                val n = mei.notes[id] ?: continue
                if (n.staff !in hands.staves || n.tieEnd) continue
                val pitch = pitchOf(id) ?: continue
                ids += id
                pitches += pitch
                if (note == null) note = n
            }
            val first = note ?: continue
            val start = measureStart[first.measureId] ?: entry.qstamp
            events +=
                ExpectedEvent(
                    measure = first.measureNumber,
                    beat = entry.qstamp - start + 1.0,
                    pitches = pitches.toList(),
                    quarter = entry.qstamp,
                    noteIds = ids,
                )
        }
        return events
    }

    /**
     * Indexes Verovio's MEI. [pianoPartId] is the MusicXML id of the piano part R8.1 chose (Verovio
     * keeps it as the id of that part's `staffDef` or `staffGrp`); without it the piano is guessed.
     */
    fun parseMei(
        mei: String,
        pianoPartId: String? = null,
    ): MeiIndex {
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                setFeatureSafe("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            }
        val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(mei.toByteArray(Charsets.UTF_8)))
        val piano = pianoStaves(doc.documentElement, pianoPartId)

        // Hand 1 = upper staff, 2 = lower; a piano of one staff (or more than two) is all right hand (R8.1).
        fun hand(n: Int): Int =
            if (piano.size == 2) {
                piano.indexOf(n) + 1
            } else if (n in piano) {
                1
            } else {
                0
            }
        val notes = HashMap<String, MeiNote>()
        val pitches = HashMap<String, Int>()
        val tieEnds = HashSet<String>()
        val measures = HashMap<String, Int>()
        val order = ArrayList<String>()
        var measureIndex = 0
        val groups = HashMap<String, List<String>>()
        val arpeggios = ArrayList<List<String>>()
        val marks = ArrayList<MeiMark>()
        val meterUnits = HashMap<String, Int>()
        val articulations = HashMap<String, MutableSet<String>>()
        var unit = 4

        fun Element.ref(name: String) = getAttribute(name).removePrefix("#").takeIf { it.isNotEmpty() }

        fun Element.onPiano() = getAttribute("staff").split(' ').firstNotNullOfOrNull { it.toIntOrNull() }?.let { hand(it) != 0 } ?: true

        fun mark(
            e: Element,
            kind: MarkKind,
            measureId: String,
            text: String = "",
            velocity: Int? = null,
        ) {
            if (e.onPiano()) {
                marks +=
                    MeiMark(kind, measureId, e.getAttribute("tstamp").toDoubleOrNull(), e.ref("startid"), e.ref("tstamp2"), e.ref("endid"), text, velocity)
            }
        }

        fun articulate(
            ids: List<String>,
            value: String,
        ) = value.split(' ').filter { it.isNotEmpty() }.forEach { a -> ids.forEach { articulations.getOrPut(it) { LinkedHashSet() } += a } }

        fun notesIn(e: Element) = e.getElementsByTagNameNS("*", "note").let { l -> (0 until l.length).mapNotNull { (l.item(it) as Element).xmlId() } }

        fun walk(
            node: Node,
            staff: Int,
            measureId: String,
            measureNumber: Int,
            grace: Boolean = false,
        ) {
            var s = staff
            var g = grace
            var mId = measureId
            var mN = measureNumber
            if (node is Element) {
                when (node.localName ?: node.tagName) {
                    "measure" -> {
                        measureIndex++
                        mId = node.xmlId() ?: "m$measureIndex"
                        mN = node.getAttribute("n").toIntOrNull() ?: measureIndex
                        measures[mId] = mN
                        order += mId
                        meterUnits[mId] = unit
                    }
                    "scoreDef", "staffDef" -> node.getAttribute("meter.unit").toIntOrNull()?.let { unit = it }
                    "meterSig" -> node.getAttribute("unit").toIntOrNull()?.let { unit = it }
                    "pedal" ->
                        when (node.getAttribute("dir")) {
                            "down" -> mark(node, MarkKind.PEDAL_DOWN, mId)
                            "up" -> mark(node, MarkKind.PEDAL_UP, mId)
                            "bounce" -> mark(node, MarkKind.PEDAL_CHANGE, mId)
                        }
                    "dynam" ->
                        mark(
                            node,
                            MarkKind.DYNAMIC,
                            mId,
                            node.textContent.trim(),
                            node.getAttribute("val").toDoubleOrNull()?.let { Math.round(it).toInt() },
                        )
                    "hairpin" ->
                        when (node.getAttribute("form")) {
                            "cres" -> mark(node, MarkKind.CRESCENDO, mId)
                            "dim" -> mark(node, MarkKind.DIMINUENDO, mId)
                        }
                    "artic" -> {
                        val parent = node.parentNode as? Element
                        val ids =
                            when (parent?.let { it.localName ?: it.tagName }) {
                                "note" -> listOfNotNull(parent.xmlId())
                                "chord" -> notesIn(parent)
                                else -> emptyList()
                            }
                        articulate(ids, node.getAttribute("artic"))
                    }
                    "staff" -> s = node.getAttribute("n").toIntOrNull()?.let(::hand) ?: 0
                    "tie" ->
                        node
                            .getAttribute("endid")
                            .removePrefix("#")
                            .takeIf { it.isNotEmpty() }
                            ?.let { tieEnds += it }
                    "chord" -> {
                        node.getAttribute("staff").toIntOrNull()?.let { s = hand(it) }
                        if (node.hasAttribute("grace")) g = true
                        node.xmlId()?.let { id -> groups[id] = notesIn(node) }
                        articulate(notesIn(node), node.getAttribute("artic"))
                    }
                    "arpeg" ->
                        arpeggios +=
                            node
                                .getAttribute("plist")
                                .split(' ')
                                .map { it.trim().removePrefix("#") }
                                .filter { it.isNotEmpty() }
                    "note" ->
                        node.xmlId()?.let { id ->
                            val tieAttr = node.getAttribute("tie")
                            val drawnOn = node.getAttribute("staff").toIntOrNull()?.let(::hand) ?: s
                            notes[id] = MeiNote(drawnOn, mId, mN, tieAttr == "t" || tieAttr == "m", g || node.hasAttribute("grace"))
                            pitches[id] = meiPitch(node)
                            articulate(listOf(id), node.getAttribute("artic"))
                        }
                }
            }
            var child = node.firstChild
            while (child != null) {
                walk(child, s, mId, mN, g)
                child = child.nextSibling
            }
        }
        walk(doc.documentElement, 0, "", 0)
        for (id in tieEnds) notes[id]?.let { notes[id] = it.copy(tieEnd = true) }
        val together = HashMap<String, List<String>>()
        for (members in groups.values) members.forEach { together[it] = members }
        for (plist in arpeggios) {
            val members = plist.flatMap { groups[it] ?: listOf(it) }.distinct()
            members.forEach { together[it] = members }
        }
        return MeiIndex(notes, measures, order, together, pitches, marks, meterUnits, articulations)
    }

    /**
     * A note's MIDI pitch as Verovio 6.4 computes it (`Note::GetMIDIPitch`): `pnum`, else the pitch
     * class of `pname.ges`/`pname` altered by its accidental (gestural before written; a child
     * `accid` before the note's own attributes) in octave `oct.ges`/`oct`; 0 without a pitch.
     */
    internal fun meiPitch(note: Element): Int {
        note.getAttribute("pnum").toIntOrNull()?.let { return it }
        val pname = note.getAttribute("pname.ges").ifEmpty { note.getAttribute("pname") }
        val step = PITCH_CLASS[pname] ?: return 0
        val oct = note.getAttribute("oct.ges").ifEmpty { note.getAttribute("oct") }.toIntOrNull() ?: 0
        val accid =
            (0 until note.childNodes.length)
                .map { note.childNodes.item(it) }
                .firstOrNull { it is Element && (it.localName ?: it.tagName) == "accid" } as Element?
        val ges = accid?.getAttribute("accid.ges")?.takeIf { it.isNotEmpty() } ?: note.getAttribute("accid.ges")
        val written = accid?.getAttribute("accid")?.takeIf { it.isNotEmpty() } ?: note.getAttribute("accid")
        val alter = GESTURAL[ges] ?: WRITTEN[written] ?: 0
        return step + alter + (oct + 1) * 12
    }

    private val PITCH_CLASS = mapOf("c" to 0, "d" to 2, "e" to 4, "f" to 5, "g" to 7, "a" to 9, "b" to 11)
    private val GESTURAL = mapOf("tf" to -3, "ff" to -2, "f" to -1, "n" to 0, "s" to 1, "ss" to 2, "ts" to 3)
    private val WRITTEN =
        mapOf(
            "tf" to -3,
            "ff" to -2,
            "f" to -1,
            "nf" to -1,
            "n" to 0,
            "ns" to 1,
            "s" to 1,
            "ss" to 2,
            "x" to 2,
            "xs" to 3,
            "sx" to 3,
            "ts" to 3,
        )

    /**
     * The MEI staff numbers of the piano part (R8.1): those of [partId] when given and present, else
     * the first staff group of exactly two staves, else the first part labelled piano, else the first
     * staff alone; staves 1 and 2 when the MEI declares none.
     */
    private fun pianoStaves(
        root: Element,
        partId: String?,
    ): List<Int> {
        fun Element.children(name: String) =
            (0 until childNodes.length).mapNotNull { (childNodes.item(it) as? Element)?.takeIf { e -> (e.localName ?: e.tagName) == name } }

        fun all(name: String) =
            root.getElementsByTagNameNS("*", name).let { l -> (0 until l.length).map { l.item(it) as Element } }
        val defs = all("staffDef").mapNotNull { it.getAttribute("n").toIntOrNull() }
        if (defs.isEmpty()) return listOf(1, 2)

        fun staves(e: Element): List<Int> =
            if ((e.localName ?: e.tagName) == "staffDef") {
                listOfNotNull(e.getAttribute("n").toIntOrNull())
            } else {
                e.getElementsByTagNameNS("*", "staffDef").let { l -> (0 until l.length).mapNotNull { (l.item(it) as Element).getAttribute("n").toIntOrNull() } }
            }
        val parts = all("*").filter { (it.localName ?: it.tagName) in setOf("staffDef", "staffGrp") }
        if (partId != null) {
            parts
                .firstOrNull { it.xmlId() == partId }
                ?.let(::staves)
                ?.takeIf { it.isNotEmpty() }
                ?.let { return it }
        }
        all("staffGrp").forEach { g ->
            val staves = g.children("staffDef").mapNotNull { it.getAttribute("n").toIntOrNull() }
            if (staves.size == 2 && g.children("staffGrp").isEmpty()) return staves
        }
        parts
            .firstOrNull { e -> e.children("label").any { "piano" in it.textContent.lowercase() } }
            ?.let(::staves)
            ?.takeIf { it.isNotEmpty() }
            ?.let { return it }
        return listOf(defs.first())
    }

    private fun Element.xmlId(): String? =
        getAttributeNS("http://www.w3.org/XML/1998/namespace", "id").ifEmpty { getAttribute("xml:id") }.ifEmpty { null }

    private fun DocumentBuilderFactory.setFeatureSafe(name: String, value: Boolean) {
        try {
            setFeature(name, value)
        } catch (_: Exception) {
        }
    }

    /** Parses a `{ "noteId": midiPitch }` map, as exported in the fixtures' `verovio/<score>.pitches.json`. */
    fun parsePitchMap(json: String): Map<String, Int> =
        (Json.parseToJsonElement(json) as JsonObject).mapValues {
            it.value.jsonPrimitive.content
                .toInt()
        }
}
