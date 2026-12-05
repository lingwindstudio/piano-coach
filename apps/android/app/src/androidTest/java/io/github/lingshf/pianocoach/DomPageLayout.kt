package io.github.lingshf.pianocoach

import org.w3c.dom.Element
import org.w3c.dom.Node
import pianocoach.score.Box
import pianocoach.score.PageLayout
import pianocoach.score.SystemLayout
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** PageLayout.parse as it was before AN35 (a DOM walk): the oracle the streamed parser must equal. */
object DomPageLayout {
    private val TRANSLATE = Regex("""translate\(\s*(-?[\d.]+)[\s,]+(-?[\d.]+)\s*\)""")
    private val SCALE = Regex("""scale\(\s*(-?[\d.]+)""")
    private val NUMBER = Regex("""-?\d+(?:\.\d+)?""")

    // Relative or one-axis path commands: their numbers are not all x, y positions.
    private val NOT_ABSOLUTE_XY = Regex("[a-zHV]")
    private val LINE = Regex("""^\s*M\s*(-?[\d.]+)[\s,]+(-?[\d.]+)\s*L\s*(-?[\d.]+)[\s,]+(-?[\d.]+)\s*$""")

    /**
     * Reads a page as Verovio renders it with `svgViewBox`. Anything else throws
     * [IllegalArgumentException] saying why: the screen could not follow the music on it.
     */
    fun parse(svg: String): PageLayout {
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            }
        val root =
            try {
                factory.newDocumentBuilder().parse(ByteArrayInputStream(svg.toByteArray(Charsets.UTF_8))).documentElement
            } catch (e: Exception) {
                throw IllegalArgumentException("the page is not readable SVG (${e.message})", e)
            }
        val outer = requireNotNull(viewBox(root)) { "the page has no size (viewBox)" }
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

        fun walk(node: Node, dx: Float, dy: Float, measure: String?, inStaff: Boolean, note: String? = null, inHead: Boolean = false) {
            if (node !is Element) return
            var x = dx
            var y = dy
            var m = measure
            var staff = inStaff
            val name = node.localName ?: node.tagName
            val classes = node.getAttribute("class").split(' ')
            if (name == "svg" && "definition-scale" in classes) inner = viewBox(node)
            TRANSLATE.find(node.getAttribute("transform"))?.let {
                x += it.groupValues[1].toFloat()
                y += it.groupValues[2].toFloat()
            }
            // Hidden placeholders (Verovio's milestones) draw nothing.
            if ("placeholder" in classes) return
            if ("system" in classes) {
                system = LinkedHashMap<String, Box>().also { systems += node.getAttribute("id") to it }
                drawn += floatArrayOf(Float.MAX_VALUE, -Float.MAX_VALUE)
            }
            if ("measure" in classes) m = node.getAttribute("id")
            if ("staff" in classes) staff = true
            var n = note
            var head = inHead
            if ("note" in classes) {
                n = node.getAttribute("id")
                notes += n
            }
            if ("notehead" in classes) head = true
            if (system != null && inner != null) markDrawn(node, name, y, ::mark)
            val size = inner
            if (name == "use" && head && n != null && size != null) {
                // A notehead glyph is about 0.3 em wide and 0.25 em (a staff space) high, em = 1000 units × its scale.
                val em =
                    1000f * (
                        SCALE
                            .find(node.getAttribute("transform"))
                            ?.groupValues
                            ?.get(1)
                            ?.toFloat() ?: 1f
                    )
                val b = Box(x / size[0], (y - em / 8) / size[1], (x + em * 0.3f) / size[0], (y + em / 8) / size[1])
                heads[n] = heads[n]?.union(b) ?: b
            }
            if (name == "path" && staff && m != null && size != null) {
                LINE.find(node.getAttribute("d"))?.let { line ->
                    val (x1, y1, x2, y2) = line.groupValues.drop(1).map { it.toFloat() }
                    if (y1 == y2) {
                        val b = Box((minOf(x1, x2) + x) / size[0], (y1 + y) / size[1], (maxOf(x1, x2) + x) / size[0], (y1 + y) / size[1])
                        system?.let { s -> s[m] = s[m]?.union(b) ?: b }
                    }
                }
            }
            var child = node.firstChild
            while (child != null) {
                walk(child, x, y, m, staff, n, head)
                child = child.nextSibling
            }
        }
        walk(root, 0f, 0f, null, false)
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
        return PageLayout(outer[0] / outer[1], layouts, notes, heads)
    }

    /**
     * The heights [node] draws at, given its offset [y]: absolute paths (slurs, ties, stems, beams,
     * hairpins), ellipses, rectangles, polygons and glyphs (a `use`, whose em of 1000 units is
     * scaled by its transform, reaching about 3/4 em above its origin and 1/2 em below).
     */
    private fun markDrawn(
        node: Element,
        name: String,
        y: Float,
        mark: (Float) -> Unit,
    ) {
        fun num(a: String) = node.getAttribute(a).toFloatOrNull() ?: 0f
        when (name) {
            "path" -> {
                val d = node.getAttribute("d")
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
                NUMBER.findAll(node.getAttribute("points")).forEachIndexed { i, m -> if (i % 2 == 1) mark(m.value.toFloat() + y) }
            "use" -> {
                val em =
                    1000f * (
                        SCALE
                            .find(node.getAttribute("transform"))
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

    private fun viewBox(e: Element): FloatArray? =
        e
            .getAttribute("viewBox")
            .trim()
            .split(Regex("[\\s,]+"))
            .takeIf { it.size == 4 }
            ?.map { it.toFloat() }
            ?.let { floatArrayOf(it[2], it[3]) }
            ?.takeIf { it[0] > 0 && it[1] > 0 }
}
