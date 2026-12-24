package com.github.danieladams456.morsebook.app.catalog

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class GutenbergCatalogTest {
    @Test fun downloadAcceptsBomIndentationAndCrLfAndStripsEnvelopeDuringImport() {
        val text = "\uFEFF\t*** START OF THIS PROJECT GUTENBERG EBOOK Alice ***\r\n" +
            "Hello world.\r\n  *** END OF THIS PROJECT GUTENBERG EBOOK Alice ***\r\nFooter"
        assertEquals("Hello world.", importResponse(text).chapters.single().text)
    }

    @Test fun htmlWithBogusGutenbergMarkerFailsAtDownload() {
        val html = "<html><body>\r\n*** START OF THIS PROJECT GUTENBERG EBOOK Alice ***\r\nDenied</body></html>"
        assertFailsWith<java.io.IOException> { importResponse(html) }
    }

    private fun importResponse(text: String): ImportedBook {
        val connection = object : HttpURLConnection(URL("https://example.com")) {
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy() = false
            override fun getResponseCode() = 200
            override fun getInputStream() = text.byteInputStream()
        }
        val book = catalogBook(11, "Alice", "Carroll", "")
        return GutenbergImporter { downloadText(connection) }.importBook(book.metadata)
    }

    @Test fun deadlineDisconnectsBlockedReadAndRejectsPartialText() {
        val disconnected = CountDownLatch(1)
        val connection = object : HttpURLConnection(URL("https://example.com")) {
            override fun connect() {}
            override fun usingProxy() = false
            override fun disconnect() = disconnected.countDown()
            override fun getResponseCode() = 200
            override fun getInputStream() = object : InputStream() {
                override fun read(): Int {
                    check(disconnected.await(5, TimeUnit.SECONDS))
                    return -1
                }
            }
        }
        assertFailsWith<SocketTimeoutException> { downloadText(connection, 100) }
    }
}
