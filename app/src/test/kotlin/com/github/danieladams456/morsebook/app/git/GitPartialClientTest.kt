package com.github.danieladams456.morsebook.app.git

import com.github.danieladams456.morsebook.app.catalog.createHttpClient
import com.github.danieladams456.morsebook.app.catalog.enterStandardEbooksDir
import com.github.danieladams456.morsebook.app.catalog.fakeCallFactory
import com.github.danieladams456.morsebook.app.catalog.fakeResponse
import com.github.danieladams456.morsebook.app.catalog.includeStandardEbooksFile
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

class GitPartialClientTest {
    @Test fun standardEbooksPredicatesPruneImagesAndMatchExpectedPaths() {
        assertTrue(enterStandardEbooksDir("src"))
        assertTrue(enterStandardEbooksDir("src/META-INF"))
        assertFalse(enterStandardEbooksDir("src/META-INF/nested"))
        assertTrue(enterStandardEbooksDir("src/epub"))
        assertTrue(enterStandardEbooksDir("src/epub/text"))
        assertTrue(enterStandardEbooksDir("src/epub/images-alt"))
        assertFalse(enterStandardEbooksDir("images"))
        assertFalse(enterStandardEbooksDir("src/epub/images"))
        assertFalse(enterStandardEbooksDir("src/epub/images/nested"))

        assertTrue(includeStandardEbooksFile("src/META-INF/container.xml"))
        assertFalse(includeStandardEbooksFile("src/META-INF/other.xml"))
        assertTrue(includeStandardEbooksFile("src/epub/content.opf"))
        assertFalse(includeStandardEbooksFile("src/epub/sub/content.opf"))
        assertTrue(includeStandardEbooksFile("src/epub/toc.xhtml"))
        assertTrue(includeStandardEbooksFile("src/epub/text/chapter-1.xhtml"))
        assertTrue(includeStandardEbooksFile("src/epub/a/b/c.xhtml"))
        assertFalse(includeStandardEbooksFile("src/epub/images/cover.svg"))
        assertFalse(includeStandardEbooksFile("src/epub/images/ignored.xhtml"))
        assertFalse(includeStandardEbooksFile("src/epub/css/core.css"))
    }

    @Test fun fetchFilesDownloadsOnlyMatchedBlobsSupportsDeltasEmptyFilesAndSkipsSymlinks() = runTest {
        val sharedPrefix = "Repeated prose for real git delta compression. ".repeat(64)
        val sharedContent = "Shared text".toByteArray()
        val files = mapOf(
            "images/cover.source.tif" to ByteArray(50_000) { 0x55 },
            "src/epub/images/cover.svg" to ByteArray(20_000) { 0x44 },
            "src/epub/images/ignored.xhtml" to "<html/>".toByteArray(),
            "src/META-INF/container.xml" to "<container/>".toByteArray(),
            "src/epub/content.opf" to "<package>$sharedPrefix A</package>".toByteArray(),
            "src/epub/text/chapter-1.xhtml" to "<package>$sharedPrefix B with extra body</package>".toByteArray(),
            "src/epub/text/chapter-2.xhtml" to sharedContent,
            "src/epub/text/chapter-3.xhtml" to sharedContent,
            "src/epub/text/empty.xhtml" to byteArrayOf(),
        )
        val symlinkTarget = "chapter-1.xhtml"
        val symlinkTargetSha = gitObjectSha1(GitObjectType.BLOB, symlinkTarget.toByteArray())
        val submoduleSha = "1111111111111111111111111111111111111111"

        RealGitRepo(
            files = files,
            symlinks = mapOf("src/epub/text/link.xhtml" to symlinkTarget),
            submodules = mapOf("src/epub/text/submod" to submoduleSha),
        ).use { repo ->
            val requests = mutableListOf<String>()
            val client = GitPartialClient(
                fakeCallFactory { request, _ ->
                    assertEquals("POST", request.method)
                    assertEquals(
                        "https://github.com/standardebooks/example_book.git/git-upload-pack",
                        request.url.toString(),
                    )
                    assertEquals("version=2", request.header("Git-Protocol"))
                    assertEquals("application/x-git-upload-pack-result", request.header("Accept"))
                    requests += readRequestBody(request).decodeToString()
                    fakeResponse(
                        request = request,
                        code = 200,
                        headers = mapOf("Content-Type" to "application/x-git-upload-pack-result"),
                        body = repo.handleUploadPack(request),
                    )
                },
            )

            val snapshot = client.fetchFiles(
                repoUrl = "https://github.com/standardebooks/example_book.git",
                enterDir = ::enterStandardEbooksDir,
                includeFile = ::includeStandardEbooksFile,
            )

            assertEquals(3, requests.size)
            assertEquals(repo.headSha, snapshot.commitSha)
            assertEquals(
                setOf(
                    "src/META-INF/container.xml",
                    "src/epub/content.opf",
                    "src/epub/text/chapter-1.xhtml",
                    "src/epub/text/chapter-2.xhtml",
                    "src/epub/text/chapter-3.xhtml",
                    "src/epub/text/empty.xhtml",
                ),
                snapshot.files.keys,
            )
            for ((path, bytes) in snapshot.files) {
                assertContentEquals(files.getValue(path), bytes, "Mismatch for $path")
            }
            // Verify unmatched image blobs, pruned dir files, symlinks, and submodules were never requested.
            val blobRequest = requests[2]
            assertFalse(repo.fileShas.getValue("images/cover.source.tif") in blobRequest)
            assertFalse(repo.fileShas.getValue("src/epub/images/cover.svg") in blobRequest)
            assertFalse(repo.fileShas.getValue("src/epub/images/ignored.xhtml") in blobRequest)
            assertFalse(symlinkTargetSha in blobRequest)
            assertFalse(submoduleSha in blobRequest)
        }
    }

    @Test fun rejectsHttpErrorsRedirectsCaptiveHtmlAndNonHttpsUrls() = runTest {
        val shared = createHttpClient()
        val derived = GitPartialClient(shared).callFactory as OkHttpClient
        assertFalse(derived.followRedirects)
        assertFalse(derived.followSslRedirects)
        assertEquals(shared.connectionPool, derived.connectionPool)

        assertFailsWith<IllegalArgumentException> {
            GitPartialClient(fakeCallFactory { _, _ -> error("Should not execute") })
                .fetchFiles("http://github.com/standardebooks/a.git") { it.endsWith(".opf") }
        }

        for (code in listOf(302, 401, 403, 404, 429, 500)) {
            val client = GitPartialClient(
                fakeCallFactory { request, _ -> fakeResponse(request, code = code, body = "err".toByteArray()) },
            )
            assertFailsWith<IOException>("HTTP $code") {
                client.fetchFiles("https://github.com/standardebooks/a.git") { it.endsWith(".opf") }
            }
        }

        val htmlCaptivePortal = GitPartialClient(
            fakeCallFactory { request, _ ->
                fakeResponse(
                    request,
                    code = 200,
                    headers = mapOf("Content-Type" to "text/html; charset=utf-8"),
                    body = "<html>Sign in</html>".toByteArray(),
                )
            },
        )
        assertFailsWith<IOException> {
            htmlCaptivePortal.fetchFiles("https://github.com/standardebooks/a.git") { it.endsWith(".opf") }
        }
    }

    @Test fun rejectsCorruptPackfilesSidebandErrorsAndExceededLimits() = runTest {
        val base = GitObject(GitObjectType.BLOB, "hello world".toByteArray())
        val baseSha = gitObjectSha1(base.type, base.data)
        val validPack = buildPackfile(listOf(PackSpec.Full(base)))

        // Bad trailer SHA-1
        val badChecksum = validPack.copyOf().apply { this[size - 1] = (this[size - 1].toInt() xor 0xFF).toByte() }
        assertFailsWith<GitProtocolException> {
            readPackfile(badChecksum, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        }

        // Trailing bytes after valid packfile
        assertFailsWith<GitProtocolException> {
            readPackfile(
                validPack + byteArrayOf(0x00),
                maxObjects = 10,
                maxObjectBytes = 1024,
                maxTotalBytes = 1024,
                maxDeltaDepth = 8,
            )
        }

        // Sideband band 3 server error
        val errResp = encodePktLine("packfile\n") +
            encodeSidebandPkt(3, "internal error".toByteArray()) +
            PKT_FLUSH
        assertFailsWith<GitProtocolException> {
            readPackfile(errResp.inputStream(), maxPackBytes = 1024, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        }

        // Sideband unknown channel
        val unknownBandResp = encodePktLine("packfile\n") +
            encodeSidebandPkt(4, byteArrayOf(1, 2, 3)) +
            PKT_FLUSH
        assertFailsWith<GitProtocolException> {
            readPackfile(unknownBandResp.inputStream(), maxPackBytes = 1024, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        }

        // Delimiter 0001 inside packfile section
        val delimResp = encodePktLine("packfile\n") +
            encodeSidebandPkt(1, validPack) +
            PKT_DELIM +
            PKT_FLUSH
        assertFailsWith<GitProtocolException> {
            readPackfile(delimResp.inputStream(), maxPackBytes = 1024, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        }

        // Empty sideband packet (0004) and missing packfile section
        val emptySidebandResp = encodePktLine("packfile\n") + "0004".toByteArray() + PKT_FLUSH
        assertFailsWith<GitProtocolException> {
            readPackfile(emptySidebandResp.inputStream(), maxPackBytes = 1024, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        }
        val missingPackfileResp = encodePktLine("shallow-info\n") + PKT_FLUSH
        assertFailsWith<GitProtocolException> {
            readPackfile(missingPackfileResp.inputStream(), maxPackBytes = 1024, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        }

        // Response-end (0002) cleanly terminates packfile section
        val responseEndResp = encodePktLine("packfile\n") +
            encodeSidebandPkt(1, validPack) +
            "0002".toByteArray()
        assertEquals(
            1,
            readPackfile(responseEndResp.inputStream(), maxPackBytes = 1024, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8).size,
        )

        // Truncated fetch without trailing flush
        val truncatedResp = encodePktLine("packfile\n") + encodeSidebandPkt(1, validPack)
        assertFailsWith<GitProtocolException> {
            readPackfile(truncatedResp.inputStream(), maxPackBytes = 1024, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        }

        // Delta depth exceeded (chain of 3 OFS_DELTAs with maxDeltaDepth = 2)
        val chainPack = buildPackfile(
            listOf(
                PackSpec.Full(base),
                PackSpec.OfsDelta(0, makeSimpleDelta(base.data, "hello world 1".toByteArray())),
                PackSpec.OfsDelta(1, makeSimpleDelta("hello world 1".toByteArray(), "hello world 12".toByteArray())),
                PackSpec.OfsDelta(2, makeSimpleDelta("hello world 12".toByteArray(), "hello world 123".toByteArray())),
            ),
        )
        val resolved = readPackfile(chainPack, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 3)
        assertEquals(4, resolved.size)
        assertFailsWith<GitProtocolException> {
            readPackfile(chainPack, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 2)
        }

        // Out-of-bounds delta copy
        assertFailsWith<GitProtocolException> {
            // src=11, dst=100, copy off=0 size=100 from 11-byte base
            applyDelta(base.data, byteArrayOf(11, 100, 0x90.toByte(), 100), maxObjectBytes = 1024)
        }

        // Total mapped file byte cap enforced even when two paths share one blob SHA
        RealGitRepo(
            mapOf(
                "src/a.txt" to ByteArray(60) { 'a'.code.toByte() },
                "src/b.txt" to ByteArray(60) { 'a'.code.toByte() },
            ),
        ).use { duplicateRepo ->
            val tightClient = GitPartialClient(
                callFactory = fakeCallFactory { req, _ ->
                    fakeResponse(req, code = 200, body = duplicateRepo.handleUploadPack(req))
                },
                limits = GitFetchLimits(maxFileBytes = 100, maxTotalFileBytes = 100),
            )
            assertFailsWith<GitProtocolException> {
                tightClient.fetchFiles("https://github.com/standardebooks/dup.git") { it.endsWith(".txt") }
            }
        }

        // Missing REF_DELTA base rejected
        val missingBasePack = buildPackfile(
            listOf(PackSpec.RefDelta(baseSha, makeSimpleDelta(base.data, "other".toByteArray()))),
        )
        assertFailsWith<GitProtocolException> {
            readPackfile(missingBasePack, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        }
    }

    @Test fun rejectsZlibExpansionBombAndDeltaCopyAmplificationBomb() {
        // Zlib expansion bomb: 4 x 128 KiB highly compressible blobs (~600 bytes compressed) > 300 KiB total limit.
        val zeroBlock = ByteArray(128 * 1024)
        val zlibBombPack = buildPackfile(
            List(4) { i ->
                GitObject(GitObjectType.BLOB, zeroBlock.copyOf().apply { this[0] = i.toByte() })
            }.map(PackSpec::Full),
        )
        assertTrue(zlibBombPack.size < 4096, "Expected tiny compressed bomb pack, got ${zlibBombPack.size}")
        assertFailsWith<GitProtocolException> {
            readPackfile(
                pack = zlibBombPack,
                maxObjects = 16,
                maxObjectBytes = 256 * 1024,
                maxTotalBytes = 300 * 1024,
                maxDeltaDepth = 8,
            )
        }

        // Delta-copy amplification bomb: 64 KiB base + tiny 10-byte delta copying base 3x (192 KiB target).
        // Fits maxObjectBytes (256 KiB) and totalInflatedBytes (< 65 KiB), but exceeds remaining maxTotalBytes (136 KiB)
        // inside applyDelta before allocating ByteArray(dstSize).
        val base64k = ByteArray(64 * 1024) { (it and 0xFF).toByte() }
        val delta3x = makeCopyDelta(
            srcSize = base64k.size,
            dstSize = base64k.size * 3,
            copySize = 0x10000,
            repeatCount = 3,
        )
        assertTrue(delta3x.size <= 16, "Expected tiny copy delta, got ${delta3x.size}")
        val ampBombPack = buildPackfile(
            listOf(
                PackSpec.Full(GitObject(GitObjectType.BLOB, base64k)),
                PackSpec.OfsDelta(0, delta3x),
            ),
        )
        assertFailsWith<GitProtocolException> {
            readPackfile(
                pack = ampBombPack,
                maxObjects = 16,
                maxObjectBytes = 256 * 1024,
                maxTotalBytes = 200 * 1024,
                maxDeltaDepth = 8,
            )
        }

        // Same pack succeeds when maxTotalBytes allows base + 3x target (256 KiB), verifying 0x10000 default copy size.
        val resolvedAmp = readPackfile(
            pack = ampBombPack,
            maxObjects = 16,
            maxObjectBytes = 256 * 1024,
            maxTotalBytes = 256 * 1024,
            maxDeltaDepth = 8,
        )
        assertEquals(2, resolvedAmp.size)
        val expected3x = base64k + base64k + base64k
        assertContentEquals(expected3x, resolvedAmp.getValue(gitObjectSha1(GitObjectType.BLOB, expected3x)).data)

        // Absurd 512 MiB declared delta target rejected before allocation.
        val hugeTargetDelta = makeCopyDelta(srcSize = 1, dstSize = 512 * 1024 * 1024, copySize = 1, repeatCount = 1)
        assertFailsWith<GitProtocolException> {
            applyDelta(byteArrayOf(1), hugeTargetDelta, maxObjectBytes = 1024)
        }
    }

    @Test fun allowsWireFramingHeadroomAtExactMaxBlobPackBytesAndTrailingBand2Progress() = runTest {
        val content = "Chapter text at exact pack limit.".toByteArray()
        val blobPack = buildPackfile(listOf(PackSpec.Full(GitObject(GitObjectType.BLOB, content))))
        val exactPackBytes = blobPack.size
        val framedBlobResponse = encodeFetchPackResponse(
            pack = blobPack,
            progress = "Counting objects: 100% (1/1), done.\n",
            trailingProgress = "Total 1 (delta 0), reused 0 (delta 0)\n",
            chunkSize = 17,
        )
        assertTrue(framedBlobResponse.size > exactPackBytes)

        RealGitRepo(mapOf("src/a.xhtml" to content)).use { repo ->
            suspend fun runWithLimit(maxBlobPackBytes: Int, step3Body: ByteArray): GitSnapshot {
                var step = 0
                val client = GitPartialClient(
                    callFactory = fakeCallFactory { request, _ ->
                        step++
                        val body = if (step < 3) repo.handleUploadPack(request) else step3Body
                        fakeResponse(
                            request = request,
                            code = 200,
                            headers = mapOf("Content-Type" to "application/x-git-upload-pack-result"),
                            body = body,
                        )
                    },
                    limits = GitFetchLimits(maxBlobPackBytes = maxBlobPackBytes),
                )
                return client.fetchFiles("https://github.com/standardebooks/headroom.git") { it == "src/a.xhtml" }
            }

            // Succeeds at exact maxBlobPackBytes even though wire framing + leading/trailing band-2 exceed it.
            val snapshot = runWithLimit(exactPackBytes, framedBlobResponse)
            assertContentEquals(content, snapshot.files.getValue("src/a.xhtml"))

            // Fails when band-1 pack bytes exceed maxBlobPackBytes by 1 byte.
            assertFailsWith<GitProtocolException> {
                runWithLimit(exactPackBytes - 1, framedBlobResponse)
            }

            // Trailing band-3 error after valid pack trailer is still detected and rejected.
            val trailingError = encodePktLine("packfile\n") +
                encodeSidebandPkt(1, blobPack) +
                encodeSidebandPkt(3, "pack aborted late\n".toByteArray()) +
                PKT_FLUSH
            assertFailsWith<GitProtocolException> {
                runWithLimit(exactPackBytes, trailingError)
            }
        }
    }

    @Test fun resolvesRefDeltasOutOfOrderChainsAndRejectsCycles() {
        val objA = GitObject(GitObjectType.BLOB, "alpha base content".toByteArray())
        val objB = GitObject(GitObjectType.BLOB, "alpha base content -> beta".toByteArray())
        val objC = GitObject(GitObjectType.BLOB, "alpha base content -> beta -> gamma".toByteArray())
        val shaA = gitObjectSha1(objA.type, objA.data)
        val shaB = gitObjectSha1(objB.type, objB.data)
        val shaC = gitObjectSha1(objC.type, objC.data)

        // 1. Successful REF_DELTA (both in-order and out-of-order).
        val inOrderRef = buildPackfile(
            listOf(
                PackSpec.Full(objA),
                PackSpec.RefDelta(shaA, makeSimpleDelta(objA.data, objB.data)),
            ),
        )
        val resolvedInOrder = readPackfile(inOrderRef, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        assertContentEquals(objB.data, resolvedInOrder.getValue(shaB).data)

        val outOfOrderRef = buildPackfile(
            listOf(
                PackSpec.RefDelta(shaA, makeSimpleDelta(objA.data, objB.data)),
                PackSpec.Full(objA),
            ),
        )
        val resolvedOutOfOrder = readPackfile(outOfOrderRef, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        assertContentEquals(objB.data, resolvedOutOfOrder.getValue(shaB).data)

        // 2. REF_DELTA whose base is a later OFS_DELTA.
        val refOfLaterDelta = buildPackfile(
            listOf(
                PackSpec.RefDelta(shaB, makeSimpleDelta(objB.data, objC.data)),
                PackSpec.Full(objA),
                PackSpec.OfsDelta(baseIndex = 1, delta = makeSimpleDelta(objA.data, objB.data)),
            ),
        )
        val resolvedLater = readPackfile(refOfLaterDelta, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 2)
        assertContentEquals(objC.data, resolvedLater.getValue(shaC).data)
        assertFailsWith<GitProtocolException> {
            readPackfile(refOfLaterDelta, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 1)
        }

        // 3. OFS_DELTA referencing an earlier unresolved REF_DELTA.
        val ofsOfEarlierUnresolvedRef = buildPackfile(
            listOf(
                PackSpec.RefDelta(shaA, makeSimpleDelta(objA.data, objB.data)),
                PackSpec.OfsDelta(baseIndex = 0, delta = makeSimpleDelta(objB.data, objC.data)),
                PackSpec.Full(objA),
            ),
        )
        val resolvedOfsRef = readPackfile(ofsOfEarlierUnresolvedRef, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 2)
        assertContentEquals(objB.data, resolvedOfsRef.getValue(shaB).data)
        assertContentEquals(objC.data, resolvedOfsRef.getValue(shaC).data)

        // Verify 1-byte streaming chunks across headers, deltas, empty blobs, zlib streams, and trailer.
        val emptyObj = GitObject(GitObjectType.BLOB, byteArrayOf())
        val emptySha = gitObjectSha1(emptyObj.type, emptyObj.data)
        val streamingPack = buildPackfile(
            listOf(
                PackSpec.Full(emptyObj),
                PackSpec.RefDelta(shaA, makeSimpleDelta(objA.data, objB.data)),
                PackSpec.OfsDelta(baseIndex = 1, delta = makeSimpleDelta(objB.data, objC.data)),
                PackSpec.Full(objA),
            ),
        )
        var bytePos = 0
        val streamed = readPackfile(
            fill = { dst ->
                if (bytePos >= streamingPack.size) {
                    -1
                } else {
                    dst[0] = streamingPack[bytePos++]
                    1
                }
            },
            maxObjects = 10,
            maxObjectBytes = 1024,
            maxTotalBytes = 1024,
            maxDeltaDepth = 2,
        )
        assertContentEquals(byteArrayOf(), streamed.getValue(emptySha).data)
        assertContentEquals(objC.data, streamed.getValue(shaC).data)

        assertFailsWith<GitProtocolException> {
            readPackfile(ofsOfEarlierUnresolvedRef, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 1)
        }

        // 4. REF_DELTA 2-node cycle, self-cycle, and mixed REF_DELTA + OFS_DELTA cycle.
        val twoNodeCycle = buildPackfile(
            listOf(
                PackSpec.RefDelta(shaB, makeSimpleDelta(objB.data, objA.data)),
                PackSpec.RefDelta(shaA, makeSimpleDelta(objA.data, objB.data)),
            ),
        )
        assertFailsWith<GitProtocolException> {
            readPackfile(twoNodeCycle, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        }

        val selfCycle = buildPackfile(
            listOf(PackSpec.RefDelta(shaA, makeSimpleDelta(objA.data, objA.data))),
        )
        assertFailsWith<GitProtocolException> {
            readPackfile(selfCycle, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        }

        val mixedCycle = buildPackfile(
            listOf(
                PackSpec.RefDelta(shaB, makeSimpleDelta(objB.data, objA.data)),
                PackSpec.OfsDelta(baseIndex = 0, delta = makeSimpleDelta(objA.data, objB.data)),
            ),
        )
        assertFailsWith<GitProtocolException> {
            readPackfile(mixedCycle, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        }
    }

    @Test fun handlesNonUtf8CommitBodyAndRejectsMalformedUtf8InPktLinesAndTrees() = runTest {
        val nonUtf8Author = ByteArrayOutputStream().apply {
            write("Jos".toByteArray(Charsets.US_ASCII))
            write(0xE9) // ISO-8859-1 'é', invalid UTF-8
            write(" <jose@example.com> 1700000000 +0000".toByteArray(Charsets.US_ASCII))
        }.toByteArray()
        val nonUtf8Body = ByteArrayOutputStream().apply {
            write("Release caf".toByteArray(Charsets.US_ASCII))
            write(0xE9) // invalid UTF-8 in commit message
            write('\n'.code)
        }.toByteArray()

        // End-to-end against real git with non-UTF-8 author and commit message.
        RealGitRepo(
            files = mapOf("src/a.xhtml" to "<html/>".toByteArray()),
            authorLine = nonUtf8Author,
            commitMessage = nonUtf8Body,
        ).use { repo ->
            val client = GitPartialClient(
                fakeCallFactory { req, _ ->
                    fakeResponse(
                        request = req,
                        code = 200,
                        headers = mapOf("Content-Type" to "application/x-git-upload-pack-result"),
                        body = repo.handleUploadPack(req),
                    )
                },
            )
            val snapshot = client.fetchFiles("https://github.com/standardebooks/latin1.git") { it == "src/a.xhtml" }
            assertEquals(repo.headSha, snapshot.commitSha)
            assertContentEquals("<html/>".toByteArray(), snapshot.files.getValue("src/a.xhtml"))
        }

        // parseCommitTreeSha ignores non-UTF-8 author header before tree and never matches `tree ` in commit body.
        val validSha = "0123456789abcdef0123456789abcdef01234567"
        val authorBeforeTree = ByteArrayOutputStream().apply {
            write("author ".toByteArray(Charsets.US_ASCII))
            write(nonUtf8Author)
            write("\ntree $validSha\n\n".toByteArray(Charsets.US_ASCII))
            write(nonUtf8Body)
        }.toByteArray()
        assertEquals(validSha, parseCommitTreeSha(authorBeforeTree))

        val treeOnlyInBody = "author Test <t@e> 0 +0000\n\ntree $validSha\n".toByteArray(Charsets.US_ASCII)
        assertFailsWith<GitProtocolException> { parseCommitTreeSha(treeOnlyInBody) }

        // Malformed UTF-8 in ls-refs pkt-line maps to GitProtocolException (not CharacterCodingException).
        val badUtf8 = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val badLsRefs = encodePktLine(badUtf8 + " HEAD\n".toByteArray()) + PKT_FLUSH
        assertFailsWith<GitProtocolException> { parseLsRefsHead(badLsRefs.inputStream()) }

        // Malformed UTF-8 in pre-packfile fetch section maps to GitProtocolException.
        val badFetchHeader = encodePktLine(badUtf8) + encodePktLine("packfile\n") + PKT_FLUSH
        assertFailsWith<GitProtocolException> {
            readPackfile(badFetchHeader.inputStream(), maxPackBytes = 1024, maxObjects = 10, maxObjectBytes = 1024, maxTotalBytes = 1024, maxDeltaDepth = 8)
        }

        // Malformed UTF-8 in tree entry name and mode map to GitProtocolException.
        val badNameTreeBytes = encodeRawTree(listOf(Triple("100644".toByteArray(), badUtf8, validSha)))
        val badNameTreeSha = gitObjectSha1(GitObjectType.TREE, badNameTreeBytes)
        assertFailsWith<GitProtocolException> {
            collectMatchingBlobs(
                objects = mapOf(badNameTreeSha to GitObject(GitObjectType.TREE, badNameTreeBytes)),
                rootTreeSha = badNameTreeSha,
                enterDir = { true },
                includeFile = { true },
                maxTreeEntries = 100,
                maxFiles = 100,
            )
        }

        val badModeTreeBytes = encodeRawTree(listOf(Triple(badUtf8, "ok.xhtml".toByteArray(), validSha)))
        val badModeTreeSha = gitObjectSha1(GitObjectType.TREE, badModeTreeBytes)
        assertFailsWith<GitProtocolException> {
            collectMatchingBlobs(
                objects = mapOf(badModeTreeSha to GitObject(GitObjectType.TREE, badModeTreeBytes)),
                rootTreeSha = badModeTreeSha,
                enterDir = { true },
                includeFile = { true },
                maxTreeEntries = 100,
                maxFiles = 100,
            )
        }

        // Duplicate entry names, unsafe names, and tree cycles are rejected; pruned subtrees need not exist.
        val dupTreeBytes = encodeRawTree(
            listOf(
                Triple("100644".toByteArray(), "dup.xhtml".toByteArray(), validSha),
                Triple("100644".toByteArray(), "dup.xhtml".toByteArray(), validSha),
            ),
        )
        val dupTreeSha = gitObjectSha1(GitObjectType.TREE, dupTreeBytes)
        assertFailsWith<GitProtocolException> {
            collectMatchingBlobs(
                objects = mapOf(dupTreeSha to GitObject(GitObjectType.TREE, dupTreeBytes)),
                rootTreeSha = dupTreeSha,
                enterDir = { true },
                includeFile = { true },
                maxTreeEntries = 100,
                maxFiles = 100,
            )
        }

        for (unsafeName in listOf(".", "..", "a/b", "a\\b")) {
            val unsafeTreeBytes = encodeRawTree(listOf(Triple("100644".toByteArray(), unsafeName.toByteArray(), validSha)))
            val unsafeTreeSha = gitObjectSha1(GitObjectType.TREE, unsafeTreeBytes)
            assertFailsWith<GitProtocolException>(unsafeName) {
                collectMatchingBlobs(
                    objects = mapOf(unsafeTreeSha to GitObject(GitObjectType.TREE, unsafeTreeBytes)),
                    rootTreeSha = unsafeTreeSha,
                    enterDir = { true },
                    includeFile = { true },
                    maxTreeEntries = 100,
                    maxFiles = 100,
                )
            }
        }

        val prunedTreeBytes = encodeRawTree(
            listOf(
                Triple("40000".toByteArray(), "images".toByteArray(), "ffffffffffffffffffffffffffffffffffffffff"),
                Triple("100644".toByteArray(), "ok.xhtml".toByteArray(), validSha),
            ),
        )
        val prunedTreeSha = gitObjectSha1(GitObjectType.TREE, prunedTreeBytes)
        assertEquals(
            mapOf("ok.xhtml" to validSha),
            collectMatchingBlobs(
                objects = mapOf(prunedTreeSha to GitObject(GitObjectType.TREE, prunedTreeBytes)),
                rootTreeSha = prunedTreeSha,
                enterDir = { it != "images" },
                includeFile = { it.endsWith(".xhtml") },
                maxTreeEntries = 100,
                maxFiles = 100,
            ),
        )
    }

    @Test fun cancellationCancelsInFlightUploadPackCall() = runTest {
        RealGitRepo(mapOf("src/a.xhtml" to "<html/>".toByteArray())).use { repo ->
            val readStarted = CompletableDeferred<Unit>()
            val canceled = CountDownLatch(1)
            var step = 0
            val client = GitPartialClient(
                fakeCallFactory(onCancel = { canceled.countDown() }) { request, _ ->
                    step++
                    if (step < 3) {
                        fakeResponse(request, code = 200, body = repo.handleUploadPack(request))
                    } else {
                        fakeResponse(
                            request = request,
                            code = 200,
                            contentLength = -1L,
                            inputStream = {
                                object : InputStream() {
                                    override fun read(): Int {
                                        readStarted.complete(Unit)
                                        check(canceled.await(5, TimeUnit.SECONDS))
                                        return -1
                                    }
                                }
                            },
                        )
                    }
                },
            )
            val job = async(Dispatchers.IO) {
                client.fetchFiles("https://github.com/standardebooks/cancel.git") { it.endsWith(".xhtml") }
            }
            readStarted.await()
            job.cancel()
            assertTrue(canceled.await(5, TimeUnit.SECONDS))
            assertFailsWith<CancellationException> { job.await() }
        }
    }
}
