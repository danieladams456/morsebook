package com.github.danieladams456.morsebook.catalog

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

data class StandardEdition(val chapters: List<NormalizedChapter>, val revision: String?)

private const val MIB = 1024 * 1024

// Keep only reading documents in memory. Count even discarded images against the expansion limit.
private fun documents(input: InputStream): Map<String, ByteArray> {
    val files = mutableMapOf<String, ByteArray>()
    val seen = mutableSetOf<String>()
    var expanded = 0
    var retained = 0
    val buffer = ByteArray(8192)
    ZipInputStream(input).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            val name = entry.name
            require(seen.size < 4096 && seen.add(name) && ".." !in name.split('/'))
            val keep = name == "META-INF/container.xml" || name.endsWith(".opf") || name.endsWith(".xhtml")
            val output = if (keep) ByteArrayOutputStream() else null
            while (true) {
                val n = zip.read(buffer)
                if (n < 0) break
                expanded += n
                require(expanded <= 128 * MIB) { "EPUB too large" }
                if (output != null) {
                    retained += n
                    require(retained <= 16 * MIB && output.size() + n <= 4 * MIB) { "EPUB text too large" }
                    output.write(buffer, 0, n)
                }
            }
            if (output != null) files[name] = output.toByteArray()
        }
    }
    return files
}

private fun Element.elements(name: String): List<Element> {
    val nodes = getElementsByTagNameNS("*", name)
    return List(nodes.length) { nodes.item(it) as Element }
}

fun readStandardEbook(input: InputStream, canonicalUrl: String): StandardEdition {
    val files = documents(input)
    val scanner = SAXParserFactory.newInstance().newSAXParser()
    val parser = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
    fun xml(path: String): Element {
        val text = files.getValue(path).decodeToString(throwOnInvalidSequence = true)
        // Parse the checked characters directly, without encoding sniffing or external DTDs.
        require("<!DOCTYPE" !in text && "<!ENTITY" !in text)
        // Bound nesting before Android's recursive DOM builder sees any document.
        scanner.parse(InputSource(StringReader(text)), object : DefaultHandler() {
            private var depth = 0
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
                require(++depth <= 96) { "EPUB XML nested too deeply" }
            }
            override fun endElement(uri: String?, localName: String?, qName: String?) { depth-- }
        })
        return parser.parse(InputSource(StringReader(text))).documentElement
    }
    val path = xml("META-INF/container.xml").elements("rootfile").single().getAttribute("full-path")
    val opf = xml(path)
    val metadata = opf.elements("metadata").single()
    require(metadata.elements("identifier").single().textContent.trim() == canonicalUrl) { "Wrong edition" }
    val revision = metadata.elements("meta").firstOrNull { it.getAttribute("property") == "dcterms:modified" }
        ?.textContent?.trim()?.takeIf { it.isNotEmpty() }
    val items = opf.elements("manifest").single().elements("item")
    val manifest = items.associateBy { it.getAttribute("id") }
    require(manifest.size == items.size)
    val directory = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
    val visited = mutableSetOf<String>()
    val chapters = opf.elements("spine").single().elements("itemref").mapNotNull { ref ->
        if (ref.getAttribute("linear") == "no") return@mapNotNull null
        val item = manifest.getValue(ref.getAttribute("idref"))
        require(item.getAttribute("media-type") == "application/xhtml+xml")
        val href = item.getAttribute("href")
        require(visited.add(href))
        chapter(xml(directory + href))
    }
    require(chapters.isNotEmpty()) { "No playable chapters" }
    return StandardEdition(chapters, revision)
}

private val omitted = setOf("titlepage", "imprint", "copyright-page", "colophon", "endnotes", "endnote",
    "footnote", "footnotes", "noteref", "toc", "loi", "cover", "se:uncopyright", "se:imprint")
private val blocks = setOf("p", "div", "section", "article", "blockquote", "header", "footer", "li",
    "h1", "h2", "h3", "h4", "h5", "h6", "tr", "figcaption", "address", "dt", "dd")
private val spaces = Regex("\\s+")

private fun chapter(html: Element): NormalizedChapter? {
    val text = StringBuilder()
    fun visit(node: Node) {
        if (node.nodeType == Node.TEXT_NODE) {
            text.append(node.nodeValue.replace(spaces, " "))
            return
        }
        if (node !is Element) return
        val tag = node.localName
        val types = node.getAttributeNS("http://www.idpf.org/2007/ops", "type").orEmpty()
        if (tag == "nav" || tag == "script" || tag == "style" || types.split(spaces).any { it in omitted }) return
        if (tag in blocks) text.append("\n\n")
        if (tag == "br") text.append('\n')
        if (tag == "td" || tag == "th") text.append(' ')
        var child = node.firstChild
        while (child != null) {
            visit(child)
            child = child.nextSibling
        }
        if (tag in blocks) text.append("\n\n")
    }
    visit(html.elements("body").single())
    val body = normalizeMorseText(text.toString()).replace("\u00ad", "").replace("\u2060", "")
        .lines().joinToString("\n") { it.trim().replace(spaces, " ") }.trim().replace(Regex("\n{3,}"), "\n\n")
    if (!body.contains(Regex("[A-Za-z0-9]"))) return null
    val title = html.elements("title").firstOrNull()?.textContent.orEmpty().trim().replace(spaces, " ")
    return NormalizedChapter(normalizeMorseText(title).ifBlank { body.lineSequence().first().take(120) }, body)
}
