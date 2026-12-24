package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.catalog.InvalidEpub
import org.xml.sax.SAXException
import com.github.danieladams456.morsebook.catalog.readStandardEbook
import com.github.danieladams456.morsebook.catalog.standardEbooksUrl
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import morsebook.v1.Book

internal class StandardEbooksImporter(
    private val connect: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpURLConnection }
) : BookImporter {
    override fun importBook(book: Book): ImportedBook {
        val url = requireNotNull(book.standardEbooksUrl())
        val page = download(connection(url), 1024 * 1024) { it.readBytes().decodeToString() }
        val prefix = URL(url).path + "/downloads/"
        val path = Regex("""href="(${Regex.escape(prefix)}[a-z0-9_-]+[.]epub)"""")
            .find(page)?.groupValues?.get(1) ?: throw IOException("Compatible EPUB unavailable")
        return fetch(url, path, true)
    }

    private fun connection(url: String) = connect(url).apply { instanceFollowRedirects = false }

    private fun fetch(url: String, path: String, allowRefresh: Boolean): ImportedBook {
        // The site may return a short-lived meta refresh. Only follow it once on the same path.
        var refresh: String? = null
        val edition = download(connection("https://standardebooks.org$path"), 64 * 1024 * 1024) {
            val stream = it.buffered()
            stream.mark(2)
            val zip = stream.read() == 80 && stream.read() == 75
            stream.reset()
            if (zip) {
                try {
                    readStandardEbook(stream, url)
                } catch (failure: InvalidEpub) {
                    throw ConversionFailure(failure.message ?: "Invalid EPUB", failure)
                } catch (failure: SAXException) {
                    throw ConversionFailure("Invalid EPUB XML", failure)
                }
            } else {
                if (!allowRefresh) throw IOException("Expected EPUB after refresh")
                val page = ByteArray(65536)
                var size = 0
                while (size < page.size) {
                    val n = stream.read(page, size, page.size - size)
                    if (n < 0) break
                    size += n
                }
                refresh = Regex("""url=(${Regex.escape(path)}\?download-token=[a-zA-Z0-9._-]+)"""")
                    .find(page.decodeToString(0, size))?.groupValues?.get(1)
                null
            }
        }
        if (edition != null) return ImportedBook(edition.chapters, edition.revision)
        return fetch(url, refresh ?: throw IOException("Missing EPUB"), false)
    }
}
