package com.github.danieladams456.morsebook.app.catalog

import android.content.Context
import com.github.danieladams456.morsebook.catalog.ContentSearch
import com.github.danieladams456.morsebook.catalog.GutenbergBookNormalizer
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal fun openCatalog(context: Context): ContentSearch =
    ContentSearch.open(context.assets.open("catalog.pb.gz"))

internal object GutenbergDownloads {
    fun download(number: Int): String {
        val connection = URL("https://www.gutenberg.org/cache/epub/$number/pg$number.txt")
            .openConnection() as HttpURLConnection
        return downloadText(connection)
    }
}

internal fun downloadText(connection: HttpURLConnection, timeoutMillis: Long = 120_000): String {
    val text = download(connection, 8 * 1024 * 1024, timeoutMillis) { it.readBytes().decodeToString() }
    if (!GutenbergBookNormalizer().hasEnvelope(text)) throw IOException("Unrecognized Gutenberg text")
    return text
}
