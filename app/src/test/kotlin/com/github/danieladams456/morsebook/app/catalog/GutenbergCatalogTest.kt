package com.github.danieladams456.morsebook.app.catalog

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFailsWith

class GutenbergCatalogTest {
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
