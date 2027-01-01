package com.github.danieladams456.morsebook.catalog

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

data class StandardEdition(val chapters: List<NormalizedChapter>, val revision: String?)

class InvalidEpub(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

private inline fun requireEpub(valid: Boolean, message: () -> String = { "Invalid EPUB" }) {
    if (!valid) throw InvalidEpub(message())
}

private fun List<Element>.onlyElement() = singleOrNull() ?: throw InvalidEpub("Expected one element")

private const val MIB = 1024 * 1024
private const val MAX_EPUB_ENTRIES = 4096
private const val MAX_EPUB_EXPANDED_BYTES = 128 * MIB
private const val MAX_EPUB_RETAINED_BYTES = 16 * MIB
private const val MAX_EPUB_DOCUMENT_BYTES = 4 * MIB

private fun requireSafeRelativePath(path: String) {
    requireEpub(path.isNotEmpty() && !path.startsWith('/') && '\\' !in path && ".." !in path.split('/'))
}

// Keep only reading documents in memory. Count even discarded images against the expansion limit.
private fun documents(input: InputStream): Map<String, ByteArray> {
    val files = mutableMapOf<String, ByteArray>()
    val seen = mutableSetOf<String>()
    var expanded = 0
    var retained = 0
    val buffer = ByteArray(8192)
    ZipInputStream(input).use { zip ->
        while (true) {
            val entry = try {
                zip.nextEntry
            } catch (failure: ZipException) {
                throw InvalidEpub("Invalid ZIP entry", failure)
            } catch (failure: IllegalArgumentException) {
                // Some runtimes propagate the name decoder's exception without wrapping it.
                throw InvalidEpub("Invalid ZIP entry name", failure)
            } ?: break
            val name = entry.name
            requireEpub(seen.size < MAX_EPUB_ENTRIES && seen.add(name) && ".." !in name.split('/'))
            val keep = name == "META-INF/container.xml" || name.endsWith(".opf") || name.endsWith(".xhtml")
            val output = if (keep) ByteArrayOutputStream() else null
            while (true) {
                val n = zip.read(buffer)
                if (n < 0) break
                expanded += n
                requireEpub(expanded <= MAX_EPUB_EXPANDED_BYTES) { "EPUB too large" }
                if (output != null) {
                    retained += n
                    requireEpub(retained <= MAX_EPUB_RETAINED_BYTES && output.size() + n <= MAX_EPUB_DOCUMENT_BYTES) {
                        "EPUB text too large"
                    }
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

fun readStandardEbook(input: InputStream, canonicalUrl: String): StandardEdition =
    readStandardEbook(documents(input), canonicalUrl)

fun readStandardEbook(
    files: Map<String, ByteArray>,
    canonicalUrl: String,
    revisionOverride: String? = null,
): StandardEdition {
    requireEpub(files.size <= MAX_EPUB_ENTRIES) { "Too many EPUB documents" }
    var retained = 0L
    for ((name, bytes) in files) {
        requireSafeRelativePath(name)
        requireEpub(bytes.size <= MAX_EPUB_DOCUMENT_BYTES) { "EPUB text too large" }
        retained += bytes.size
        requireEpub(retained <= MAX_EPUB_RETAINED_BYTES) { "EPUB text too large" }
    }
    val scanner = SAXParserFactory.newInstance().newSAXParser()
    val parser = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
    fun xml(path: String): Element {
        requireSafeRelativePath(path)
        val text = (files[path] ?: throw InvalidEpub("Missing EPUB document")).decodeToString(throwOnInvalidSequence = true)
        // Parse the checked characters directly, without encoding sniffing or external DTDs.
        requireEpub("<!DOCTYPE" !in text && "<!ENTITY" !in text)
        // Bound nesting before Android's recursive DOM builder sees any document.
        scanner.parse(InputSource(StringReader(text)), object : DefaultHandler() {
            private var depth = 0
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
                requireEpub(++depth <= 96) { "EPUB XML nested too deeply" }
            }
            override fun endElement(uri: String?, localName: String?, qName: String?) { depth-- }
        })
        return parser.parse(InputSource(StringReader(text))).documentElement
    }
    val path = xml("META-INF/container.xml").elements("rootfile").onlyElement().getAttribute("full-path")
    val opf = xml(path)
    val metadata = opf.elements("metadata").onlyElement()
    requireEpub(metadata.elements("identifier").onlyElement().textContent.trim() == canonicalUrl) { "Wrong edition" }
    val revision = revisionOverride?.trim()?.takeIf { it.isNotEmpty() }
        ?: metadata.elements("meta").firstOrNull { it.getAttribute("property") == "dcterms:modified" }
            ?.textContent?.trim()?.takeIf { it.isNotEmpty() }
    val items = opf.elements("manifest").onlyElement().elements("item")
    val manifest = items.associateBy { it.getAttribute("id") }
    requireEpub(manifest.size == items.size)
    val directory = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
    val visited = mutableSetOf<String>()
    val chapters = opf.elements("spine").onlyElement().elements("itemref").mapNotNull { ref ->
        if (ref.getAttribute("linear") == "no") return@mapNotNull null
        val item = manifest[ref.getAttribute("idref")] ?: throw InvalidEpub("Missing spine item")
        requireEpub(item.getAttribute("media-type") == "application/xhtml+xml")
        val href = item.getAttribute("href")
        requireSafeRelativePath(href)
        requireEpub(visited.add(href))
        chapter(xml(directory + href))
    }
    requireEpub(chapters.isNotEmpty()) { "No playable chapters" }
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
        if (tag == "math") {
            val alt = node.getAttribute("alttext").trim()
            if (alt.isNotEmpty()) {
                text.append(alt.replace(spaces, " "))
                return
            }
        }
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
    visit(html.elements("body").onlyElement())
    val body = normalizeMorseText(text.toString()).replace("\u00ad", "").replace("\u2060", "").replace("\uFEFF", "")
        .lines().joinToString("\n") { it.trim().replace(spaces, " ") }.trim().replace(Regex("\n{3,}"), "\n\n")
    if (!body.contains(Regex("[A-Za-z0-9]"))) return null
    val title = html.elements("title").firstOrNull()?.textContent.orEmpty().trim().replace(spaces, " ")
    return NormalizedChapter(normalizeMorseText(title).ifBlank { body.lineSequence().first().take(120) }, body)
}
