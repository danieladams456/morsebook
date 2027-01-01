package com.github.danieladams456.morsebook.app.git

import com.github.danieladams456.morsebook.app.catalog.createHttpClient
import com.github.danieladams456.morsebook.app.catalog.enterStandardEbooksDir
import com.github.danieladams456.morsebook.app.catalog.fakeCallFactory
import com.github.danieladams456.morsebook.app.catalog.fakeResponse
import com.github.danieladams456.morsebook.app.catalog.includeStandardEbooksFile
import com.github.danieladams456.morsebook.app.git.PackSpec.Full
import com.github.danieladams456.morsebook.app.git.PackSpec.OfsDelta
import com.github.danieladams456.morsebook.app.git.PackSpec.RefDelta
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request

class GitPartialClientTest {
    private fun blob(s: String) = GitObject(GitObjectType.BLOB, s.toByteArray())
    private fun blob(b: ByteArray) = GitObject(GitObjectType.BLOB, b)
    private fun GitObject.sha() = gitObjectSha1(type, data)
    private fun delta(from: GitObject, to: GitObject) = makeSimpleDelta(from.data, to.data)
    private fun pack(vararg specs: PackSpec) = buildPackfile(specs.asList())
    private fun tree(vararg entries: Triple<ByteArray, ByteArray, String>) =
        GitObject(GitObjectType.TREE, encodeRawTree(entries.asList()))
    private fun failGit(block: () -> Unit) = assertFailsWith<GitProtocolException> { block() }
    private fun gitResponse(req: Request, body: ByteArray) =
        fakeResponse(req, headers = mapOf("Content-Type" to "application/x-git-upload-pack-result"), body = body)

    private fun parsePack(pack: ByteArray, maxObj: Int = 10, maxBytes: Int = 1024, maxTotal: Int = 1024, depth: Int = 8) =
        readPackfile(pack.inputStream()::read, maxObj, maxBytes, maxTotal, depth)

    private fun parseSideband(bytes: ByteArray, maxPackBytes: Int = 1024) =
        readPackfile(SidebandReader(bytes.inputStream(), maxPackBytes)::readChunk, 10, 1024, 1024, 8)

    private fun parseChunked(pack: ByteArray, maxDepth: Int = 8): Map<String, GitObject> {
        var i = 0
        return readPackfile({ dst -> if (i >= pack.size) -1 else 1.also { dst[0] = pack[i++] } }, 10, 1024, 1024, maxDepth)
    }

    private fun walkTree(
        objs: Map<String, GitObject>, root: String,
        enterDir: (String) -> Boolean = { true }, includeFile: (String) -> Boolean = { true },
    ) = collectMatchingBlobs(objs, root, enterDir, includeFile, maxTreeEntries = 100, maxFiles = 100)

    private fun rawPack(count: Int, trailer: Boolean = true, body: ByteArrayOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().apply {
            write("PACK".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0, 0, 2, 0, 0, 0, count.toByte()))
            body()
        }.toByteArray().let { if (trailer) it + sha1(it) else it }

    @Test fun standardEbooksPredicatesPruneImagesAndMatchExpectedPaths() {
        listOf("src", "src/META-INF", "src/epub", "src/epub/text", "src/epub/images-alt").forEach { assertTrue(enterStandardEbooksDir(it), it) }
        listOf("src/META-INF/nested", "images", "src/epub/images", "src/epub/images/nested").forEach { assertFalse(enterStandardEbooksDir(it), it) }
        listOf("src/META-INF/container.xml", "src/epub/content.opf", "src/epub/toc.xhtml", "src/epub/text/chapter-1.xhtml", "src/epub/a/b/c.xhtml")
            .forEach { assertTrue(includeStandardEbooksFile(it), it) }
        listOf("src/META-INF/other.xml", "src/epub/sub/content.opf", "src/epub/images/cover.svg", "src/epub/images/ignored.xhtml", "src/epub/css/core.css")
            .forEach { assertFalse(includeStandardEbooksFile(it), it) }
    }

    @Test fun fetchFilesDownloadsOnlyMatchedBlobsSupportsDeltasEmptyFilesAndSkipsSymlinks() = runTest {
        val sharedPrefix = "Repeated prose for real git delta compression. ".repeat(64)
        val shared = "Shared text".toByteArray()
        val files = mapOf(
            "images/cover.source.tif" to ByteArray(50_000) { 0x55 },
            "src/epub/images/cover.svg" to ByteArray(20_000) { 0x44 },
            "src/epub/images/ignored.xhtml" to "<html/>".toByteArray(),
            "src/META-INF/container.xml" to "<container/>".toByteArray(),
            "src/epub/content.opf" to "<package>$sharedPrefix A</package>".toByteArray(),
            "src/epub/text/chapter-1.xhtml" to "<package>$sharedPrefix B with extra body</package>".toByteArray(),
            "src/epub/text/chapter-2.xhtml" to shared,
            "src/epub/text/chapter-3.xhtml" to shared,
            "src/epub/text/empty.xhtml" to byteArrayOf(),
        )
        val symlinkTarget = "chapter-1.xhtml"
        val submoduleSha = "1111111111111111111111111111111111111111"
        val url = "https://github.com/standardebooks/example_book.git"

        RealGitRepo(files, mapOf("src/epub/text/link.xhtml" to symlinkTarget), mapOf("src/epub/text/submod" to submoduleSha))
            .use { repo ->
                val reqs = mutableListOf<String>()
                val client = GitPartialClient(
                    fakeCallFactory { req, _ ->
                        assertEquals("POST", req.method)
                        assertEquals("$url/git-upload-pack", req.url.toString())
                        assertEquals("version=2", req.header("Git-Protocol"))
                        assertEquals("application/x-git-upload-pack-result", req.header("Accept"))
                        reqs += readRequestBody(req).decodeToString()
                        gitResponse(req, repo.handleUploadPack(req))
                    },
                    GitFetchLimits(maxTreePackBytes = Int.MAX_VALUE, maxBlobPackBytes = Int.MAX_VALUE),
                )
                val snap = client.fetchFiles(url, ::enterStandardEbooksDir, ::includeStandardEbooksFile)
                assertEquals(3, reqs.size)
                assertEquals(repo.headSha, snap.commitSha)
                assertEquals(
                    setOf(
                        "src/META-INF/container.xml", "src/epub/content.opf", "src/epub/text/chapter-1.xhtml",
                        "src/epub/text/chapter-2.xhtml", "src/epub/text/chapter-3.xhtml", "src/epub/text/empty.xhtml",
                    ),
                    snap.files.keys,
                )
                snap.files.forEach { (p, b) -> assertContentEquals(files.getValue(p), b, p) }
                listOf(
                    repo.fileShas.getValue("images/cover.source.tif"), repo.fileShas.getValue("src/epub/images/cover.svg"),
                    repo.fileShas.getValue("src/epub/images/ignored.xhtml"), blob(symlinkTarget).sha(), submoduleSha,
                ).forEach { assertFalse(it in reqs[2], "Unexpectedly requested $it") }
            }
    }

    @Test fun rejectsHttpErrorsRedirectsCaptiveHtmlAndNonHttpsUrls() = runTest {
        val shared = createHttpClient()
        val derived = GitPartialClient(shared).callFactory as OkHttpClient
        assertFalse(derived.followRedirects)
        assertFalse(derived.followSslRedirects)
        assertEquals(shared.connectionPool, derived.connectionPool)

        val unused = GitPartialClient(fakeCallFactory { _, _ -> error("Should not execute") })
        listOf("http://github.com/standardebooks/a.git", "https://github.com/standardebooks/a.git?x=1", "https://github.com/standardebooks/a.git#frag")
            .forEach { assertFailsWith<IllegalArgumentException>(it) { unused.fetchFiles(it) { p -> p.endsWith(".opf") } } }
        val validUrl = "https://github.com/standardebooks/a.git"
        for (code in listOf(302, 401, 403, 404, 429, 500)) {
            val client = GitPartialClient(fakeCallFactory { req, _ -> fakeResponse(req, code, "err".toByteArray()) })
            assertFailsWith<IOException>("HTTP $code") { client.fetchFiles(validUrl) { it.endsWith(".opf") } }
        }
        val captive = GitPartialClient(fakeCallFactory { req, _ ->
            fakeResponse(req, 200, "<html>Sign in</html>".toByteArray(), mapOf("Content-Type" to "text/html"))
        })
        assertFailsWith<IOException> { captive.fetchFiles(validUrl) { it.endsWith(".opf") } }
    }

    @Test fun rejectsCorruptPackfilesSidebandErrorsAndExceededLimits() = runTest {
        val base = blob("hello world")
        val validPack = pack(Full(base))
        assertEquals(emptyMap(), parsePack(pack()))

        val badChecksum = validPack.copyOf().apply { this[size - 1] = (this[size - 1].toInt() xor 0xFF).toByte() }
        val missingBase = pack(RefDelta(base.sha(), delta(base, blob("other"))))
        listOf(badChecksum, validPack + byteArrayOf(0), missingBase).forEach { failGit { parsePack(it) } }

        val pf = encodePktLine("packfile\n")
        val emptyBand1 = encodeSidebandPkt(1, byteArrayOf())
        val validBand1 = encodeSidebandPkt(1, validPack)
        listOf(
            pf + encodeSidebandPkt(3, "internal error".toByteArray()) + PKT_FLUSH,
            pf + encodeSidebandPkt(4, byteArrayOf(1, 2, 3)) + PKT_FLUSH,
            pf + validBand1 + PKT_DELIM + PKT_FLUSH,
            pf + "0004".toByteArray() + PKT_FLUSH,
            pf + emptyBand1 + PKT_FLUSH,
            encodePktLine("shallow-info\n") + PKT_FLUSH,
            pf + validBand1,
            encodePktLine("ERR access denied\n") + PKT_FLUSH,
            "000g".toByteArray(), "0003".toByteArray(), "00".toByteArray(),
        ).forEach { failGit { parseSideband(it) } }
        failGit { parseLsRefsHead((encodePktLine("ERR denied\n") + PKT_FLUSH).inputStream()) }

        assertEquals(1, parseSideband(pf + emptyBand1 + validBand1 + PKT_FLUSH).size)
        assertEquals(1, parseSideband(pf + validBand1 + "0002".toByteArray()).size)

        val b1 = blob("hello world 1")
        val b2 = blob("hello world 12")
        val chain = pack(Full(base), OfsDelta(0, delta(base, b1)), OfsDelta(1, delta(b1, b2)), OfsDelta(2, delta(b2, blob("hello world 123"))))
        assertEquals(4, parsePack(chain, depth = 3).size)
        failGit { parsePack(chain, depth = 2) }
        failGit { applyDelta(base.data, byteArrayOf(11, 100, 0x90.toByte(), 100), 1024) }

        val shared = ByteArray(60) { 'a'.code.toByte() }
        RealGitRepo(mapOf("src/a.txt" to shared, "src/b.txt" to shared)).use { dupRepo ->
            val tight = GitPartialClient(
                fakeCallFactory { req, _ -> fakeResponse(req, body = dupRepo.handleUploadPack(req)) },
                GitFetchLimits(maxFileBytes = 100, maxTotalFileBytes = 100),
            )
            assertFailsWith<GitProtocolException> { tight.fetchFiles("https://github.com/standardebooks/dup.git") { it.endsWith(".txt") } }
        }
    }

    @Test fun rejectsZlibExpansionBombAndDeltaCopyAmplificationBomb() {
        val zeros = ByteArray(128 * 1024)
        val zlibBomb = buildPackfile(List(4) { i -> Full(blob(zeros.copyOf().apply { this[0] = i.toByte() })) })
        assertTrue(zlibBomb.size < 4096, "Expected tiny compressed bomb pack, got ${zlibBomb.size}")
        failGit { parsePack(zlibBomb, 16, 256 * 1024, 300 * 1024) }

        val base64k = ByteArray(64 * 1024) { (it and 0xFF).toByte() }
        val delta3x = makeCopyDelta(base64k.size, base64k.size * 3, copySize = 0x10000, repeatCount = 3)
        assertTrue(delta3x.size <= 16, "Expected tiny copy delta, got ${delta3x.size}")
        val ampBomb = pack(Full(blob(base64k)), OfsDelta(0, delta3x))
        failGit { parsePack(ampBomb, 16, 256 * 1024, 200 * 1024) }

        val resolved = parsePack(ampBomb, 16, 256 * 1024, 256 * 1024)
        assertEquals(2, resolved.size)
        val expected3x = blob(base64k + base64k + base64k)
        assertContentEquals(expected3x.data, resolved.getValue(expected3x.sha()).data)
        failGit { applyDelta(byteArrayOf(1), makeCopyDelta(1, 512 * 1024 * 1024, 1, 1), maxObjectBytes = 1024) }
    }

    @Test fun allowsWireFramingHeadroomAtExactMaxBlobPackBytesAndTrailingBand2Progress() = runTest {
        val content = "Chapter text at exact pack limit.".toByteArray()
        val blobPack = pack(Full(blob(content)))
        val exactPackBytes = blobPack.size
        val framed = encodeFetchPackResponse(
            blobPack, progress = "Counting objects: 100% (1/1), done.\n",
            trailingProgress = "Total 1 (delta 0), reused 0 (delta 0)\n", chunkSize = 17,
        )
        assertTrue(framed.size > exactPackBytes)

        RealGitRepo(mapOf("src/a.xhtml" to content)).use { repo ->
            suspend fun runWith(limit: Int, step3: ByteArray): GitSnapshot {
                var step = 0
                val client = GitPartialClient(
                    fakeCallFactory { req, _ -> gitResponse(req, if (++step < 3) repo.handleUploadPack(req) else step3) },
                    GitFetchLimits(maxBlobPackBytes = limit),
                )
                return client.fetchFiles("https://github.com/standardebooks/headroom.git") { it == "src/a.xhtml" }
            }

            assertContentEquals(content, runWith(exactPackBytes, framed).files.getValue("src/a.xhtml"))
            assertFailsWith<GitProtocolException> { runWith(exactPackBytes - 1, framed) }
            val trailingErr = encodePktLine("packfile\n") + encodeSidebandPkt(1, blobPack) +
                encodeSidebandPkt(3, "pack aborted late\n".toByteArray()) + PKT_FLUSH
            assertFailsWith<GitProtocolException> { runWith(exactPackBytes, trailingErr) }
            val flood = ByteArrayOutputStream().apply {
                write(encodePktLine("packfile\n"))
                val chunk = ByteArray(4096) { 'p'.code.toByte() }
                repeat(18) { write(encodeSidebandPkt(2, chunk)) }
                write(encodeSidebandPkt(1, blobPack) + PKT_FLUSH)
            }.toByteArray()
            assertFailsWith<IOException> { runWith(exactPackBytes, flood) }
        }
    }

    @Test fun handlesMultiSectionFetchResponsesAndZlibAndOffsetEdgeCases() {
        val base = blob("hello")
        val baseSha = base.sha()
        val pf = encodePktLine("packfile\n")
        val validBand1 = encodeSidebandPkt(1, pack(Full(base)))

        assertEquals("0014command=ls-refs\n0000", buildPktRequest("ls-refs", emptyList()).decodeToString())
        val multiSection = encodePktLine("acknowledgments\n") + encodePktLine("ready\n") + PKT_DELIM +
            encodePktLine("shallow-info\n") + encodePktLine("shallow $baseSha\n") + PKT_DELIM +
            encodePktLine("wanted-refs\n") + encodePktLine("$baseSha HEAD\n") + PKT_DELIM + pf + validBand1 + PKT_FLUSH
        assertContentEquals(base.data, parseSideband(multiSection).getValue(baseSha).data)
        listOf(encodePktLine("shallow-info\n") + pf + validBand1 + PKT_FLUSH, "0004".toByteArray() + pf + validBand1 + PKT_FLUSH)
            .forEach { failGit { parseSideband(it) } }
        fun oneBlob(size: Int, payload: ByteArray, trailer: Boolean = true) = rawPack(1, trailer) {
            writeObjectHeader(this, GitObjectType.BLOB.code, size)
            write(payload)
        }
        val fdict = byteArrayOf(0x78, 0xBB.toByte(), 0, 0, 0, 1)
        assertTrue("dictionary" in failGit { parsePack(oneBlob(1, fdict)) }.message.orEmpty())
        assertTrue("dictionary" in failGit { parseChunked(oneBlob(1, fdict, false)) }.message.orEmpty())

        val validZlib = deflateBytes(base.data)
        val truncAdler = validZlib.copyOf(validZlib.size - 2)
        val corruptAdler = validZlib.copyOf().apply { this[size - 1] = (this[size - 1].toInt() xor 1).toByte() }
        listOf(
            oneBlob(5, truncAdler, false), oneBlob(5, truncAdler, true), oneBlob(5, corruptAdler, true),
            oneBlob(0, deflateBytes("a".toByteArray())), oneBlob(10, validZlib),
        ).forEach { failGit { parsePack(it) } }

        val padded = blob(ByteArray(256) { (it * 31 and 0xFF).toByte() })
        val derived = blob(padded.data + "!".toByteArray())
        assertContentEquals(derived.data, parsePack(pack(Full(padded), OfsDelta(0, delta(padded, derived)))).getValue(derived.sha()).data)
        fun ofsPack(ofs: (Int) -> ByteArray) = rawPack(2) {
            writeObjectHeader(this, GitObjectType.BLOB.code, 5)
            write(validZlib)
            val d = delta(base, blob("hello!"))
            val start = size()
            writeObjectHeader(this, 6, d.size)
            write(ofs(start) + deflateBytes(d))
        }
        assertTrue("Unresolved delta" in failGit { parsePack(ofsPack { byteArrayOf((it - 13).toByte()) }) }.message.orEmpty())
        failGit { parsePack(ofsPack { byteArrayOf(0x80.toByte(), 0x80.toByte(), 0) }) }
    }

    @Test fun resolvesRefDeltasOutOfOrderChainsAndRejectsCycles() {
        val a = blob("alpha base content")
        val b = blob("alpha base content -> beta")
        val c = blob("alpha base content -> beta -> gamma")
        val d = blob("alpha base content -> beta -> gamma -> delta")
        val (ab, bc, cd) = Triple(delta(a, b), delta(b, c), delta(c, d))

        listOf(pack(Full(a), RefDelta(a.sha(), ab)), pack(RefDelta(a.sha(), ab), Full(a)))
            .forEach { assertContentEquals(b.data, parsePack(it).getValue(b.sha()).data) }

        val refOfLaterOfs = pack(RefDelta(b.sha(), bc), Full(a), OfsDelta(1, ab))
        assertContentEquals(c.data, parsePack(refOfLaterOfs, depth = 2).getValue(c.sha()).data)
        failGit { parsePack(refOfLaterOfs, depth = 1) }

        val ofsOfEarlierRef = pack(RefDelta(a.sha(), ab), OfsDelta(0, bc), Full(a))
        val resolved = parsePack(ofsOfEarlierRef, depth = 2)
        assertContentEquals(b.data, resolved.getValue(b.sha()).data)
        assertContentEquals(c.data, resolved.getValue(c.sha()).data)
        failGit { parsePack(ofsOfEarlierRef, depth = 1) }

        // Duplicate SHA at different depths keeps minimum depth for subsequent REF_DELTA chains (both orders).
        listOf(
            pack(Full(a), OfsDelta(0, ab), OfsDelta(1, bc), Full(c), RefDelta(c.sha(), cd)),
            pack(Full(c), Full(a), OfsDelta(1, ab), OfsDelta(2, bc), RefDelta(c.sha(), cd)),
        ).forEach { assertContentEquals(d.data, parsePack(it, depth = 2).getValue(d.sha()).data) }

        val empty = blob(byteArrayOf())
        val streamed = parseChunked(pack(Full(empty), RefDelta(a.sha(), ab), OfsDelta(1, bc), Full(a)), 2)
        assertContentEquals(byteArrayOf(), streamed.getValue(empty.sha()).data)
        assertContentEquals(c.data, streamed.getValue(c.sha()).data)

        listOf(
            pack(RefDelta(b.sha(), delta(b, a)), RefDelta(a.sha(), ab)),
            pack(RefDelta(a.sha(), delta(a, a))),
            pack(RefDelta(b.sha(), delta(b, a)), OfsDelta(0, ab)),
        ).forEach { failGit { parsePack(it) } }
    }

    @Test fun handlesNonUtf8CommitBodyAndRejectsMalformedUtf8InPktLinesAndTrees() = runTest {
        val latin1 = byteArrayOf(0xE9.toByte())
        val nonUtf8Author = "Jos".toByteArray(Charsets.US_ASCII) + latin1 + " <j@e.com> 1700000000 +0000".toByteArray()
        val nonUtf8Body = "Release caf".toByteArray(Charsets.US_ASCII) + latin1 + "\n".toByteArray()

        RealGitRepo(mapOf("src/a.xhtml" to "<html/>".toByteArray()), authorLine = nonUtf8Author, commitMessage = nonUtf8Body)
            .use { repo ->
                val client = GitPartialClient(fakeCallFactory { req, _ -> gitResponse(req, repo.handleUploadPack(req)) })
                val snapshot = client.fetchFiles("https://github.com/standardebooks/latin1.git") { it == "src/a.xhtml" }
                assertEquals(repo.headSha, snapshot.commitSha)
                assertContentEquals("<html/>".toByteArray(), snapshot.files.getValue("src/a.xhtml"))
            }

        val validSha = "0123456789abcdef0123456789abcdef01234567"
        val authorBeforeTree = "author ".toByteArray() + nonUtf8Author + "\ntree $validSha\n\n".toByteArray() + nonUtf8Body
        assertEquals(validSha, parseCommitTreeSha(authorBeforeTree))
        listOf("author Test <t@e> 0 +0000\n\ntree $validSha\n", "tree $validSha \n\n", "tree $validSha\u0000\n\n")
            .forEach { failGit { parseCommitTreeSha(it.toByteArray(Charsets.US_ASCII)) } }

        val badUtf8 = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        failGit { parseLsRefsHead((encodePktLine(badUtf8 + " HEAD\n".toByteArray()) + PKT_FLUSH).inputStream()) }
        failGit { parseSideband(encodePktLine(badUtf8) + encodePktLine("packfile\n") + PKT_FLUSH) }

        val fileMode = "100644".toByteArray()
        val dirMode = "40000".toByteArray()
        fun entry(mode: ByteArray, name: String, sha: String = validSha) = Triple(mode, name.toByteArray(), sha)
        val invalidTrees = listOf(
            tree(Triple(fileMode, badUtf8, validSha)),
            tree(Triple(badUtf8, "ok.xhtml".toByteArray(), validSha)),
            tree(entry(fileMode, "dup.xhtml"), entry(fileMode, "dup.xhtml")),
        ) + listOf(".", "..", "a/b", "a\\b").map { tree(entry(fileMode, it)) }
        invalidTrees.forEach { failGit { walkTree(mapOf(it.sha() to it), it.sha()) } }

        val shaA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val shaB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        listOf(
            mapOf(shaA to tree(entry(dirMode, "sub", shaB)), shaB to tree(entry(dirMode, "back", shaA))),
            mapOf(shaA to tree(entry(dirMode, "self", shaA))),
        ).forEach { failGit { walkTree(it, shaA) } }

        val pruned = tree(entry(dirMode, "images", "ffffffffffffffffffffffffffffffffffffffff"), entry(fileMode, "ok.xhtml"))
        assertEquals(mapOf("ok.xhtml" to validSha), walkTree(mapOf(pruned.sha() to pruned), pruned.sha(), { it != "images" }, { it.endsWith(".xhtml") }))
    }

    @Test fun cancellationCancelsInFlightUploadPackCall() = runTest {
        RealGitRepo(mapOf("src/a.xhtml" to "<html/>".toByteArray())).use { repo ->
            val readStarted = CompletableDeferred<Unit>()
            val canceled = CountDownLatch(1)
            var step = 0
            val client = GitPartialClient(fakeCallFactory(onCancel = { canceled.countDown() }) { req, _ ->
                if (++step < 3) fakeResponse(req, body = repo.handleUploadPack(req))
                else fakeResponse(req, contentLength = -1L, inputStream = {
                    object : InputStream() {
                        override fun read(): Int {
                            readStarted.complete(Unit)
                            check(canceled.await(5, TimeUnit.SECONDS))
                            return -1
                        }
                    }
                })
            })
            val job = async(Dispatchers.IO) { client.fetchFiles("https://github.com/standardebooks/cancel.git") { it.endsWith(".xhtml") } }
            readStarted.await()
            job.cancel()
            assertTrue(canceled.await(5, TimeUnit.SECONDS))
            assertFailsWith<CancellationException> { job.await() }
        }
    }
}
