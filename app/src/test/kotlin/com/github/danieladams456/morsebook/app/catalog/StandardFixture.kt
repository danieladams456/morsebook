package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.catalog.CatalogBook
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import morsebook.v1.Source
import morsebook.v1.SourceType
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.BufferedSource
import okio.Timeout
import okio.buffer
import okio.source

internal const val standardSlug = "author/alice"
private const val path = "/ebooks/$standardSlug"
private const val canonical = "https://standardebooks.org$path"
private const val epubPath = "$path/downloads/author_alice.epub"

internal fun standardEntry(): CatalogBook {
    val pg = catalogBook(11, "Alice", "Author", "").metadata
    val se = pg.toBuilder().setId("se-alice").setSource(Source.newBuilder()
        .setType(SourceType.STANDARD_EBOOKS).setExternalId(standardSlug)).build()
    return CatalogBook(se, listOf(se, pg))
}

internal fun fakeResponse(
    request: Request,
    code: Int = 200,
    body: ByteArray = byteArrayOf(),
    headers: Map<String, String> = emptyMap(),
    contentLength: Long = body.size.toLong(),
    inputStream: (() -> InputStream)? = null,
): Response {
    val contentType = headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
        ?.value?.toMediaTypeOrNull()
    val responseBody = object : ResponseBody() {
        private var cached: BufferedSource? = null
        override fun contentType(): MediaType? = contentType
        override fun contentLength(): Long = contentLength
        override fun source(): BufferedSource = cached ?: (inputStream?.invoke() ?: body.inputStream())
            .source().buffer().also { cached = it }
        override fun close() {
            cached?.close()
        }
    }
    val builder = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("HTTP $code")
        .body(responseBody)
    for ((name, value) in headers) {
        builder.header(name, value)
    }
    return builder.build()
}

internal fun interceptingClient(
    configure: OkHttpClient.Builder.() -> Unit = {},
    handler: (Request, Call) -> Response,
): OkHttpClient = OkHttpClient.Builder()
    .apply(configure)
    .addInterceptor { chain -> handler(chain.request(), chain.call()) }
    .build()

internal fun fakeCallFactory(
    onCancel: () -> Unit = {},
    handler: (Request, Call) -> Response,
): Call.Factory = Call.Factory { request ->
    object : Call {
        private val executed = AtomicBoolean(false)
        private val canceled = AtomicBoolean(false)
        override fun request(): Request = request
        override fun execute(): Response {
            check(executed.compareAndSet(false, true)) { "Already executed" }
            if (canceled.get()) throw IOException("Canceled")
            return handler(request, this)
        }
        override fun enqueue(responseCallback: Callback) {
            check(executed.compareAndSet(false, true)) { "Already executed" }
            if (canceled.get()) {
                responseCallback.onFailure(this, IOException("Canceled"))
                return
            }
            try {
                responseCallback.onResponse(this, handler(request, this))
            } catch (e: IOException) {
                responseCallback.onFailure(this, e)
            }
        }
        override fun cancel() {
            if (canceled.compareAndSet(false, true)) onCancel()
        }
        override fun isExecuted(): Boolean = executed.get()
        override fun isCanceled(): Boolean = canceled.get()
        override fun timeout(): Timeout = Timeout.NONE
        override fun clone(): Call = error("Clone not supported in test fake")
        override fun addEventListener(eventListener: EventListener) = Unit
        override fun <T : Any> tag(type: kotlin.reflect.KClass<T>): T? = null
        override fun <T> tag(type: Class<out T>): T? = null
        override fun <T : Any> tag(type: kotlin.reflect.KClass<T>, computeIfAbsent: () -> T): T = computeIfAbsent()
        override fun <T : Any> tag(type: Class<T>, computeIfAbsent: () -> T): T = computeIfAbsent()
    }
}

internal fun fixtureImporter() = ProviderImporter(standard = StandardEbooksImporter(fakeCallFactory { request, _ ->
    val bytes = when (request.url.toString()) {
        canonical -> """<a href="$epubPath">Compatible epub</a>""".toByteArray()
        "https://standardebooks.org$epubPath" ->
            """<meta http-equiv="refresh" content="0; url=$epubPath?download-token=123.abc"/>""".toByteArray()
        "https://standardebooks.org$epubPath?download-token=123.abc" -> fixtureEpub()
        else -> error("Unexpected request: ${request.url}")
    }
    fakeResponse(request, code = 200, body = bytes)
}))

internal fun fixtureEpubBytes(): ByteArray = fixtureEpub()

private fun fixtureEpub() = ByteArrayOutputStream().apply {
    ZipOutputStream(this).use { zip ->
        fun file(name: String, text: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(text.toByteArray())
            zip.closeEntry()
        }
        file("META-INF/container.xml", """<container><rootfile full-path="content.opf"/></container>""")
        file("content.opf", """
            <package><metadata><identifier>$canonical</identifier>
            <meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata>
            <manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>
            <item id="b" href="b.xhtml" media-type="application/xhtml+xml"/></manifest>
            <spine><itemref idref="a"/><itemref idref="b"/></spine></package>
        """)
        file("a.xhtml", "<html><head><title>One</title></head><body><p>Alice.</p></body></html>")
        file("b.xhtml", "<html><head><title>Two</title></head><body><p>Down the rabbit hole.</p></body></html>")
    }
}.toByteArray()
