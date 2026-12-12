package com.github.danieladams456.morsebook.app.catalog

import android.content.Context
import com.github.danieladams456.morsebook.catalog.ContentSearch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal class GutenbergCatalog(private val context: Context) : ContentSearch {
    override fun search(query: String, limit: Int) = index.search(query, limit)

    private val index by lazy {
        val file = File.createTempFile("catalog-", ".gz", context.cacheDir)
        try {
            context.assets.open("gutenberg.index").use { source ->
                file.outputStream().use { source.copyTo(it) }
            }
            ContentSearch.open(file)
        } finally {
            file.delete()
        }
    }

    fun download(number: Int): String {
        val connection = URL("https://www.gutenberg.org/cache/epub/$number/pg$number.txt")
            .openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            if (connection.responseCode != 200) throw IOException("Plain text unavailable")
            val bytes = ByteArrayOutputStream()
            connection.inputStream.use { stream ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (bytes.size() + count > 8 * 1024 * 1024) throw IOException("Book exceeds import limit")
                    bytes.write(buffer, 0, count)
                }
            }
            val text = bytes.toString("UTF-8")
            if (!text.contains(Regex("""(?im)^\*{3}\s*START OF (?:THE|THIS) PROJECT GUTENBERG"""))) {
                throw IOException("Unrecognized Gutenberg text")
            }
            return text
        } finally {
            connection.disconnect()
        }
    }
}
