package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.app.git.RealGitRepo
import com.github.danieladams456.morsebook.app.git.buildPktRequest
import com.github.danieladams456.morsebook.app.git.readRequestBody
import com.github.danieladams456.morsebook.catalog.CatalogBook
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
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
private const val standardRepo = "author_alice"
private const val canonical = "https://standardebooks.org/ebooks/$standardSlug"
internal const val standardUploadPackUrl = "https://github.com/standardebooks/$standardRepo.git/git-upload-pack"

private val recordedFixture: Pair<String, Map<String, ByteArray>> by lazy {
    val files = mapOf(
        "images/cover.source.jpg" to ByteArray(4096) { 0x7F },
        "src/META-INF/container.xml" to
            """<container><rootfile full-path="epub/content.opf"/></container>""".toByteArray(),
        "src/epub/content.opf" to """
            <package><metadata><identifier>$canonical</identifier>
            <meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata>
            <manifest><item id="a" href="text/a.xhtml" media-type="application/xhtml+xml"/>
            <item id="b" href="text/b.xhtml" media-type="application/xhtml+xml"/></manifest>
            <spine><itemref idref="a"/><itemref idref="b"/></spine></package>
        """.toByteArray(),
        "src/epub/text/a.xhtml" to "<html><head><title>One</title></head><body><p>Alice.</p></body></html>".toByteArray(),
        "src/epub/text/b.xhtml" to "<html><head><title>Two</title></head><body><p>Down the rabbit hole.</p></body></html>".toByteArray(),
    )
    RealGitRepo(files).use { repo ->
        val matched = files.keys.filter(::includeStandardEbooksFile).map(repo.fileShas::getValue).toSortedSet()
        val requests = listOf(
            buildPktRequest("ls-refs", listOf("ref-prefix HEAD")),
            buildPktRequest("fetch", listOf("no-progress", "ofs-delta", "deepen 1", "filter blob:none", "want ${repo.headSha}", "done")),
            buildPktRequest("fetch", listOf("no-progress", "ofs-delta") + matched.map { "want $it" } + "done"),
        )
        repo.headSha to requests.associate { it.decodeToString() to repo.uploadPack(it) }
    }
}

internal val fixtureStandardRevision: String get() = recordedFixture.first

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

internal fun fixtureImporter() = ProviderImporter(
    standard = StandardEbooksImporter(fakeCallFactory { request, _ ->
        check(request.url.toString() == standardUploadPackUrl) { "Unexpected request: ${request.url}" }
        fakeResponse(
            request,
            headers = mapOf("Content-Type" to "application/x-git-upload-pack-result"),
            body = fixtureGitResponse(request),
        )
    }),
)

internal fun fixtureGitResponse(request: Request): ByteArray =
    readRequestBody(request).decodeToString().let { body ->
        recordedFixture.second[body] ?: error("Unexpected Git upload-pack request:\n$body")
    }
