package com.github.danieladams456.morsebook.app.catalog

import android.content.Context
import com.github.danieladams456.morsebook.catalog.ContentSearch
import com.github.danieladams456.morsebook.catalog.GutenbergBookNormalizer
import java.io.IOException
import okhttp3.Call

internal const val MAX_GUTENBERG_BYTES = 8 * 1024 * 1024

internal fun openCatalog(context: Context): ContentSearch =
    ContentSearch.open(context.assets.open("catalog.pb.gz"))

internal class GutenbergDownloads(private val callFactory: Call.Factory) {
    suspend fun download(number: Int): String =
        downloadText(callFactory, "https://www.gutenberg.org/cache/epub/$number/pg$number.txt")
}

internal suspend fun downloadText(callFactory: Call.Factory, url: String): String {
    val text = download(callFactory, url, MAX_GUTENBERG_BYTES) { it.readBytes().decodeToString() }
    if (!GutenbergBookNormalizer().hasEnvelope(text)) throw IOException("Unrecognized Gutenberg text")
    return text
}
