package com.github.danieladams456.morsebook.app.git

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.Deflater
import kotlin.concurrent.thread
import okhttp3.Request
import okio.Buffer

private val ISOLATED_GIT_ENV = mapOf(
    "GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_SYSTEM" to "/dev/null",
    "GIT_CONFIG_NOSYSTEM" to "1", "GIT_TERMINAL_PROMPT" to "0",
)

/** Real bare Git repo (`git init --bare` + `fast-import` + `upload-pack --stateless-rpc`) for tests. */
internal class RealGitRepo(
    files: Map<String, ByteArray>,
    symlinks: Map<String, String> = emptyMap(),
    submodules: Map<String, String> = emptyMap(),
    authorLine: ByteArray = "Test <test@example.com> 1700000000 +0000".toByteArray(Charsets.US_ASCII),
    commitMessage: ByteArray = "Initial commit\n".toByteArray(Charsets.UTF_8),
) : Closeable {
    private val repoDir: Path = Files.createTempDirectory("morsebook-git-test-")
    val headSha: String
    val fileShas: Map<String, String> = files.mapValues { (_, data) -> gitObjectSha1(GitObjectType.BLOB, data) }

    init {
        try {
            runGit(listOf("init", "-q", "--bare", "-b", "master", repoDir.toString()))
            val importStream = ByteArrayOutputStream().apply {
                fun w(s: String) = write(s.toByteArray(Charsets.UTF_8))
                fun section(prefix: String, data: ByteArray) {
                    w("${prefix}data ${data.size}\n")
                    write(data)
                    write('\n'.code)
                }
                w("commit refs/heads/master\nauthor ")
                write(authorLine)
                section("\ncommitter Test <test@example.com> 1700000000 +0000\n", commitMessage)
                files.forEach { (path, content) -> section("M 100644 inline $path\n", content) }
                symlinks.forEach { (path, target) -> section("M 120000 inline $path\n", target.toByteArray()) }
                submodules.forEach { (path, sha) -> w("M 160000 $sha $path\n") }
                w("done\n")
            }.toByteArray()
            runGit(listOf("--git-dir=$repoDir", "fast-import", "--quiet", "--done"), stdin = importStream)
            headSha = repoDir.resolve("refs/heads/master").toFile().readText().trim()
            check(headSha.length == 40) { "Unexpected HEAD SHA from git fast-import: $headSha" }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun uploadPack(requestBody: ByteArray, gitProtocol: String = "version=2"): ByteArray = runGit(
        listOf("-c", "uploadpack.allowfilter=true", "-c", "uploadpack.allowreachablesha1inwant=true", "upload-pack", "--stateless-rpc", repoDir.toString()),
        stdin = requestBody,
        extraEnv = mapOf("GIT_PROTOCOL" to gitProtocol),
    )

    fun handleUploadPack(request: Request): ByteArray =
        uploadPack(readRequestBody(request), request.header("Git-Protocol") ?: error("Missing Git-Protocol header"))

    override fun close() { repoDir.toFile().deleteRecursively() }

    private fun runGit(
        args: List<String>, stdin: ByteArray = byteArrayOf(), extraEnv: Map<String, String> = emptyMap(),
    ): ByteArray {
        val process = ProcessBuilder(listOf("git") + args).apply { environment().putAll(ISOLATED_GIT_ENV + extraEnv) }.start()
        var stdinErr: Throwable? = null
        var stderr = byteArrayOf()
        val tIn = thread(isDaemon = true) {
            try { process.outputStream.use { if (stdin.isNotEmpty()) it.write(stdin) } } catch (e: Throwable) { stdinErr = e }
        }
        val tErr = thread(isDaemon = true) {
            try { stderr = process.errorStream.use { it.readBytes() } } catch (_: Throwable) {}
        }
        return try {
            process.inputStream.use { it.readBytes() }.also {
                tIn.join()
                tErr.join()
                val exit = process.waitFor()
                check(exit == 0) { "git ${args.joinToString(" ")} failed (exit $exit): ${stderr.decodeToString()}" }
                stdinErr?.let { err -> throw err }
            }
        } finally { if (process.isAlive) process.destroyForcibly() }
    }
}

internal val PKT_FLUSH: ByteArray = "0000".toByteArray(Charsets.US_ASCII)
internal val PKT_DELIM: ByteArray = "0001".toByteArray(Charsets.US_ASCII)
internal fun readRequestBody(request: Request): ByteArray = Buffer().also { request.body?.writeTo(it) }.readByteArray()
internal fun encodePktLine(payload: ByteArray): ByteArray =
    "%04x".format(Locale.ROOT, payload.size + 4).toByteArray(Charsets.US_ASCII) + payload
internal fun encodePktLine(payload: String): ByteArray = encodePktLine(payload.toByteArray(Charsets.UTF_8))
internal fun encodeSidebandPkt(band: Int, payload: ByteArray): ByteArray = encodePktLine(byteArrayOf(band.toByte()) + payload)

internal fun encodeFetchPackResponse(
    pack: ByteArray, progress: String? = null, trailingProgress: String? = null, chunkSize: Int = 8192,
): ByteArray = ByteArrayOutputStream().apply {
    write(encodePktLine("packfile\n"))
    if (progress != null) write(encodeSidebandPkt(2, progress.toByteArray()))
    for (off in 0 until pack.size step chunkSize) {
        write(encodeSidebandPkt(1, pack.copyOfRange(off, minOf(off + chunkSize, pack.size))))
    }
    if (trailingProgress != null) write(encodeSidebandPkt(2, trailingProgress.toByteArray()))
    write(PKT_FLUSH)
}.toByteArray()

internal sealed interface PackSpec {
    class Full(val obj: GitObject) : PackSpec
    class OfsDelta(val baseIndex: Int, val delta: ByteArray) : PackSpec
    class RefDelta(val baseSha: String, val delta: ByteArray) : PackSpec
}

internal fun buildPackfile(entries: List<PackSpec>): ByteArray {
    val out = ByteArrayOutputStream().apply {
        write("PACK".toByteArray(Charsets.US_ASCII))
        for (v in intArrayOf(2, entries.size)) for (s in 24 downTo 0 step 8) write((v ushr s) and 0xFF)
    }
    val offsets = IntArray(entries.size)
    entries.forEachIndexed { index, spec ->
        val start = out.size()
        offsets[index] = start
        val (type, extra, payload) = when (spec) {
            is PackSpec.Full -> Triple(spec.obj.type.code, byteArrayOf(), spec.obj.data)
            is PackSpec.OfsDelta -> Triple(6, encodeOfsDeltaOffset(start - offsets[spec.baseIndex]), spec.delta)
            is PackSpec.RefDelta -> Triple(7, fromHex(spec.baseSha), spec.delta)
        }
        writeObjectHeader(out, type, payload.size)
        out.write(extra)
        out.write(deflateBytes(payload))
    }
    return out.toByteArray().let { it + sha1(it) }
}

internal fun makeSimpleDelta(base: ByteArray, target: ByteArray): ByteArray = ByteArrayOutputStream().apply {
    writeDeltaVarint(this, base.size)
    writeDeltaVarint(this, target.size)
    var prefix = 0
    val maxPrefix = minOf(base.size, target.size, 0xFFFF)
    while (prefix < maxPrefix && base[prefix] == target[prefix]) prefix++
    if (prefix > 0) write(copyInstruction(prefix))
    for (pos in prefix until target.size step 127) {
        val len = minOf(127, target.size - pos)
        write(len)
        write(target, pos, len)
    }
}.toByteArray()

internal fun makeCopyDelta(srcSize: Int, dstSize: Int, copySize: Int, repeatCount: Int): ByteArray =
    ByteArrayOutputStream().apply {
        writeDeltaVarint(this, srcSize)
        writeDeltaVarint(this, dstSize)
        val instruction = copyInstruction(copySize)
        repeat(repeatCount) { write(instruction) }
    }.toByteArray()

internal fun encodeRawTree(entries: List<Triple<ByteArray, ByteArray, String>>): ByteArray = ByteArrayOutputStream().apply {
    entries.forEach { (mode, name, sha) -> write(mode + ' '.code.toByte() + name + 0.toByte() + fromHex(sha)) }
}.toByteArray()

private fun copyInstruction(copySize: Int): ByteArray {
    val extra = ByteArrayOutputStream()
    var cmd = 0x80
    if (copySize != 0x10000) for (i in 0..2) ((copySize ushr (i * 8)) and 0xFF).takeIf { it != 0 }?.let {
        cmd = cmd or (0x10 shl i)
        extra.write(it)
    }
    return byteArrayOf(cmd.toByte()) + extra.toByteArray()
}

private fun writeVarint(out: ByteArrayOutputStream, first: Int, rest: Int) {
    var n = rest
    out.write(first or if (n > 0) 0x80 else 0)
    while (n > 0) {
        val b = n and 0x7F
        n = n ushr 7
        out.write(b or if (n > 0) 0x80 else 0)
    }
}

internal fun writeObjectHeader(out: ByteArrayOutputStream, typeCode: Int, size: Int) =
    writeVarint(out, (typeCode shl 4) or (size and 0x0F), size ushr 4)
private fun writeDeltaVarint(out: ByteArrayOutputStream, value: Int) = writeVarint(out, value and 0x7F, value ushr 7)

private fun encodeOfsDeltaOffset(neg: Int): ByteArray = require(neg > 0).let {
    mutableListOf((neg and 0x7F).toByte()).apply {
        var n = neg ushr 7
        while (n > 0) {
            add((0x80 or (--n and 0x7F)).toByte())
            n = n ushr 7
        }
    }.reversed().toByteArray()
}

internal fun deflateBytes(data: ByteArray): ByteArray = Deflater().run {
    try {
        setInput(data)
        finish()
        ByteArrayOutputStream().also { out ->
            val buf = ByteArray(1024)
            while (!finished()) out.write(buf, 0, deflate(buf))
        }.toByteArray()
    } finally { end() }
}

internal fun sha1(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(bytes)
internal fun fromHex(hex: String): ByteArray = require(hex.length % 2 == 0) { "Odd hex length" }.let {
    ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
