package com.github.danieladams456.morsebook.catalog

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import morsebook.v1.Book
import morsebook.v1.Source
import morsebook.v1.SourceType

class StandardEbooksTest {
    private val url = "https://standardebooks.org/ebooks/author/title"

    private fun epub(extra: String = "", nested: String = "") = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            fun file(path: String, text: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            file("META-INF/container.xml", """<container><rootfile full-path="epub/content.opf"/></container>""")
            file("epub/content.opf", """
                <package><metadata><identifier>$url</identifier>
                <meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata>
                <manifest>
                <item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>
                <item id="b" href="b.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine><itemref idref="b"/><itemref idref="a"/></spine></package>
            """)
            file("epub/a.xhtml", "<html><head>$nested<title>Letter</title></head><body><p>Dear Jane,</p></body></html>")
            file("epub/b.xhtml", """$extra<html xmlns:epub="http://www.idpf.org/2007/ops">
                <head><title>A Poem</title></head><body><section epub:type="imprint">Publisher</section>
                <section><h2>Verse</h2><section><p>Hé<em>llo</em><a epub:type="noteref">2</a><br/>
                World</p></section></section></body></html>""")
        }
    }.toByteArray().inputStream()

    @Test fun malformedUtf8ZipEntryNameIsAnInvalidEpub() {
        val bytes = epub().readBytes()
        // The first ZIP local file header is 30 bytes, followed by the UTF-8 filename.
        bytes[30] = 0xff.toByte()
        assertFailsWith<InvalidEpub> { readStandardEbook(bytes.inputStream(), url) }
    }

    @Test fun followsSpineAndPreservesVerseAndNestedHeadings() {
        val result = readStandardEbook(epub(), url)
        assertEquals("2026-01-01T00:00:00Z", result.revision)
        assertEquals(listOf(NormalizedChapter("A Poem", "Verse\n\nHello\nWorld"),
            NormalizedChapter("Letter", "Dear Jane,")), result.chapters)
    }

    @Test fun rejectsDeepNestingEvenOutsideTheChapterBody() {
        val nested = "<div>".repeat(10000) + "</div>".repeat(10000)
        assertFailsWith<IllegalArgumentException> { readStandardEbook(epub(nested = nested), url) }
    }

    @Test fun rejectsOtherEditionsUnsafeXmlAndExcessiveExpansion() {
        assertFailsWith<IllegalArgumentException> { readStandardEbook(epub(), "$url/other") }
        assertFailsWith<IllegalArgumentException> { readStandardEbook(epub("<!DOCTYPE html>"), url) }
        assertFailsWith<IllegalArgumentException> { readStandardEbook(epub(" ".repeat(4194304)), url) }
        assertFails { readStandardEbook("invalid".byteInputStream(), url) }
    }

    @Test fun readsFromFileMapAppliesRevisionOverrideMathAltTextAndEnforcesBounds() {
        val files = mapOf(
            "META-INF/container.xml" to """<container><rootfile full-path="epub/content.opf"/></container>""".toByteArray(),
            "epub/content.opf" to """
                <package><metadata><identifier>$url</identifier>
                <meta property="dcterms:modified">2018-04-14T21:55:37Z</meta></metadata>
                <manifest><item id="a" href="text/a.xhtml" media-type="application/xhtml+xml"/></manifest>
                <spine><itemref idref="a"/></spine></package>
            """.toByteArray(),
            "epub/text/a.xhtml" to """
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:m="http://www.w3.org/1998/Math/MathML">
                <head><title>Math</title></head>
                <body><p>A⸺B⸻C∶D <m:math alttext="x = 1 / 2"><m:mfrac><m:mn>1</m:mn><m:mn>2</m:mn></m:mfrac></m:math></p></body>
                </html>
            """.toByteArray(),
        )
        val sha = "c869b75c7c9c89bb5dcc26cfea1f819dd57709f2"
        val result = readStandardEbook(files, url, revisionOverride = sha)
        assertEquals(sha, result.revision)
        assertEquals(listOf(NormalizedChapter("Math", "A--B---C:D x = 1 / 2")), result.chapters)

        // Blank override falls back to OPF dcterms:modified.
        assertEquals("2018-04-14T21:55:37Z", readStandardEbook(files, url, revisionOverride = "   ").revision)

        // Rejects path traversal and oversized documents.
        assertFailsWith<InvalidEpub> {
            readStandardEbook(files + ("../escape.xhtml" to ByteArray(1)), url)
        }
        assertFailsWith<InvalidEpub> {
            readStandardEbook(files + ("epub/text/big.xhtml" to ByteArray(4 * 1024 * 1024 + 1)), url)
        }
    }

    @Test fun resolvesStandardEbooksSlugUrlAndRepository() {
        fun se(id: String, type: SourceType = SourceType.STANDARD_EBOOKS) = Book.newBuilder()
            .setId("se-1").setTitle("Title")
            .setSource(Source.newBuilder().setType(type).setExternalId(id)).build()

        assertEquals("author/title", se("author/title").standardEbooksSlug())
        assertEquals(url, se("author/title").standardEbooksUrl())
        assertEquals("author_title", se("author/title").standardEbooksRepository())
        assertEquals("a/b/c", se("a/b/c").standardEbooksSlug())
        assertEquals("a_b_c", se("a/b/c").standardEbooksRepository())
        val longSlug = "hans-jakob-christoffel-von-grimmelshausen/the-adventurous-simplicissimus/alfred-thomas-scrope-goodrick"
        assertEquals(
            "hans-jakob-christoffel-von-grimmelshausen_the-adventurous-simplicissimus_alfred-thomas-scrope-goodri",
            se(longSlug).standardEbooksRepository(),
        )
        assertNull(se("author/title", SourceType.PROJECT_GUTENBERG).standardEbooksSlug())
        assertNull(se("author/title", SourceType.PROJECT_GUTENBERG).standardEbooksRepository())
        for (bad in listOf("", "onlyone", "/a/b", "a/b/", "a//b", "A/b")) {
            assertNull(se(bad).standardEbooksSlug(), bad)
            assertNull(se(bad).standardEbooksUrl(), bad)
            assertNull(se(bad).standardEbooksRepository(), bad)
        }
    }
}
