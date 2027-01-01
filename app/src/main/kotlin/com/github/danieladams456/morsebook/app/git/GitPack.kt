package com.github.danieladams456.morsebook.app.git

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.DataFormatException
import java.util.zip.Inflater

internal class GitProtocolException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

private inline fun requireGit(valid: Boolean, message: () -> String = { "Invalid Git protocol data" }) {
    if (!valid) throw GitProtocolException(message())
}

internal enum class GitObjectType(val code: Int, val gitName: String) {
    COMMIT(1, "commit"), TREE(2, "tree"), BLOB(3, "blob"), TAG(4, "tag"),
}

internal class GitObject(val type: GitObjectType, val data: ByteArray)

private const val MAX_PKT_LINE_LENGTH = 65_520
private const val PACK_MAGIC = 0x5041434B // "PACK"
private const val PACK_HEADER_BYTES = 12
private const val PACK_BUFFER_BYTES = 8_192
private const val SHA1_BYTES = 20
private const val OBJ_OFS_DELTA = 6
private const val OBJ_REF_DELTA = 7
private val SHA1_HEX = Regex("[0-9a-f]{40}")
private val HEX_CHARS = "0123456789abcdef".toCharArray()

private fun ByteArray.decodeUtf8Strict(start: Int = 0, end: Int = size): String = try {
    decodeToString(start, end, throwOnInvalidSequence = true)
} catch (failure: CharacterCodingException) {
    throw GitProtocolException("Invalid UTF-8 in Git protocol data", failure)
}

private fun ByteArray.indexOfByte(target: Byte, from: Int): Int =
    (from until size).firstOrNull { this[it] == target } ?: size

internal fun buildPktRequest(command: String, args: List<String>): ByteArray = ByteArrayOutputStream().apply {
    fun writeLine(line: String) {
        val payload = "$line\n".toByteArray(Charsets.UTF_8)
        val total = payload.size + 4
        require(total <= MAX_PKT_LINE_LENGTH) { "Pkt-line too large: $total" }
        for (shift in 12 downTo 0 step 4) write(HEX_CHARS[(total ushr shift) and 0xF].code)
        write(payload)
    }
    writeLine("command=$command")
    if (args.isNotEmpty()) {
        write("0001".toByteArray(Charsets.US_ASCII))
        args.forEach(::writeLine)
    }
    write("0000".toByteArray(Charsets.US_ASCII))
}.toByteArray()

private fun InputStream.readExact(dst: ByteArray, len: Int = dst.size, allowEof: Boolean = false): Boolean {
    var off = 0
    while (off < len) {
        val n = read(dst, off, len - off)
        if (n < 0) return if (allowEof && off == 0) false else throw GitProtocolException("Truncated pkt-line data")
        off += n
    }
    return true
}

private fun InputStream.readPktLength(header: ByteArray): Int {
    if (!readExact(header, 4, allowEof = true)) return -1
    var length = 0
    for (i in 0..3) {
        val digit = Character.digit(header[i].toInt() and 0xFF, 16)
        requireGit(digit >= 0) { "Invalid hex in pkt-line length" }
        length = (length shl 4) or digit
    }
    requireGit(length != 3 && length <= MAX_PKT_LINE_LENGTH) { "Invalid pkt-line length $length" }
    return length
}

private fun InputStream.readPktTextLine(payloadLen: Int): String {
    val line = ByteArray(payloadLen).also { readExact(it) }.decodeUtf8Strict().trimEnd('\r', '\n')
    requireGit(!line.startsWith("ERR ")) { "Git server error: ${line.removePrefix("ERR ").trim()}" }
    return line
}

internal fun parseLsRefsHead(input: InputStream): String {
    var headSha: String? = null
    val header = ByteArray(4)
    while (true) {
        when (val length = input.readPktLength(header)) {
            -1 -> throw GitProtocolException("Truncated ls-refs response")
            0, 2 -> return headSha ?: throw GitProtocolException("Missing HEAD in ls-refs response")
            1 -> continue
            else -> {
                val parts = input.readPktTextLine(length - 4).split(' ')
                if (parts.size >= 2 && parts[1] == "HEAD") {
                    requireGit(headSha == null) { "Duplicate HEAD in ls-refs response" }
                    requireGit(SHA1_HEX.matches(parts[0])) { "Invalid HEAD SHA: ${parts[0]}" }
                    headSha = parts[0]
                }
            }
        }
    }
}

internal class SidebandReader(private val input: InputStream, private val maxPackBytes: Int) {
    private val header = ByteArray(4)
    private val drain = ByteArray(512)
    private var atSectionStart = true
    private var inPackfile = false
    private var finished = false
    private var band1Remaining = 0
    private var packBytesRead = 0L

    init { require(maxPackBytes > 0) { "maxPackBytes must be positive" } }

    fun readChunk(dst: ByteArray): Int {
        require(dst.isNotEmpty()) { "Destination buffer must not be empty" }
        if (finished) return -1
        while (true) {
            if (band1Remaining > 0) {
                val n = input.read(dst, 0, minOf(band1Remaining, dst.size))
                requireGit(n >= 0) { "Truncated pkt-line payload" }
                if (n > 0) return n.also { band1Remaining -= it }
                continue
            }
            val length = input.readPktLength(header)
            if (!inPackfile) {
                if (length <= 0 || length == 2) throw GitProtocolException("Missing packfile in Git fetch response")
                atSectionStart = if (length == 1) true else {
                    if (input.readPktTextLine(length - 4) == "packfile" && atSectionStart) inPackfile = true
                    false
                }
                continue
            }
            when (length) {
                -1 -> throw GitProtocolException("Missing or truncated packfile in Git fetch response")
                0, 2 -> {
                    requireGit(packBytesRead > 0L) { "Missing or truncated packfile in Git fetch response" }
                    finished = true
                    return -1
                }
                1 -> throw GitProtocolException("Unexpected delimiter inside packfile section")
                else -> {
                    val dataLen = length - 5
                    requireGit(dataLen >= 0) { "Empty sideband packet" }
                    when (val band = input.read()) {
                        1 -> {
                            packBytesRead += dataLen
                            requireGit(packBytesRead <= maxPackBytes) { "Git packfile exceeds byte limit" }
                            band1Remaining = dataLen
                        }
                        2 -> {
                            var rem = dataLen
                            while (rem > 0) {
                                val n = input.read(drain, 0, minOf(rem, drain.size))
                                requireGit(n >= 0) { "Truncated pkt-line payload" }
                                rem -= n
                            }
                        }
                        3 -> {
                            val msg = ByteArray(dataLen).also { input.readExact(it) }.decodeToString().trim()
                            throw GitProtocolException("Git server error: $msg")
                        }
                        -1 -> throw GitProtocolException("Truncated sideband packet")
                        else -> throw GitProtocolException("Unexpected sideband channel $band")
                    }
                }
            }
        }
    }
}

private class PackReader(private val fill: (ByteArray) -> Int) : Closeable {
    private val buf = ByteArray(PACK_BUFFER_BYTES)
    private val probe = ByteArray(1)
    private val inflater = Inflater()
    private val packDigest = MessageDigest.getInstance("SHA-1")
    private var pos = 0
    private var limit = 0
    private var eof = false
    var position = 0L
        private set

    private fun ensureAvailable(): Boolean {
        while (pos >= limit && !eof) {
            val n = fill(buf)
            if (n < 0) eof = true else if (n > 0) {
                pos = 0
                limit = n
            }
        }
        return pos < limit
    }

    fun readByte(hash: Boolean = true): Int {
        requireGit(ensureAvailable()) { "Truncated packfile" }
        val b = buf[pos++]
        if (hash) packDigest.update(b)
        position++
        return b.toInt() and 0xFF
    }

    fun readSha(hash: Boolean = true): ByteArray = ByteArray(SHA1_BYTES) { readByte(hash).toByte() }

    fun readIntBE(): Int = (0..3).fold(0) { acc, _ -> (acc shl 8) or readByte() }

    fun inflateExact(expectedSize: Int): ByteArray {
        inflater.reset()
        val out = ByteArray(expectedSize)
        var written = 0
        while (!inflater.finished()) {
            requireGit(ensureAvailable()) { "Truncated zlib stream in packfile" }
            val feedStart = pos
            val feedLen = limit - pos
            inflater.setInput(buf, feedStart, feedLen)
            while (!inflater.finished() && !inflater.needsInput()) {
                val n = try {
                    if (written < expectedSize) inflater.inflate(out, written, expectedSize - written)
                    else if (inflater.inflate(probe, 0, 1) == 0) 0
                    else throw GitProtocolException("Inflated object exceeds declared size")
                } catch (e: DataFormatException) {
                    throw GitProtocolException("Invalid zlib stream in packfile", e)
                }
                written += n
                if (n == 0) {
                    requireGit(!inflater.needsDictionary()) { "Unsupported zlib dictionary in packfile" }
                    requireGit(inflater.finished() || inflater.needsInput()) { "Truncated zlib stream in packfile" }
                }
            }
            val consumed = feedLen - inflater.remaining
            if (consumed > 0) {
                packDigest.update(buf, feedStart, consumed)
                pos = feedStart + consumed
                position += consumed
            }
        }
        requireGit(written == expectedSize && inflater.bytesRead > 0L) { "Inflated object size mismatch" }
        return out
    }

    fun verifyTrailerAndEof() {
        val expected = packDigest.digest()
        val actual = readSha(hash = false)
        requireGit(!ensureAvailable()) { "Unexpected trailing bytes in packfile" }
        requireGit(expected.contentEquals(actual)) { "Packfile checksum mismatch" }
    }

    override fun close() = inflater.end()
}

private class ResolvedEntry(val obj: GitObject, val sha: String, val offset: Long, val depth: Int)
private class PendingDelta(val offset: Long, val delta: ByteArray)

internal fun readPackfile(
    fill: (ByteArray) -> Int, maxObjects: Int, maxObjectBytes: Int, maxTotalBytes: Int, maxDeltaDepth: Int,
): Map<String, GitObject> = PackReader(fill).use { reader ->
    requireGit(reader.readIntBE() == PACK_MAGIC) { "Invalid packfile header" }
    requireGit(reader.readIntBE() == 2) { "Unsupported packfile version" }
    val count = reader.readIntBE()
    requireGit(count in 0..maxObjects) { "Packfile object count out of bounds: $count" }

    val objectDigest = MessageDigest.getInstance("SHA-1")
    val resolvedBySha = HashMap<String, ResolvedEntry>(count)
    val resolvedByOffset = HashMap<Long, ResolvedEntry>(count)
    val pending = HashMap<Any, MutableList<PendingDelta>>()
    val queue = ArrayDeque<ResolvedEntry>()
    var totalInflatedBytes = 0L
    var totalResolvedBytes = 0L

    fun record(offset: Long, obj: GitObject, depth: Int) {
        totalResolvedBytes += obj.data.size
        requireGit(totalResolvedBytes <= maxTotalBytes) { "Expanded packfile exceeds size limit" }
        val sha = gitObjectSha1(obj.type, obj.data, objectDigest)
        val entry = ResolvedEntry(obj, sha, offset, depth)
        resolvedByOffset[offset] = entry
        if ((resolvedBySha[sha]?.depth ?: Int.MAX_VALUE) > depth) resolvedBySha[sha] = entry
        queue.addLast(entry)
    }

    fun apply(base: ResolvedEntry, deltaOffset: Long, delta: ByteArray) {
        requireGit(base.depth + 1 <= maxDeltaDepth) { "Packfile delta chain exceeds max depth" }
        val maxTarget = minOf(maxObjectBytes.toLong(), (maxTotalBytes - totalResolvedBytes).coerceAtLeast(0L)).toInt()
        record(deltaOffset, GitObject(base.obj.type, applyDelta(base.obj.data, delta, maxTarget)), base.depth + 1)
    }

    fun enqueueDelta(base: ResolvedEntry?, key: Any, offset: Long, delta: ByteArray) {
        if (base != null) apply(base, offset, delta)
        else pending.getOrPut(key, ::mutableListOf) += PendingDelta(offset, delta)
    }

    repeat(count) {
        val objStart = reader.position
        var b = reader.readByte()
        val typeCode = (b ushr 4) and 0x07
        requireGit(typeCode in 1..4 || typeCode in OBJ_OFS_DELTA..OBJ_REF_DELTA) { "Invalid object type $typeCode" }
        var declaredSize = (b and 0x0F).toLong()
        var shift = 4
        while ((b and 0x80) != 0) {
            requireGit(shift <= 28) { "Invalid packfile object size" }
            b = reader.readByte()
            declaredSize = declaredSize or ((b and 0x7F).toLong() shl shift)
            shift += 7
        }
        requireGit(declaredSize in 0L..maxObjectBytes) { "Packfile object exceeds size limit" }
        totalInflatedBytes += declaredSize
        val resolvedOk = typeCode !in 1..4 || totalResolvedBytes + declaredSize <= maxTotalBytes
        requireGit(totalInflatedBytes <= maxTotalBytes && resolvedOk) { "Expanded packfile exceeds size limit" }

        val size = declaredSize.toInt()
        when (typeCode) {
            OBJ_OFS_DELTA -> {
                var ob = reader.readByte()
                var neg = (ob and 0x7F).toLong()
                while ((ob and 0x80) != 0) {
                    requireGit(neg < (objStart ushr 7)) { "OFS_DELTA offset out of bounds" }
                    ob = reader.readByte()
                    neg = ((neg + 1L) shl 7) or (ob and 0x7F).toLong()
                }
                val base = objStart - neg
                requireGit(base in PACK_HEADER_BYTES.toLong() until objStart) { "OFS_DELTA base out of bounds" }
                enqueueDelta(resolvedByOffset[base], base, objStart, reader.inflateExact(size))
            }
            OBJ_REF_DELTA -> {
                val baseSha = toHex(reader.readSha())
                enqueueDelta(resolvedBySha[baseSha], baseSha, objStart, reader.inflateExact(size))
            }
            else -> record(objStart, GitObject(GitObjectType.entries[typeCode - 1], reader.inflateExact(size)), 0)
        }
        while (queue.isNotEmpty()) {
            val base = queue.removeFirst()
            pending.remove(base.offset)?.forEach { apply(base, it.offset, it.delta) }
            pending.remove(base.sha)?.forEach { apply(base, it.offset, it.delta) }
        }
    }

    reader.verifyTrailerAndEof()
    requireGit(pending.isEmpty()) { "Unresolved delta objects in packfile" }
    resolvedBySha.mapValues { it.value.obj }
}

internal fun applyDelta(base: ByteArray, delta: ByteArray, maxObjectBytes: Int): ByteArray {
    var pos = 0
    fun readVarint(): Int {
        var value = 0L
        var shift = 0
        while (true) {
            requireGit(pos < delta.size && shift <= 28) { "Truncated delta size varint" }
            val b = delta[pos++].toInt() and 0xFF
            value = value or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
        }
        requireGit(value in 0L..Int.MAX_VALUE) { "Delta size overflow" }
        return value.toInt()
    }
    fun readLe(mask: Int, count: Int, err: String): Long = (0 until count).fold(0L) { acc, i ->
        if ((mask and (1 shl i)) == 0) acc else {
            requireGit(pos < delta.size) { err }
            acc or ((delta[pos++].toInt() and 0xFF).toLong() shl (i * 8))
        }
    }

    requireGit(readVarint() == base.size) { "Delta source size mismatch" }
    val dstSize = readVarint()
    requireGit(dstSize in 0..maxObjectBytes) { "Delta target size exceeds limit" }
    val out = ByteArray(dstSize)
    var outPos = 0
    while (pos < delta.size) {
        val cmd = delta[pos++].toInt() and 0xFF
        when {
            (cmd and 0x80) != 0 -> {
                val cpOff = readLe(cmd, 4, "Truncated delta copy offset")
                val cpSize = readLe(cmd ushr 4, 3, "Truncated delta copy size").let { if (it == 0L) 0x10000L else it }
                requireGit(cpOff + cpSize <= base.size) { "Delta copy out of base bounds" }
                requireGit(outPos + cpSize <= dstSize) { "Delta copy overflows output" }
                System.arraycopy(base, cpOff.toInt(), out, outPos, cpSize.toInt())
                outPos += cpSize.toInt()
            }
            cmd > 0 -> {
                requireGit(cmd <= delta.size - pos && cmd <= dstSize - outPos) { "Delta insert out of bounds" }
                System.arraycopy(delta, pos, out, outPos, cmd)
                pos += cmd
                outPos += cmd
            }
            else -> throw GitProtocolException("Reserved delta opcode 0")
        }
    }
    requireGit(outPos == dstSize) { "Delta output size mismatch" }
    return out
}

internal fun parseCommitTreeSha(commitBytes: ByteArray): String {
    var start = 0
    while (start < commitBytes.size) {
        val lineEnd = commitBytes.indexOfByte('\n'.code.toByte(), start)
        val end = if (lineEnd > start && commitBytes[lineEnd - 1] == '\r'.code.toByte()) lineEnd - 1 else lineEnd
        if (end == start) break
        if (end - start >= 5 && String(commitBytes, start, 5, Charsets.ISO_8859_1) == "tree ") {
            val sha = String(commitBytes, start + 5, end - start - 5, Charsets.US_ASCII)
            requireGit(SHA1_HEX.matches(sha)) { "Invalid tree SHA in commit: $sha" }
            return sha
        }
        start = lineEnd + 1
    }
    throw GitProtocolException("Missing tree header in commit object")
}

internal fun collectMatchingBlobs(
    objects: Map<String, GitObject>, rootTreeSha: String,
    enterDir: (String) -> Boolean, includeFile: (String) -> Boolean,
    maxTreeEntries: Int, maxFiles: Int, maxTreeDepth: Int = 64,
): Map<String, String> {
    val matched = LinkedHashMap<String, String>()
    val activeTrees = mutableSetOf<String>()
    var walkedEntries = 0

    fun walk(treeSha: String, prefix: String, depth: Int) {
        requireGit(depth <= maxTreeDepth) { "Git tree nested too deeply" }
        requireGit(activeTrees.add(treeSha)) { "Git tree cycle detected" }
        try {
            val treeObj = objects[treeSha] ?: throw GitProtocolException("Missing tree object $treeSha")
            requireGit(treeObj.type == GitObjectType.TREE) { "Expected tree object for $treeSha" }
            val bytes = treeObj.data
            val seenNames = mutableSetOf<String>()
            var pos = 0
            while (pos < bytes.size) {
                val space = bytes.indexOfByte(' '.code.toByte(), pos)
                requireGit(space > pos && space < bytes.size) { "Invalid tree entry mode" }
                val mode = bytes.decodeUtf8Strict(pos, space)
                val nul = bytes.indexOfByte(0, space + 1)
                requireGit(nul > space + 1 && nul + 1 + SHA1_BYTES <= bytes.size) { "Truncated tree entry" }
                val name = bytes.decodeUtf8Strict(space + 1, nul)
                requireGit(name != "." && name != ".." && '/' !in name && '\\' !in name) { "Unsafe tree name: $name" }
                pos = nul + 1 + SHA1_BYTES
                requireGit(++walkedEntries <= maxTreeEntries) { "Git tree entry count exceeds limit" }
                requireGit(seenNames.add(name)) { "Duplicate tree entry $name" }
                val path = if (prefix.isEmpty()) name else "$prefix/$name"
                when (mode) {
                    "40000", "040000" -> if (enterDir(path)) walk(toHex(bytes, nul + 1), path, depth + 1)
                    "100644", "100755" -> if (includeFile(path)) {
                        requireGit(matched.size < maxFiles) { "Matched file count exceeds limit" }
                        matched[path] = toHex(bytes, nul + 1)
                    }
                    // Ignore symlinks (120000) and submodules/gitlinks (160000).
                }
            }
        } finally {
            activeTrees.remove(treeSha)
        }
    }

    walk(rootTreeSha, "", 0)
    return matched
}

internal fun gitObjectSha1(
    type: GitObjectType, data: ByteArray, digest: MessageDigest = MessageDigest.getInstance("SHA-1"),
): String {
    digest.reset()
    digest.update("${type.gitName} ${data.size}\u0000".toByteArray(Charsets.US_ASCII))
    digest.update(data)
    return toHex(digest.digest())
}

private fun toHex(bytes: ByteArray, offset: Int = 0): String = CharArray(SHA1_BYTES * 2) { i ->
    val v = bytes[offset + (i ushr 1)].toInt() and 0xFF
    HEX_CHARS[if ((i and 1) == 0) v ushr 4 else v and 0x0F]
}.concatToString()
