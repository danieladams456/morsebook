package com.github.danieladams456.morsebook.app.git

import com.github.danieladams456.morsebook.app.catalog.awaitAndUse
import com.github.danieladams456.morsebook.app.catalog.boundedInputStream
import java.io.IOException
import java.io.InputStream
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal class GitSnapshot(
    val commitSha: String,
    val files: Map<String, ByteArray>,
)

internal data class GitFetchLimits(
    val maxRefsBytes: Int = 64 * 1024,
    val maxTreePackBytes: Int = 1 * 1024 * 1024,
    val maxTreeObjects: Int = 256,
    val maxTreeEntries: Int = 16_384,
    val maxBlobPackBytes: Int = 16 * 1024 * 1024,
    val maxFiles: Int = 4_096,
    val maxFileBytes: Int = 4 * 1024 * 1024,
    val maxTotalFileBytes: Int = 16 * 1024 * 1024,
    val maxDeltaDepth: Int = 64,
) {
    init {
        require(
            maxRefsBytes > 0 &&
                maxTreePackBytes > 0 &&
                maxTreeObjects > 0 &&
                maxTreeEntries > 0 &&
                maxBlobPackBytes > 0 &&
                maxFiles > 0 &&
                maxFileBytes > 0 &&
                maxTotalFileBytes > 0 &&
                maxDeltaDepth > 0,
        ) { "Git fetch limits must be positive" }
    }
}

private val UPLOAD_PACK_REQUEST_MEDIA_TYPE = "application/x-git-upload-pack-request".toMediaType()
private const val UPLOAD_PACK_RESULT_MIME = "application/x-git-upload-pack-result"
private const val GIT_PROTOCOL_V2 = "version=2"

/**
 * Minimal Git Smart HTTP v2 partial-clone client.
 *
 * Fetches only the blobs matching caller-supplied predicates at `HEAD` in three HTTP requests:
 * 1. `ls-refs` (`ref-prefix HEAD`) to resolve the commit SHA.
 * 2. `fetch` (`deepen 1`, `filter blob:none`) to obtain the commit and tree objects.
 * 3. `fetch` (explicit blob `want`s) to download a single packfile with only matched blobs.
 */
internal class GitPartialClient(
    internal val callFactory: Call.Factory,
    private val limits: GitFetchLimits = GitFetchLimits(),
) {
    constructor(
        client: OkHttpClient,
        limits: GitFetchLimits = GitFetchLimits(),
    ) : this(
        callFactory = client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build(),
        limits = limits,
    )

    suspend fun fetchFiles(
        repoUrl: String,
        enterDir: (String) -> Boolean = { true },
        includeFile: (String) -> Boolean,
    ): GitSnapshot {
        val endpoint = uploadPackUrl(repoUrl)

        val commitSha = postUploadPack(
            endpoint = endpoint,
            body = buildPktRequest("ls-refs", listOf("ref-prefix HEAD")),
            wireLimit = limits.maxRefsBytes,
            consume = ::parseLsRefsHead,
        )

        val matchedBlobs = fetchMatchedBlobs(endpoint, commitSha, enterDir, includeFile)
        if (matchedBlobs.isEmpty()) return GitSnapshot(commitSha, emptyMap())

        val uniqueShas = matchedBlobs.values.toSortedSet()
        val blobRequest = buildPktRequest(
            command = "fetch",
            args = buildList(uniqueShas.size + 3) {
                add("no-progress")
                add("ofs-delta")
                for (sha in uniqueShas) add("want $sha")
                add("done")
            },
        )
        val blobObjects = postUploadPack(
            endpoint = endpoint,
            body = blobRequest,
            wireLimit = packWireLimit(limits.maxBlobPackBytes),
        ) { stream ->
            readPackfile(
                input = stream,
                maxPackBytes = limits.maxBlobPackBytes,
                maxObjects = limits.maxFiles,
                maxObjectBytes = limits.maxFileBytes,
                maxTotalBytes = limits.maxTotalFileBytes,
                maxDeltaDepth = limits.maxDeltaDepth,
            )
        }

        val files = LinkedHashMap<String, ByteArray>(matchedBlobs.size)
        var totalMappedBytes = 0L
        for ((path, sha) in matchedBlobs) {
            val obj = blobObjects[sha]
                ?: throw GitProtocolException("Missing blob $sha for $path")
            if (obj.type != GitObjectType.BLOB) {
                throw GitProtocolException("Expected blob object for $path")
            }
            totalMappedBytes += obj.data.size.toLong()
            if (totalMappedBytes > limits.maxTotalFileBytes.toLong()) {
                throw GitProtocolException("Fetched files exceed total size limit")
            }
            files[path] = obj.data
        }
        return GitSnapshot(commitSha, files)
    }

    private suspend fun fetchMatchedBlobs(
        endpoint: HttpUrl,
        commitSha: String,
        enterDir: (String) -> Boolean,
        includeFile: (String) -> Boolean,
    ): Map<String, String> {
        val treeRequest = buildPktRequest(
            command = "fetch",
            args = listOf(
                "no-progress",
                "ofs-delta",
                "deepen 1",
                "filter blob:none",
                "want $commitSha",
                "done",
            ),
        )
        val treeObjects = postUploadPack(
            endpoint = endpoint,
            body = treeRequest,
            wireLimit = packWireLimit(limits.maxTreePackBytes),
        ) { stream ->
            readPackfile(
                input = stream,
                maxPackBytes = limits.maxTreePackBytes,
                maxObjects = limits.maxTreeObjects,
                maxObjectBytes = limits.maxTreePackBytes,
                maxTotalBytes = (limits.maxTreePackBytes.toLong() * 4L)
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt(),
                maxDeltaDepth = limits.maxDeltaDepth,
            )
        }
        val commitObject = treeObjects[commitSha]
            ?: throw GitProtocolException("Missing HEAD commit $commitSha in tree pack")
        if (commitObject.type != GitObjectType.COMMIT) {
            throw GitProtocolException("Expected commit object for HEAD $commitSha")
        }
        val rootTreeSha = parseCommitTreeSha(commitObject.data)
        return collectMatchingBlobs(
            objects = treeObjects,
            rootTreeSha = rootTreeSha,
            enterDir = enterDir,
            includeFile = includeFile,
            maxTreeEntries = limits.maxTreeEntries,
            maxFiles = limits.maxFiles,
        )
    }

    private fun uploadPackUrl(repoUrl: String): HttpUrl {
        val base = repoUrl.trimEnd('/')
        val parsed = "$base/git-upload-pack".toHttpUrlOrNull()
        require(parsed != null && parsed.isHttps) { "Git repository URL must use HTTPS: $repoUrl" }
        return parsed
    }

    private fun packWireLimit(maxPackBytes: Int): Int {
        val packBytes = maxPackBytes.toLong()
        val headroom = maxOf(65_536L, packBytes / 64L)
        return (packBytes + headroom).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private suspend fun <T> postUploadPack(
        endpoint: HttpUrl,
        body: ByteArray,
        wireLimit: Int,
        consume: (InputStream) -> T,
    ): T {
        val request = Request.Builder()
            .url(endpoint)
            .header("Git-Protocol", GIT_PROTOCOL_V2)
            .header("Accept", UPLOAD_PACK_RESULT_MIME)
            .post(body.toRequestBody(UPLOAD_PACK_REQUEST_MEDIA_TYPE))
            .build()
        return callFactory.newCall(request).awaitAndUse { response ->
            if (response.code != 200) throw IOException("Git repository unavailable (HTTP ${response.code})")
            val contentType = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(java.util.Locale.ROOT)
            if (contentType != null && contentType != UPLOAD_PACK_RESULT_MIME) {
                throw IOException("Unexpected Git content type: $contentType")
            }
            val responseBody = response.body
            val expectedLength = responseBody.contentLength()
            if (expectedLength > wireLimit.toLong()) throw IOException("Git response exceeds limit")
            boundedInputStream(responseBody.byteStream(), wireLimit).use(consume)
        }
    }
}
