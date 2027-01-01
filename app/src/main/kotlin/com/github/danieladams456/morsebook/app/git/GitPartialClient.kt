package com.github.danieladams456.morsebook.app.git

import com.github.danieladams456.morsebook.app.catalog.awaitAndUse
import com.github.danieladams456.morsebook.app.catalog.boundedInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal class GitSnapshot(val commitSha: String, val files: Map<String, ByteArray>)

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
            minOf(
                maxRefsBytes, maxTreePackBytes, maxTreeObjects, maxTreeEntries,
                maxBlobPackBytes, maxFiles, maxFileBytes, maxTotalFileBytes, maxDeltaDepth,
            ) > 0,
        ) { "Git fetch limits must be positive" }
    }
}

private val UPLOAD_PACK_REQUEST_MEDIA_TYPE = "application/x-git-upload-pack-request".toMediaType()
private const val UPLOAD_PACK_RESULT_MIME = "application/x-git-upload-pack-result"
private const val GIT_PROTOCOL_V2 = "version=2"

/**
 * Minimal Git Smart HTTP v2 partial-clone client.
 *
 * Fetches only blobs matching caller predicates at `HEAD` in three HTTP requests:
 * 1. `ls-refs` (`ref-prefix HEAD`) to resolve the commit SHA.
 * 2. `fetch` (`deepen 1`, `filter blob:none`) to obtain commit and tree objects.
 * 3. `fetch` (explicit blob `want`s) to download a single packfile with only matched blobs.
 */
internal class GitPartialClient(
    internal val callFactory: Call.Factory,
    private val limits: GitFetchLimits = GitFetchLimits(),
) {
    constructor(client: OkHttpClient, limits: GitFetchLimits = GitFetchLimits()) : this(
        callFactory = client.newBuilder().followRedirects(false).followSslRedirects(false).build(),
        limits = limits,
    )

    suspend fun fetchFiles(
        repoUrl: String,
        enterDir: (String) -> Boolean = { true },
        includeFile: (String) -> Boolean,
    ): GitSnapshot {
        val endpoint = uploadPackUrl(repoUrl)
        val commitSha = postUploadPack(
            endpoint, buildPktRequest("ls-refs", listOf("ref-prefix HEAD")), limits.maxRefsBytes, ::parseLsRefsHead,
        )
        val matchedBlobs = fetchMatchedBlobs(endpoint, commitSha, enterDir, includeFile)
        if (matchedBlobs.isEmpty()) return GitSnapshot(commitSha, emptyMap())

        val uniqueShas = matchedBlobs.values.toSortedSet()
        val blobArgs = listOf("no-progress", "ofs-delta") + uniqueShas.map { "want $it" } + "done"
        val blobObjects = postPackfile(
            endpoint, blobArgs, limits.maxBlobPackBytes, limits.maxFiles, limits.maxFileBytes, limits.maxTotalFileBytes,
        )

        val files = LinkedHashMap<String, ByteArray>(matchedBlobs.size)
        var totalMappedBytes = 0L
        for ((path, sha) in matchedBlobs) {
            val obj = blobObjects[sha] ?: throw GitProtocolException("Missing blob $sha for $path")
            if (obj.type != GitObjectType.BLOB) throw GitProtocolException("Expected blob object for $path")
            totalMappedBytes += obj.data.size
            if (totalMappedBytes > limits.maxTotalFileBytes) {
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
        val treeArgs = listOf("no-progress", "ofs-delta", "deepen 1", "filter blob:none", "want $commitSha", "done")
        val treeTotal = (limits.maxTreePackBytes.toLong() * 4L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val treeObjects = postPackfile(
            endpoint, treeArgs, limits.maxTreePackBytes, limits.maxTreeObjects, limits.maxTreePackBytes, treeTotal,
        )
        val commit = treeObjects[commitSha] ?: throw GitProtocolException("Missing HEAD commit $commitSha")
        if (commit.type != GitObjectType.COMMIT) throw GitProtocolException("Expected commit for HEAD $commitSha")
        return collectMatchingBlobs(
            treeObjects, parseCommitTreeSha(commit.data), enterDir, includeFile, limits.maxTreeEntries, limits.maxFiles,
        )
    }

    private suspend fun postPackfile(
        endpoint: HttpUrl,
        args: List<String>,
        maxPackBytes: Int,
        maxObjects: Int,
        maxObjectBytes: Int,
        maxTotalBytes: Int,
    ): Map<String, GitObject> = postUploadPack(endpoint, buildPktRequest("fetch", args), packWireLimit(maxPackBytes)) {
        readPackfile(
            SidebandReader(it, maxPackBytes)::readChunk, maxObjects, maxObjectBytes, maxTotalBytes, limits.maxDeltaDepth,
        )
    }

    private fun uploadPackUrl(repoUrl: String): HttpUrl {
        val parsed = "${repoUrl.trimEnd('/')}/git-upload-pack".toHttpUrlOrNull()
        require(parsed != null && parsed.isHttps && parsed.query == null && parsed.fragment == null) {
            "Git repository URL must use HTTPS: $repoUrl"
        }
        return parsed
    }

    private fun packWireLimit(maxPackBytes: Int): Int {
        val packBytes = maxPackBytes.toLong()
        return (packBytes + maxOf(65_536L, packBytes / 64L)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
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
            val contentType = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            if (contentType != null && contentType != UPLOAD_PACK_RESULT_MIME) {
                throw IOException("Unexpected Git content type: $contentType")
            }
            val responseBody = response.body
            if (responseBody.contentLength() > wireLimit) throw IOException("Git response exceeds limit")
            boundedInputStream(responseBody.byteStream(), wireLimit).use(consume)
        }
    }
}
