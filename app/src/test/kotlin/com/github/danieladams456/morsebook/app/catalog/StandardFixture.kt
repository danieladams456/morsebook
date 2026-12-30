package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.catalog.CatalogBook
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import morsebook.v1.Source
import morsebook.v1.SourceType

internal const val standardSlug = "author/alice"
private const val path = "/ebooks/$standardSlug"
private const val canonical = "https://standardebooks.org$path"
private const val epubPath = "$path/downloads/author_alice.epub"

internal fun standardEntry(): CatalogBook {
    val pg = catalogBook(11, "Alice", "Author", "").metadata
    val se = pg.toBuilder().setId("se-alice").setSource(Source.newBuilder()
        .setType(SourceType.STANDARD_EBOOKS).setExternalId(standardSlug)).build()
    return CatalogBook(se, listOf(se, pg))
}

internal fun fixtureImporter() = ProviderImporter(standard = StandardEbooksImporter { url ->
    val bytes = when (url) {
        canonical -> """<a href="$epubPath">Compatible epub</a>""".toByteArray()
        "https://standardebooks.org$epubPath" ->
            """<meta http-equiv="refresh" content="0; url=$epubPath?download-token=123.abc"/>""".toByteArray()
        "https://standardebooks.org$epubPath?download-token=123.abc" -> fixtureEpub()
        else -> error("Unexpected request")
    }
    object : HttpURLConnection(URL(url)) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = 200
        override fun getInputStream() = bytes.inputStream()
    }
})

private fun fixtureEpub() = ByteArrayOutputStream().apply {
    ZipOutputStream(this).use { zip ->
        fun file(name: String, text: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(text.toByteArray())
            zip.closeEntry()
        }
        file("META-INF/container.xml", """<container><rootfile full-path="content.opf"/></container>""")
        file("content.opf", """
            <package><metadata><identifier>$canonical</identifier>
            <meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata>
            <manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>
            <item id="b" href="b.xhtml" media-type="application/xhtml+xml"/></manifest>
            <spine><itemref idref="a"/><itemref idref="b"/></spine></package>
        """)
        file("a.xhtml", "<html><head><title>One</title></head><body><p>Alice.</p></body></html>")
        file("b.xhtml", "<html><head><title>Two</title></head><body><p>Down the rabbit hole.</p></body></html>")
    }
}.toByteArray()
