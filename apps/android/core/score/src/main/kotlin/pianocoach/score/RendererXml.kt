package pianocoach.score

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/**
 * Prepares the engraver's copy of a MusicXML score. Verovio sizes each part by the staves declared
 * in its first measure and fails on notes for a staff declared later, so every part declares its
 * largest `<staves>` from the start. The original stays the input of [PerformanceScore].
 */
object RendererXml {
    private val ATTRIBUTES_BEFORE_STAVES = setOf("footnote", "level", "divisions", "key", "time")
    private val ATTRIBUTES_BEFORE_CLEF_END = ATTRIBUTES_BEFORE_STAVES + setOf("staves", "part-symbol", "instruments", "clef")

    /** [musicXml] with consistent staff counts; the same string when nothing needed changing. */
    fun prepare(musicXml: String): String {
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                trySet("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
                trySet("http://xml.org/sax/features/external-general-entities", false)
                trySet("http://xml.org/sax/features/external-parameter-entities", false)
                isExpandEntityReferences = false
            }
        val doc =
            try {
                factory.newDocumentBuilder().parse(ByteArrayInputStream(musicXml.toByteArray(Charsets.UTF_8)))
            } catch (_: Exception) {
                return musicXml
            }
        return prepare(doc, musicXml)
    }

    /** [prepare] on [doc], the parsed [musicXml]; it changes [doc] in place. */
    internal fun prepare(
        doc: Document,
        musicXml: String,
    ): String {
        val root = doc.documentElement
        if (root.name != "score-partwise") return musicXml
        var changed = false
        for (part in root.kids("part")) {
            val declared = part.all("staves")
            val counts = declared.mapNotNull { it.textContent.trim().toIntOrNull() }
            val max = counts.maxOrNull() ?: continue
            if (counts.all { it == max } && declared.first().isIn(part.kids("measure").firstOrNull())) continue
            for (s in declared) {
                if (s.textContent.trim() != max.toString()) {
                    s.textContent = max.toString()
                    changed = true
                }
            }
            val first = part.kids("measure").firstOrNull() ?: continue
            val attributes =
                first.kids("attributes").firstOrNull()
                    ?: doc.createElementNS(root.namespaceURI, "attributes").also { first.insertBefore(it, first.firstChild) }
            if (first.all("staves").isEmpty()) {
                val staves = doc.createElementNS(root.namespaceURI, "staves").apply { textContent = max.toString() }
                attributes.insertBefore(staves, attributes.firstChildNotIn(ATTRIBUTES_BEFORE_STAVES))
            }
            // A staff that only appears later starts with the clef it is given there.
            val clefs = part.all("clef")

            fun staffOf(clef: Element) = clef.getAttribute("number").toIntOrNull() ?: 1
            val firstClefs = clefs.filter { it.isIn(first) }.map(::staffOf).toSet()
            for (n in 1..max) {
                if (n in firstClefs) continue
                val later = clefs.firstOrNull { staffOf(it) == n } ?: continue
                attributes.insertBefore(later.cloneNode(true), attributes.firstChildNotIn(ATTRIBUTES_BEFORE_CLEF_END))
            }
            changed = true
        }
        if (!changed) return musicXml
        val out = StringWriter()
        TransformerFactory
            .newInstance()
            .newTransformer()
            .apply { setOutputProperty(OutputKeys.ENCODING, "UTF-8") }
            .transform(DOMSource(doc), StreamResult(out))
        return out.toString()
    }

    private val Element.name: String get() = localName ?: tagName

    private fun Element.firstChildNotIn(names: Set<String>) =
        (0 until childNodes.length).map { childNodes.item(it) }.firstOrNull { it is Element && it.name !in names }

    private fun Element.kids(name: String): List<Element> =
        (0 until childNodes.length).mapNotNull {
            (childNodes.item(it) as? Element)?.takeIf { e ->
                e.name ==
                    name
            }
        }

    private fun Element.all(name: String): List<Element> = getElementsByTagNameNS("*", name).let { l -> (0 until l.length).map { l.item(it) as Element } }

    private fun Element.isIn(ancestor: Element?): Boolean {
        var n = parentNode
        while (n != null) {
            if (n === ancestor) return true
            n = n.parentNode
        }
        return false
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
