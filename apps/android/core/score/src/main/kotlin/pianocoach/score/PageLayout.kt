package pianocoach.score

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory

/** A rectangle on an engraved page, in fractions of the page's width and height (0..1). */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val height: Float get() = bottom - top

    fun union(o: Box) = Box(minOf(left, o.left), minOf(top, o.top), maxOf(right, o.right), maxOf(bottom, o.bottom))
}

/**
 * One system (a line of music) and its measures, keyed by the measure ids Verovio shares with the
 * MEI. [box] spans its staff lines; [drawnTop]..[drawnBottom] is everything drawn for it (slurs,
 * ornaments, ledger lines, dynamics, pedal marks), never reaching into a neighbour's staves (R8.11).
 */
data class SystemLayout(
    val box: Box,
    val measures: Map<String, Box>,
    val drawnTop: Float = box.top,
    val drawnBottom: Float = box.bottom,
)

/**
 * Where the systems and measures are on one Verovio SVG page (AN15), so the screen can highlight
 * the current measure and keep it and the next system in view. Boxes span the staff lines only.
 * [noteIds] are the notes engraved on the page and [noteHeads] where their heads are.
 */
data class PageLayout(
    val aspect: Float,
    val systems: List<SystemLayout>,
    val noteIds: Set<String> = emptySet(),
    val noteHeads: Map<String, Box> = emptyMap(),
) {
    fun systemOf(measureId: String): Int = systems.indexOfFirst { measureId in it.measures }

    /**
     * The note whose head is nearest to ([x], [y]) (fractions of the page), if one is within about a
     * staff space of it, so a finger can pick a note.
     */
    fun noteAt(
        x: Float,
        y: Float,
    ): String? {
        // In page widths, so a distance is the same across and down.
        val py = y / aspect
        return noteHeads.entries
            .mapNotNull { (id, b) ->
                val space = b.height / aspect
                val dx = maxOf(b.left - x, 0f, x - b.right)
                val dy = maxOf(b.top / aspect - py, 0f, py - b.bottom / aspect)
                if (dx > space || dy > space) return@mapNotNull null
                val cx = (b.left + b.right) / 2 - x
                val cy = (b.top + b.bottom) / 2 / aspect - py
                id to cx * cx + cy * cy
            }.minByOrNull { it.second }
            ?.first
    }

    companion object {
        val EMPTY = PageLayout(1f, emptyList())

        internal val TRANSLATE = Regex("""translate\(\s*(-?[\d.]+)[\s,]+(-?[\d.]+)\s*\)""")
        internal val SCALE = Regex("""scale\(\s*(-?[\d.]+)""")
        private val NUMBER = Regex("""-?\d+(?:\.\d+)?""")

        // Relative or one-axis path commands: their numbers are not all x, y positions.
        private val NOT_ABSOLUTE_XY = Regex("[a-zHV]")
        internal val LINE = Regex("""^\s*M\s*(-?[\d.]+)[\s,]+(-?[\d.]+)\s*L\s*(-?[\d.]+)[\s,]+(-?[\d.]+)\s*$""")

        /**
         * Reads a page as Verovio renders it with `svgViewBox`. Anything else throws
         * [IllegalArgumentException] saying why: the screen could not follow the music on it.
         * Streamed (SAX), since a page holds hundreds of kilobytes of SVG (AN35).
         */
        fun parse(svg: String): PageLayout {
            var outer: FloatArray? = null
            var inner: FloatArray? = null
            val systems = ArrayList<Pair<String, LinkedHashMap<String, Box>>>()
            var system: LinkedHashMap<String, Box>? = null
            // Per system: the lowest and highest y drawn, in definition-scale units.
            val drawn = ArrayList<FloatArray>()

            fun mark(y: Float) {
                val d = drawn.lastOrNull() ?: return
                if (y < d[0]) d[0] = y
                if (y > d[1]) d[1] = y
            }
            val notes = HashSet<String>()
            val heads = HashMap<String, Box>()

            // What an element passes to its children; a hidden placeholder passes nothing on.
            class Frame(val x: Float, val y: Float, val measure: String?, val staff: Boolean, val note: String?, val head: Boolean)
            val stack = ArrayList<Frame?>()
            val handler =
                object : DefaultHandler() {
                    override fun startElement(
                        uri: String?,
                        localName: String?,
                        qName: String?,
                        attributes: Attributes,
                    ) {
                        val parent = if (stack.isEmpty()) Frame(0f, 0f, null, false, null, false) else stack.last()
                        if (parent == null) {
                            stack += null
                            return
                        }

                        fun attr(name: String) = attributes.getValue(name).orEmpty()
                        val name = localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()
                        if (stack.isEmpty()) outer = viewBox(attr("viewBox"))
                        var x = parent.x
                        var y = parent.y
                        var m = parent.measure
                        var staff = parent.staff
                        val classes = attr("class").split(' ')
                        if (name == "svg" && "definition-scale" in classes) inner = viewBox(attr("viewBox"))
                        val transform = attr("transform")
                        TRANSLATE.find(transform)?.let {
                            x += it.groupValues[1].toFloat()
                            y += it.groupValues[2].toFloat()
                        }
                        // Hidden placeholders (Verovio's milestones) draw nothing.
                        if ("placeholder" in classes) {
                            stack += null
                            return
                        }
                        if ("system" in classes) {
                            system = LinkedHashMap<String, Box>().also { systems += attr("id") to it }
                            drawn += floatArrayOf(Float.MAX_VALUE, -Float.MAX_VALUE)
                        }
                        if ("measure" in classes) m = attr("id")
                        if ("staff" in classes) staff = true
                        var n = parent.note
                        var head = parent.head
                        if ("note" in classes) {
                            n = attr("id")
                            notes += n
                        }
                        if ("notehead" in classes) head = true
                        if (system != null && inner != null) markDrawn(::attr, name, y, ::mark)
                        val size = inner
                        if (name == "use" && head && n != null && size != null) {
                            // A notehead glyph is about 0.3 em wide and 0.25 em (a staff space) high, em = 1000 units × its scale.
                            val em =
                                1000f * (
                                    SCALE
                                        .find(transform)
                                        ?.groupValues
                                        ?.get(1)
                                        ?.toFloat() ?: 1f
                                )
                            val b = Box(x / size[0], (y - em / 8) / size[1], (x + em * 0.3f) / size[0], (y + em / 8) / size[1])
                            heads[n] = heads[n]?.union(b) ?: b
                        }
                        if (name == "path" && staff && m != null && size != null) {
                            LINE.find(attr("d"))?.let { line ->
                                val (x1, y1, x2, y2) = line.groupValues.drop(1).map { it.toFloat() }
                                if (y1 == y2) {
                                    val b = Box((minOf(x1, x2) + x) / size[0], (y1 + y) / size[1], (maxOf(x1, x2) + x) / size[0], (y1 + y) / size[1])
                                    system?.let { s -> s[m] = s[m]?.union(b) ?: b }
                                }
                            }
                        }
                        stack += Frame(x, y, m, staff, n, head)
                    }

                    override fun endElement(
                        uri: String?,
                        localName: String?,
                        qName: String?,
                    ) {
                        stack.removeAt(stack.lastIndex)
                    }
                }
            try {
                SAXParserFactory
                    .newInstance()
                    .apply {
                        isNamespaceAware = true
                        runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
                    }.newSAXParser()
                    .parse(InputSource(StringReader(svg)), handler)
            } catch (e: Exception) {
                throw IllegalArgumentException("the page is not readable SVG (${e.message})", e)
            }
            val page = requireNotNull(outer) { "the page has no size (viewBox)" }
            val size = inner
            require(size != null) { "the page has no engraving scale (definition-scale viewBox)" }
            val staves =
                systems.indices
                    .filter { systems[it].second.isNotEmpty() }
                    .map { i -> Triple(systems[i].second.values.reduce(Box::union), systems[i].second, drawn[i]) }
            val layouts =
                staves.mapIndexed { k, (box, measures, ys) ->
                    // Never into the neighbours' staves (a slur's control points overshoot what is drawn) nor off the page.
                    val floor = if (k > 0) staves[k - 1].first.bottom else 0f
                    val ceiling = staves.getOrNull(k + 1)?.first?.top ?: 1f
                    val top = (ys[0] / size[1]).coerceAtLeast(floor).coerceAtMost(box.top)
                    val bottom = (ys[1] / size[1]).coerceAtMost(ceiling).coerceAtLeast(box.bottom)
                    SystemLayout(box, measures, top, bottom)
                }
            require(layouts.isNotEmpty()) { "no measures were found on the page" }
            return PageLayout(page[0] / page[1], layouts, notes, heads)
        }

        /**
         * The heights [node] draws at, given its offset [y]: absolute paths (slurs, ties, stems, beams,
         * hairpins), ellipses, rectangles, polygons and glyphs (a `use`, whose em of 1000 units is
         * scaled by its transform, reaching about 3/4 em above its origin and 1/2 em below).
         */
        internal fun markDrawn(
            attr: (String) -> String,
            name: String,
            y: Float,
            mark: (Float) -> Unit,
        ) {
            fun num(a: String) = attr(a).toFloatOrNull() ?: 0f
            when (name) {
                "path" -> {
                    val d = attr("d")
                    if (d.isNotBlank() && !NOT_ABSOLUTE_XY.containsMatchIn(d)) {
                        NUMBER.findAll(d).forEachIndexed { i, m -> if (i % 2 == 1) mark(m.value.toFloat() + y) }
                    }
                }
                "ellipse", "circle" -> {
                    val r = if (name == "circle") num("r") else num("ry")
                    mark(num("cy") + y - r)
                    mark(num("cy") + y + r)
                }
                "rect" -> {
                    mark(num("y") + y)
                    mark(num("y") + y + num("height"))
                }
                "polygon", "polyline" ->
                    NUMBER.findAll(attr("points")).forEachIndexed { i, m -> if (i % 2 == 1) mark(m.value.toFloat() + y) }
                "use" -> {
                    val em =
                        1000f * (
                            SCALE
                                .find(attr("transform"))
                                ?.groupValues
                                ?.get(1)
                                ?.toFloat() ?: 1f
                        )
                    val at = y + num("y")
                    mark(at - 0.75f * em)
                    mark(at + 0.5f * em)
                }
            }
        }

        internal fun viewBox(value: String): FloatArray? =
            value
                .trim()
                .split(Regex("[\\s,]+"))
                .takeIf { it.size == 4 }
                ?.map { it.toFloat() }
                ?.let { floatArrayOf(it[2], it[3]) }
                ?.takeIf { it[0] > 0 && it[1] > 0 }
    }
}
