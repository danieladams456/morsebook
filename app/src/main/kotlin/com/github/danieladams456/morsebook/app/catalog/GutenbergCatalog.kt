package com.github.danieladams456.morsebook.app.catalog

import android.content.Context
import com.github.danieladams456.morsebook.catalog.ContentSearch
import java.io.FilterInputStream
import java.io.InputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Timer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.schedule

internal fun openCatalog(context: Context): ContentSearch =
    ContentSearch.open(context.assets.open("catalog.index"))

internal object GutenbergDownloads {
    fun download(number: Int): String {
        val connection = URL("https://www.gutenberg.org/cache/epub/$number/pg$number.txt")
            .openConnection() as HttpURLConnection
        return downloadText(connection)
    }
}

internal fun downloadText(connection: HttpURLConnection, timeoutMillis: Long = 120_000): String {
    val text = download(connection, 8 * 1024 * 1024, timeoutMillis) { it.readBytes().decodeToString() }
    if (!text.contains(Regex("""(?im)^\*{3}\s*START OF (?:THE|THIS) PROJECT GUTENBERG"""))) {
        throw IOException("Unrecognized Gutenberg text")
    }
    return text
}

internal fun <T> download(
    connection: HttpURLConnection,
    limit: Int,
    timeoutMillis: Long = 120_000,
    consume: (InputStream) -> T
): T {
    // A read timeout alone never expires on a connection that keeps trickling data.
    val timer = Timer("Book download deadline", true)
    val expired = AtomicBoolean()
    fun checkDeadline() {
        if (expired.get()) {
            throw SocketTimeoutException("Book download timed out")
        }
    }
    timer.schedule(timeoutMillis) {
        expired.set(true)
        connection.disconnect()
    }
    try {
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        if (connection.responseCode != 200) throw IOException("Book unavailable")
        val stream = object : FilterInputStream(connection.inputStream) {
            var remaining = limit
            private fun counted(n: Int) {
                checkDeadline()
                remaining -= n
                if (remaining < 0) throw IOException("Book exceeds import limit")
            }
            override fun read() = super.read().also { counted(if (it < 0) 0 else 1) }
            override fun read(buffer: ByteArray, off: Int, len: Int) =
                super.read(buffer, off, len).also { counted(it.coerceAtLeast(0)) }
        }
        return stream.use(consume).also { checkDeadline() }
    } finally {
        timer.cancel()
        connection.disconnect()
    }
}
