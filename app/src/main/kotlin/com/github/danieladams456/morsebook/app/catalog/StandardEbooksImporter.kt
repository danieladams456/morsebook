package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.catalog.InvalidEpub
import com.github.danieladams456.morsebook.catalog.readStandardEbook
import com.github.danieladams456.morsebook.catalog.standardEbooksUrl
import java.io.IOException
import morsebook.v1.Book
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.xml.sax.SAXException

internal const val MAX_STANDARD_EBOOKS_PAGE_BYTES = 1024 * 1024
internal const val MAX_STANDARD_EBOOKS_EPUB_BYTES = 64 * 1024 * 1024

internal class StandardEbooksImporter(
    internal val callFactory: Call.Factory,
) : BookImporter {
    constructor(client: OkHttpClient) : this(
        callFactory = client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build(),
    )

    override suspend fun importBook(book: Book): ImportedBook {
        val url = requireNotNull(book.standardEbooksUrl())
        val parsed = requireNotNull(url.toHttpUrlOrNull())
        val page = download(callFactory, url, MAX_STANDARD_EBOOKS_PAGE_BYTES) {
            it.readBytes().decodeToString()
        }
        val prefix = parsed.encodedPath + "/downloads/"
        val path = Regex("""href="(${Regex.escape(prefix)}[a-z0-9_-]+[.]epub)"""")
            .find(page)?.groupValues?.get(1) ?: throw IOException("Compatible EPUB unavailable")
        return fetch(url, path, allowRefresh = true)
    }

    private suspend fun fetch(url: String, path: String, allowRefresh: Boolean): ImportedBook {
        // The site may return a short-lived meta refresh. Only follow it once on the same path.
        var refresh: String? = null
        val edition = download(callFactory, "https://standardebooks.org$path", MAX_STANDARD_EBOOKS_EPUB_BYTES) {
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
        return fetch(url, refresh ?: throw IOException("Missing EPUB"), allowRefresh = false)
    }
}
