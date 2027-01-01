package com.github.danieladams456.morsebook.app.git

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.Deflater
import okhttp3.Request
import okio.Buffer

/**
 * Real bare Git repository backed by `git init --bare`, `git fast-import`, and
 * `git upload-pack --stateless-rpc` for protocol-accurate unit tests.
 */
internal class RealGitRepo(
    files: Map<String, ByteArray>,
    symlinks: Map<String, String> = emptyMap(),
    submodules: Map<String, String> = emptyMap(),
    authorLine: ByteArray = "Test <test@example.com> 1700000000 +0000".toByteArray(Charsets.US_ASCII),
    commitMessage: ByteArray = "Initial commit\n".toByteArray(Charsets.UTF_8),
) : Closeable {
    private val repoDir: Path = Files.createTempDirectory("morsebook-git-test-")
    val headSha: String
    val fileShas: Map<String, String> = files.mapValues { (_, content) ->
        gitObjectSha1(GitObjectType.BLOB, content)
    }

    init {
        try {
            runGit(listOf("init", "-q", "--bare", "-b", "master", repoDir.toString()))

            val importStream = ByteArrayOutputStream().apply {
                fun writeAscii(s: String) = write(s.toByteArray(Charsets.US_ASCII))
                writeAscii("commit refs/heads/master\n")
                writeAscii("author ")
                write(authorLine)
                writeAscii("\n")
                writeAscii("committer Test <test@example.com> 1700000000 +0000\n")
                writeAscii("data ${commitMessage.size}\n")
                write(commitMessage)
                writeAscii("\n")
                for ((path, content) in files) {
                    write("M 100644 inline $path\n".toByteArray(Charsets.UTF_8))
                    writeAscii("data ${content.size}\n")
                    write(content)
                    writeAscii("\n")
                }
                for ((path, target) in symlinks) {
                    val targetBytes = target.toByteArray(Charsets.UTF_8)
                    write("M 120000 inline $path\n".toByteArray(Charsets.UTF_8))
                    writeAscii("data ${targetBytes.size}\n")
                    write(targetBytes)
                    writeAscii("\n")
                }
                for ((path, sha) in submodules) {
                    write("M 160000 $sha $path\n".toByteArray(Charsets.UTF_8))
                }
                writeAscii("done\n")
            }.toByteArray()

            runGit(
                args = listOf("--git-dir=$repoDir", "fast-import", "--quiet", "--done"),
                stdin = importStream,
            )
            headSha = repoDir.resolve("refs/heads/master").toFile().readText().trim()
            check(headSha.length == 40) { "Unexpected HEAD SHA from git fast-import: $headSha" }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun uploadPack(requestBody: ByteArray, gitProtocol: String = "version=2"): ByteArray = runGit(
        args = listOf(
            "-c",
            "uploadpack.allowfilter=true",
            "-c",
            "uploadpack.allowreachablesha1inwant=true",
            "upload-pack",
            "--stateless-rpc",
            repoDir.toString(),
        ),
        stdin = requestBody,
        extraEnv = mapOf("GIT_PROTOCOL" to gitProtocol),
    )

    fun handleUploadPack(request: Request): ByteArray {
        val protocol = request.header("Git-Protocol") ?: error("Missing Git-Protocol header")
        return uploadPack(readRequestBody(request), protocol)
    }

    override fun close() {
        repoDir.toFile().deleteRecursively()
    }

    private fun runGit(
        args: List<String>,
        stdin: ByteArray = byteArrayOf(),
        extraEnv: Map<String, String> = emptyMap(),
    ): ByteArray {
        val process = ProcessBuilder(listOf("git") + args).apply {
            environment()["GIT_CONFIG_GLOBAL"] = "/dev/null"
            environment()["GIT_CONFIG_SYSTEM"] = "/dev/null"
            environment()["GIT_CONFIG_NOSYSTEM"] = "1"
            environment()["GIT_TERMINAL_PROMPT"] = "0"
            environment().putAll(extraEnv)
        }.start()

        var stdinFailure: Throwable? = null
        val stdinThread = Thread {
            try {
                process.outputStream.use { out ->
                    if (stdin.isNotEmpty()) out.write(stdin)
                }
            } catch (failure: Throwable) {
                stdinFailure = failure
            }
        }.apply {
            isDaemon = true
            start()
        }
        var stderrBytes = byteArrayOf()
        val stderrThread = Thread {
            stderrBytes = process.errorStream.use { it.readBytes() }
        }.apply {
            isDaemon = true
            start()
        }

        val stdoutBytes: ByteArray
        val exitCode: Int
        try {
            stdoutBytes = process.inputStream.use { it.readBytes() }
            stdinThread.join()
            stderrThread.join()
            exitCode = process.waitFor()
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
        check(exitCode == 0) {
            "git ${args.joinToString(" ")} failed (exit $exitCode): ${stderrBytes.decodeToString()}"
        }
        stdinFailure?.let { throw it }
        return stdoutBytes
    }
}

internal val PKT_FLUSH: ByteArray = "0000".toByteArray(Charsets.US_ASCII)
internal val PKT_DELIM: ByteArray = "0001".toByteArray(Charsets.US_ASCII)

internal fun readRequestBody(request: Request): ByteArray {
    val buffer = Buffer()
    request.body?.writeTo(buffer)
    return buffer.readByteArray()
}

internal fun encodePktLine(payload: ByteArray): ByteArray {
    val total = payload.size + 4
    val header = "%04x".format(java.util.Locale.ROOT, total).toByteArray(Charsets.US_ASCII)
    return header + payload
}

internal fun encodePktLine(payload: String): ByteArray = encodePktLine(payload.toByteArray(Charsets.UTF_8))

internal fun encodeSidebandPkt(band: Int, payload: ByteArray): ByteArray {
    val total = 4 + 1 + payload.size
    val out = ByteArrayOutputStream(total)
    out.write("%04x".format(java.util.Locale.ROOT, total).toByteArray(Charsets.US_ASCII))
    out.write(band)
    out.write(payload)
    return out.toByteArray()
}

internal fun encodeFetchPackResponse(
    pack: ByteArray,
    shallowSha: String? = null,
    progress: String? = null,
    trailingProgress: String? = null,
    chunkSize: Int = 8192,
): ByteArray {
    val out = ByteArrayOutputStream()
    if (shallowSha != null) {
        out.write(encodePktLine("shallow-info\n"))
        out.write(encodePktLine("shallow $shallowSha\n"))
        out.write(PKT_DELIM)
    }
    out.write(encodePktLine("packfile\n"))
    if (progress != null) {
        out.write(encodeSidebandPkt(2, progress.toByteArray(Charsets.UTF_8)))
    }
    var offset = 0
    while (offset < pack.size) {
        val len = minOf(chunkSize, pack.size - offset)
        out.write(encodeSidebandPkt(1, pack.copyOfRange(offset, offset + len)))
        offset += len
    }
    if (trailingProgress != null) {
        out.write(encodeSidebandPkt(2, trailingProgress.toByteArray(Charsets.UTF_8)))
    }
    out.write(PKT_FLUSH)
    return out.toByteArray()
}

internal sealed interface PackSpec {
    class Full(val obj: GitObject) : PackSpec
    class OfsDelta(val baseIndex: Int, val delta: ByteArray) : PackSpec
    class RefDelta(val baseSha: String, val delta: ByteArray) : PackSpec
}

internal fun buildPackfile(entries: List<PackSpec>): ByteArray {
    val out = ByteArrayOutputStream()
    out.write("PACK".toByteArray(Charsets.US_ASCII))
    writeIntBE(out, 2)
    writeIntBE(out, entries.size)

    val offsets = IntArray(entries.size)
    for ((index, spec) in entries.withIndex()) {
        val start = out.size()
        offsets[index] = start
        when (spec) {
            is PackSpec.Full -> {
                writeObjectHeader(out, spec.obj.type.code, spec.obj.data.size)
                out.write(deflateBytes(spec.obj.data))
            }
            is PackSpec.OfsDelta -> {
                writeObjectHeader(out, 6, spec.delta.size)
                out.write(encodeOfsDeltaOffset(start - offsets[spec.baseIndex]))
                out.write(deflateBytes(spec.delta))
            }
            is PackSpec.RefDelta -> {
                writeObjectHeader(out, 7, spec.delta.size)
                out.write(fromHex(spec.baseSha))
                out.write(deflateBytes(spec.delta))
            }
        }
    }
    val body = out.toByteArray()
    return body + sha1(body, 0, body.size)
}

internal fun makeSimpleDelta(base: ByteArray, target: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    writeDeltaVarint(out, base.size)
    writeDeltaVarint(out, target.size)
    var prefix = 0
    val maxPrefix = minOf(base.size, target.size, 0xFFFF)
    while (prefix < maxPrefix && base[prefix] == target[prefix]) prefix++
    if (prefix > 0) {
        var cmd = 0x80
        val extra = ByteArrayOutputStream()
        if ((prefix and 0xFF) != 0) { cmd = cmd or 0x10; extra.write(prefix and 0xFF) }
        if (((prefix ushr 8) and 0xFF) != 0) { cmd = cmd or 0x20; extra.write((prefix ushr 8) and 0xFF) }
        out.write(cmd)
        out.write(extra.toByteArray())
    }
    var pos = prefix
    while (pos < target.size) {
        val len = minOf(127, target.size - pos)
        out.write(len)
        out.write(target, pos, len)
        pos += len
    }
    return out.toByteArray()
}

internal fun makeCopyDelta(srcSize: Int, dstSize: Int, copySize: Int, repeatCount: Int): ByteArray {
    val out = ByteArrayOutputStream()
    writeDeltaVarint(out, srcSize)
    writeDeltaVarint(out, dstSize)
    val extra = ByteArrayOutputStream()
    var cmd = 0x80
    if (copySize != 0x10000) {
        if ((copySize and 0xFF) != 0) { cmd = cmd or 0x10; extra.write(copySize and 0xFF) }
        if (((copySize ushr 8) and 0xFF) != 0) { cmd = cmd or 0x20; extra.write((copySize ushr 8) and 0xFF) }
        if (((copySize ushr 16) and 0xFF) != 0) { cmd = cmd or 0x40; extra.write((copySize ushr 16) and 0xFF) }
    }
    val instruction = byteArrayOf(cmd.toByte()) + extra.toByteArray()
    repeat(repeatCount) { out.write(instruction) }
    return out.toByteArray()
}

internal fun encodeRawTree(entries: List<Triple<ByteArray, ByteArray, String>>): ByteArray {
    val out = ByteArrayOutputStream()
    for ((mode, name, sha) in entries) {
        out.write(mode)
        out.write(' '.code)
        out.write(name)
        out.write(0)
        out.write(fromHex(sha))
    }
    return out.toByteArray()
}

private fun writeIntBE(out: ByteArrayOutputStream, value: Int) {
    out.write((value ushr 24) and 0xFF)
    out.write((value ushr 16) and 0xFF)
    out.write((value ushr 8) and 0xFF)
    out.write(value and 0xFF)
}

private fun writeObjectHeader(out: ByteArrayOutputStream, typeCode: Int, size: Int) {
    var remaining = size
    var first = (typeCode shl 4) or (remaining and 0x0F)
    remaining = remaining ushr 4
    if (remaining > 0) first = first or 0x80
    out.write(first)
    while (remaining > 0) {
        var b = remaining and 0x7F
        remaining = remaining ushr 7
        if (remaining > 0) b = b or 0x80
        out.write(b)
    }
}

private fun encodeOfsDeltaOffset(neg: Int): ByteArray {
    require(neg > 0)
    var n = neg
    val reversed = mutableListOf<Byte>()
    reversed += (n and 0x7F).toByte()
    n = n ushr 7
    while (n > 0) {
        n -= 1
        reversed += (0x80 or (n and 0x7F)).toByte()
        n = n ushr 7
    }
    return reversed.reversed().toByteArray()
}

private fun writeDeltaVarint(out: ByteArrayOutputStream, value: Int) {
    var n = value
    while (true) {
        var b = n and 0x7F
        n = n ushr 7
        if (n > 0) b = b or 0x80
        out.write(b)
        if (n == 0) break
    }
}

private fun deflateBytes(data: ByteArray): ByteArray {
    val deflater = Deflater()
    try {
        deflater.setInput(data)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    } finally {
        deflater.end()
    }
}

internal fun fromHex(hex: String): ByteArray {
    require(hex.length % 2 == 0)
    return ByteArray(hex.length / 2) { i ->
        ((Character.digit(hex[i * 2], 16) shl 4) or Character.digit(hex[i * 2 + 1], 16)).toByte()
    }
}
