package com.github.danieladams456.morsebook.app.catalog

import java.io.FilterInputStream
import java.io.InputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.util.Timer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.schedule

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
