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
    COMMIT(1, "commit"),
    TREE(2, "tree"),
    BLOB(3, "blob"),
    TAG(4, "tag"),
    ;

    companion object {
        fun fromCode(code: Int): GitObjectType? = entries.firstOrNull { it.code == code }
    }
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
private val TREE_HEADER_PREFIX = "tree ".toByteArray(Charsets.US_ASCII)

private fun ByteArray.decodeUtf8Strict(startIndex: Int = 0, endIndex: Int = size): String = try {
    decodeToString(startIndex = startIndex, endIndex = endIndex, throwOnInvalidSequence = true)
} catch (failure: CharacterCodingException) {
    throw GitProtocolException("Invalid UTF-8 in Git protocol data", failure)
}

internal fun buildPktRequest(command: String, args: List<String>): ByteArray {
    val out = ByteArrayOutputStream()
    fun writeLine(line: String) {
        val payload = "$line\n".toByteArray(Charsets.UTF_8)
        val total = payload.size + 4
        require(total <= MAX_PKT_LINE_LENGTH) { "Pkt-line too large: $total" }
        for (shift in intArrayOf(12, 8, 4, 0)) out.write(HEX_CHARS[(total ushr shift) and 0xF].code)
        out.write(payload)
    }
    writeLine("command=$command")
    out.write("0001".toByteArray(Charsets.US_ASCII))
    for (arg in args) writeLine(arg)
    out.write("0000".toByteArray(Charsets.US_ASCII))
    return out.toByteArray()
}

internal fun readPktLineLength(input: InputStream, header: ByteArray = ByteArray(4)): Int {
    var read = 0
    while (read < 4) {
        val n = input.read(header, read, 4 - read)
        if (n < 0) {
            if (read == 0) return -1
            throw GitProtocolException("Truncated pkt-line header")
        }
        read += n
    }
    var length = 0
    for (i in 0 until 4) {
        val digit = when (val c = header[i].toInt() and 0xFF) {
            in '0'.code..'9'.code -> c - '0'.code
            in 'a'.code..'f'.code -> c - 'a'.code + 10
            in 'A'.code..'F'.code -> c - 'A'.code + 10
            else -> throw GitProtocolException("Invalid hex in pkt-line length")
        }
        length = (length shl 4) or digit
    }
    requireGit(length != 3 && length <= MAX_PKT_LINE_LENGTH) { "Invalid pkt-line length $length" }
    return length
}

private fun readExactBytes(input: InputStream, length: Int): ByteArray {
    val bytes = ByteArray(length)
    var read = 0
    while (read < length) {
        val n = input.read(bytes, read, length - read)
        requireGit(n >= 0) { "Truncated pkt-line payload" }
        read += n
    }
    return bytes
}

private fun drainExact(input: InputStream, length: Int, scratch: ByteArray) {
    var remaining = length
    while (remaining > 0) {
        val n = input.read(scratch, 0, minOf(remaining, scratch.size))
        requireGit(n >= 0) { "Truncated pkt-line payload" }
        remaining -= n
    }
}

internal fun parseLsRefsHead(input: InputStream): String {
    var headSha: String? = null
    var sawEnd = false
    val header = ByteArray(4)
    while (true) {
        when (val length = readPktLineLength(input, header)) {
            -1 -> break
            0, 2 -> { sawEnd = true; break }
            1 -> continue
            else -> {
                val line = readExactBytes(input, length - 4).decodeUtf8Strict().trimEnd('\r', '\n')
                requireGit(!line.startsWith("ERR ")) { "Git server error: ${line.removePrefix("ERR ").trim()}" }
                val parts = line.split(' ')
                if (parts.size >= 2 && parts[1] == "HEAD") {
                    requireGit(headSha == null) { "Duplicate HEAD in ls-refs response" }
                    requireGit(SHA1_HEX.matches(parts[0])) { "Invalid HEAD SHA: ${parts[0]}" }
                    headSha = parts[0]
                }
            }
        }
    }
    requireGit(sawEnd) { "Truncated ls-refs response" }
    return headSha ?: throw GitProtocolException("Missing HEAD in ls-refs response")
}

internal class SidebandReader(
    private val input: InputStream,
    private val maxPackBytes: Int,
) {
    private val header = ByteArray(4)
    private val drainScratch = ByteArray(512)
    private var inPackfile = false
    private var finished = false
    private var band1Remaining = 0
    private var packBytesRead = 0L

    init {
        require(maxPackBytes > 0) { "maxPackBytes must be positive" }
    }

    fun readChunk(dst: ByteArray): Int {
        require(dst.isNotEmpty()) { "Destination buffer must not be empty" }
        if (finished) return -1
        while (true) {
            if (band1Remaining > 0) {
                val n = input.read(dst, 0, minOf(band1Remaining, dst.size))
                requireGit(n >= 0) { "Truncated pkt-line payload" }
                if (n == 0) continue
                band1Remaining -= n
                return n
            }
            val length = readPktLineLength(input, header)
            if (!inPackfile) {
                when (length) {
                    -1, 0, 2 -> throw GitProtocolException("Missing packfile in Git fetch response")
                    1 -> continue
                    else -> {
                        val line = readExactBytes(input, length - 4).decodeUtf8Strict().trimEnd('\r', '\n')
                        requireGit(!line.startsWith("ERR ")) { "Git server error: ${line.removePrefix("ERR ").trim()}" }
                        if (line == "packfile") inPackfile = true
                    }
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
                    val payloadLen = length - 4
                    requireGit(payloadLen > 0) { "Empty sideband packet" }
                    val band = input.read()
                    requireGit(band >= 0) { "Truncated sideband packet" }
                    val dataLen = payloadLen - 1
                    when (band) {
                        1 -> {
                            packBytesRead += dataLen.toLong()
                            requireGit(packBytesRead <= maxPackBytes.toLong()) { "Git packfile exceeds byte limit" }
                            band1Remaining = dataLen
                        }
                        2 -> drainExact(input, dataLen, drainScratch)
                        3 -> {
                            val msg = readExactBytes(input, dataLen).decodeToString(throwOnInvalidSequence = false).trim()
                            throw GitProtocolException("Git server error: $msg")
                        }
                        else -> throw GitProtocolException("Unexpected sideband channel $band")
                    }
                }
            }
        }
    }
}

private class PackReader(
    private val fill: (ByteArray) -> Int,
) : Closeable {
    private val buf = ByteArray(PACK_BUFFER_BYTES)
    private val probe = ByteArray(1)
    private val inflater = Inflater()
    private val packDigest = MessageDigest.getInstance("SHA-1")
    private var pos = 0
    private var limit = 0
    private var eof = false
    var position: Long = 0L
        private set

    private fun ensureAvailable(): Boolean {
        if (pos < limit) return true
        if (eof) return false
        while (true) {
            val n = fill(buf)
            if (n < 0) {
                eof = true
                return false
            }
            if (n > 0) {
                pos = 0
                limit = n
                return true
            }
        }
    }

    fun readBodyByte(): Int {
        requireGit(ensureAvailable()) { "Truncated packfile" }
        val b = buf[pos++]
        packDigest.update(b)
        position++
        return b.toInt() and 0xFF
    }

    fun readBytes(dst: ByteArray, offset: Int, length: Int, hash: Boolean = true) {
        var remaining = length
        var dstPos = offset
        while (remaining > 0) {
            requireGit(ensureAvailable()) { "Truncated packfile" }
            val n = minOf(remaining, limit - pos)
            System.arraycopy(buf, pos, dst, dstPos, n)
            if (hash) packDigest.update(buf, pos, n)
            pos += n
            position += n.toLong()
            dstPos += n
            remaining -= n
        }
    }

    fun readIntBE(): Int =
        (readBodyByte() shl 24) or (readBodyByte() shl 16) or (readBodyByte() shl 8) or readBodyByte()

    fun inflateExact(expectedSize: Int): ByteArray {
        inflater.reset()
        val out = ByteArray(expectedSize)
        var written = 0
        while (!inflater.finished()) {
            if (inflater.needsInput()) {
                requireGit(ensureAvailable()) { "Truncated zlib stream in packfile" }
                val feedStart = pos
                val feedLen = limit - pos
                inflater.setInput(buf, feedStart, feedLen)
                try {
                    while (!inflater.finished() && !inflater.needsInput()) {
                        val n = try {
                            if (written < expectedSize) {
                                inflater.inflate(out, written, expectedSize - written)
                            } else {
                                val extra = inflater.inflate(probe, 0, 1)
                                requireGit(extra == 0) { "Inflated object exceeds declared size" }
                                0
                            }
                        } catch (failure: DataFormatException) {
                            throw GitProtocolException("Invalid zlib stream in packfile", failure)
                        }
                        written += n
                        if (n == 0 && !inflater.finished() && !inflater.needsInput()) {
                            requireGit(!inflater.needsDictionary()) { "Unsupported zlib dictionary in packfile" }
                            throw GitProtocolException("Truncated zlib stream in packfile")
                        }
                    }
                } finally {
                    val consumed = feedLen - inflater.remaining
                    if (consumed > 0) {
                        packDigest.update(buf, feedStart, consumed)
                        pos = feedStart + consumed
                        position += consumed.toLong()
                    }
                }
            }
        }
        requireGit(written == expectedSize) { "Inflated object size mismatch" }
        requireGit(inflater.bytesRead > 0L) { "Invalid zlib consumed length" }
        return out
    }

    fun verifyTrailerAndEof() {
        val expected = packDigest.digest()
        val actual = ByteArray(SHA1_BYTES)
        readBytes(actual, 0, SHA1_BYTES, hash = false)
        requireGit(!ensureAvailable()) { "Unexpected trailing bytes in packfile" }
        requireGit(expected.contentEquals(actual)) { "Packfile checksum mismatch" }
    }

    override fun close() = inflater.end()
}

private class ResolvedEntry(val obj: GitObject, val sha: String, val offset: Long, val depth: Int)
private class PendingDelta(val offset: Long, val delta: ByteArray)

internal fun readPackfile(
    input: InputStream,
    maxPackBytes: Int,
    maxObjects: Int,
    maxObjectBytes: Int,
    maxTotalBytes: Int,
    maxDeltaDepth: Int,
): Map<String, GitObject> = readPackfile(
    fill = SidebandReader(input, maxPackBytes)::readChunk,
    maxObjects = maxObjects,
    maxObjectBytes = maxObjectBytes,
    maxTotalBytes = maxTotalBytes,
    maxDeltaDepth = maxDeltaDepth,
)

internal fun readPackfile(
    pack: ByteArray,
    maxObjects: Int,
    maxObjectBytes: Int,
    maxTotalBytes: Int,
    maxDeltaDepth: Int,
): Map<String, GitObject> = readPackfile(
    fill = pack.inputStream()::read,
    maxObjects = maxObjects,
    maxObjectBytes = maxObjectBytes,
    maxTotalBytes = maxTotalBytes,
    maxDeltaDepth = maxDeltaDepth,
)

internal fun readPackfile(
    fill: (ByteArray) -> Int,
    maxObjects: Int,
    maxObjectBytes: Int,
    maxTotalBytes: Int,
    maxDeltaDepth: Int,
): Map<String, GitObject> = PackReader(fill).use { reader ->
    requireGit(reader.readIntBE() == PACK_MAGIC) { "Invalid packfile header" }
    val version = reader.readIntBE()
    requireGit(version == 2) { "Unsupported packfile version $version" }
    val count = reader.readIntBE()
    requireGit(count in 0..maxObjects) { "Packfile object count out of bounds: $count" }

    val objectDigest = MessageDigest.getInstance("SHA-1")
    val resolvedBySha = HashMap<String, GitObject>(count)
    val depthBySha = HashMap<String, Int>(count)
    val resolvedByOffset = HashMap<Long, ResolvedEntry>(count)
    val pendingBySha = HashMap<String, MutableList<PendingDelta>>()
    val pendingByOffset = HashMap<Long, MutableList<PendingDelta>>()
    val unresolvedOffsets = HashSet<Long>()
    val queue = ArrayDeque<ResolvedEntry>()
    val shaBuf = ByteArray(SHA1_BYTES)
    var totalInflatedBytes = 0L
    var totalResolvedBytes = 0L

    fun recordAndEnqueue(offset: Long, obj: GitObject, depth: Int) {
        totalResolvedBytes += obj.data.size.toLong()
        requireGit(totalResolvedBytes <= maxTotalBytes.toLong()) { "Expanded packfile exceeds size limit" }
        val sha = gitObjectSha1(objectDigest, obj.type, obj.data)
        unresolvedOffsets.remove(offset)
        val entry = ResolvedEntry(obj, sha, offset, depth)
        resolvedByOffset[offset] = entry
        resolvedBySha[sha] = obj
        depthBySha[sha] = minOf(depthBySha[sha] ?: Int.MAX_VALUE, depth)
        queue.addLast(entry)
    }

    fun applyAndEnqueue(base: GitObject, baseDepth: Int, deltaOffset: Long, deltaBytes: ByteArray) {
        val chainDepth = baseDepth + 1
        requireGit(chainDepth <= maxDeltaDepth) { "Packfile delta chain exceeds max depth" }
        val maxTarget = minOf(maxObjectBytes.toLong(), (maxTotalBytes.toLong() - totalResolvedBytes).coerceAtLeast(0L)).toInt()
        val patched = applyDelta(base.data, deltaBytes, maxTarget)
        recordAndEnqueue(deltaOffset, GitObject(base.type, patched), chainDepth)
    }

    fun drainQueue() {
        while (queue.isNotEmpty()) {
            val base = queue.removeFirst()
            pendingByOffset.remove(base.offset)?.forEach { applyAndEnqueue(base.obj, base.depth, it.offset, it.delta) }
            pendingBySha.remove(base.sha)?.forEach { applyAndEnqueue(base.obj, base.depth, it.offset, it.delta) }
        }
    }

    for (index in 0 until count) {
        val objStart = reader.position
        var b = reader.readBodyByte()
        val typeCode = (b ushr 4) and 0x07
        requireGit(typeCode in 1..4 || typeCode == OBJ_OFS_DELTA || typeCode == OBJ_REF_DELTA) {
            "Invalid packfile object type $typeCode"
        }
        var declaredSize = (b and 0x0F).toLong()
        var shift = 4
        while ((b and 0x80) != 0) {
            requireGit(shift <= 28) { "Invalid packfile object size" }
            b = reader.readBodyByte()
            declaredSize = declaredSize or ((b and 0x7F).toLong() shl shift)
            shift += 7
        }
        requireGit(declaredSize in 0L..maxObjectBytes.toLong()) { "Packfile object exceeds size limit" }
        totalInflatedBytes += declaredSize
        requireGit(totalInflatedBytes <= maxTotalBytes.toLong()) { "Expanded packfile exceeds size limit" }
        if (typeCode in 1..4) {
            requireGit(totalResolvedBytes + declaredSize <= maxTotalBytes.toLong()) {
                "Expanded packfile exceeds size limit"
            }
        }

        var baseOffset = -1L
        var baseSha: String? = null
        if (typeCode == OBJ_OFS_DELTA) {
            var ob = reader.readBodyByte()
            var neg = (ob and 0x7F).toLong()
            while ((ob and 0x80) != 0) {
                requireGit(neg <= (objStart ushr 7)) { "OFS_DELTA offset out of bounds" }
                ob = reader.readBodyByte()
                neg = ((neg + 1L) shl 7) or (ob and 0x7F).toLong()
                requireGit(neg <= objStart) { "OFS_DELTA offset out of bounds" }
            }
            baseOffset = objStart - neg
            requireGit(baseOffset in PACK_HEADER_BYTES.toLong() until objStart) { "OFS_DELTA base offset out of bounds" }
            requireGit(baseOffset in resolvedByOffset || baseOffset in unresolvedOffsets) {
                "Missing OFS_DELTA base at offset $baseOffset"
            }
        } else if (typeCode == OBJ_REF_DELTA) {
            reader.readBytes(shaBuf, 0, SHA1_BYTES)
            baseSha = toHex(shaBuf, 0, SHA1_BYTES)
        }

        val inflated = reader.inflateExact(declaredSize.toInt())
        when (typeCode) {
            OBJ_OFS_DELTA -> {
                val base = resolvedByOffset[baseOffset]
                if (base != null) {
                    applyAndEnqueue(base.obj, base.depth, objStart, inflated)
                    drainQueue()
                } else {
                    unresolvedOffsets += objStart
                    pendingByOffset.getOrPut(baseOffset) { mutableListOf() } += PendingDelta(objStart, inflated)
                }
            }
            OBJ_REF_DELTA -> {
                val sha = baseSha!!
                val base = resolvedBySha[sha]
                if (base != null) {
                    applyAndEnqueue(base, depthBySha.getValue(sha), objStart, inflated)
                    drainQueue()
                } else {
                    unresolvedOffsets += objStart
                    pendingBySha.getOrPut(sha) { mutableListOf() } += PendingDelta(objStart, inflated)
                }
            }
            else -> {
                val type = GitObjectType.fromCode(typeCode)
                    ?: throw GitProtocolException("Invalid packfile object type $typeCode")
                recordAndEnqueue(objStart, GitObject(type, inflated), depth = 0)
                drainQueue()
            }
        }
    }

    reader.verifyTrailerAndEof()
    requireGit(pendingByOffset.isEmpty() && pendingBySha.isEmpty()) { "Unresolved delta objects in packfile" }
    resolvedBySha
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
        requireGit(value in 0L..Int.MAX_VALUE.toLong()) { "Delta size overflow" }
        return value.toInt()
    }

    val srcSize = readVarint()
    requireGit(srcSize == base.size) { "Delta source size mismatch" }
    val dstSize = readVarint()
    requireGit(dstSize in 0..maxObjectBytes) { "Delta target size exceeds limit" }

    val out = ByteArray(dstSize)
    var outPos = 0
    while (pos < delta.size) {
        val cmd = delta[pos++].toInt() and 0xFF
        if ((cmd and 0x80) != 0) {
            var cpOff = 0L
            for (i in 0 until 4) {
                if ((cmd and (1 shl i)) != 0) {
                    requireGit(pos < delta.size) { "Truncated delta copy offset" }
                    cpOff = cpOff or ((delta[pos++].toInt() and 0xFF).toLong() shl (i * 8))
                }
            }
            var cpSize = 0L
            for (i in 0 until 3) {
                if ((cmd and (0x10 shl i)) != 0) {
                    requireGit(pos < delta.size) { "Truncated delta copy size" }
                    cpSize = cpSize or ((delta[pos++].toInt() and 0xFF).toLong() shl (i * 8))
                }
            }
            if (cpSize == 0L) cpSize = 0x10000L
            requireGit(cpOff >= 0L && cpSize > 0L && cpOff + cpSize <= base.size.toLong()) {
                "Delta copy out of base bounds"
            }
            requireGit(outPos.toLong() + cpSize <= dstSize.toLong()) { "Delta copy overflows output" }
            System.arraycopy(base, cpOff.toInt(), out, outPos, cpSize.toInt())
            outPos += cpSize.toInt()
        } else if (cmd > 0) {
            requireGit(pos + cmd <= delta.size) { "Delta insert out of delta bounds" }
            requireGit(outPos + cmd <= dstSize) { "Delta insert overflows output" }
            System.arraycopy(delta, pos, out, outPos, cmd)
            pos += cmd
            outPos += cmd
        } else {
            throw GitProtocolException("Reserved delta opcode 0")
        }
    }
    requireGit(outPos == dstSize) { "Delta output size mismatch" }
    return out
}

internal fun parseCommitTreeSha(commitBytes: ByteArray): String {
    var lineStart = 0
    while (lineStart < commitBytes.size) {
        var lineEnd = lineStart
        while (lineEnd < commitBytes.size && commitBytes[lineEnd] != '\n'.code.toByte()) lineEnd++
        val contentEnd = if (lineEnd > lineStart && commitBytes[lineEnd - 1] == '\r'.code.toByte()) lineEnd - 1 else lineEnd
        if (contentEnd == lineStart) break
        if (contentEnd - lineStart >= TREE_HEADER_PREFIX.size &&
            (0 until TREE_HEADER_PREFIX.size).all { commitBytes[lineStart + it] == TREE_HEADER_PREFIX[it] }
        ) {
            val sha = String(commitBytes, lineStart + TREE_HEADER_PREFIX.size, contentEnd - lineStart - TREE_HEADER_PREFIX.size, Charsets.US_ASCII).trim()
            requireGit(SHA1_HEX.matches(sha)) { "Invalid tree SHA in commit: $sha" }
            return sha
        }
        lineStart = lineEnd + 1
    }
    throw GitProtocolException("Missing tree header in commit object")
}

internal fun collectMatchingBlobs(
    objects: Map<String, GitObject>,
    rootTreeSha: String,
    enterDir: (String) -> Boolean,
    includeFile: (String) -> Boolean,
    maxTreeEntries: Int,
    maxFiles: Int,
    maxTreeDepth: Int = 64,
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
            val treeBytes = treeObj.data
            val seenNames = mutableSetOf<String>()
            var pos = 0
            while (pos < treeBytes.size) {
                var space = pos
                while (space < treeBytes.size && treeBytes[space] != ' '.code.toByte()) space++
                requireGit(space > pos && space < treeBytes.size) { "Invalid tree entry mode" }
                val mode = treeBytes.decodeUtf8Strict(pos, space)
                var nul = space + 1
                while (nul < treeBytes.size && treeBytes[nul] != 0.toByte()) nul++
                requireGit(nul > space + 1 && nul + 1 + SHA1_BYTES <= treeBytes.size) { "Truncated tree entry" }
                val name = treeBytes.decodeUtf8Strict(space + 1, nul)
                requireGit(name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\\' !in name) {
                    "Unsafe tree entry name: $name"
                }
                val shaOffset = nul + 1
                pos = shaOffset + SHA1_BYTES

                walkedEntries++
                requireGit(walkedEntries <= maxTreeEntries) { "Git tree entry count exceeds limit" }
                requireGit(seenNames.add(name)) { "Duplicate tree entry $name" }
                val path = if (prefix.isEmpty()) name else "$prefix/$name"
                when (mode) {
                    "40000", "040000" -> if (enterDir(path)) walk(toHex(treeBytes, shaOffset, SHA1_BYTES), path, depth + 1)
                    "100644", "100755" -> if (includeFile(path)) {
                        requireGit(matched.size < maxFiles) { "Matched file count exceeds limit" }
                        matched[path] = toHex(treeBytes, shaOffset, SHA1_BYTES)
                    }
                    // Ignore symlinks (120000) and submodules/gitlinks (160000).
                    else -> Unit
                }
            }
        } finally {
            activeTrees.remove(treeSha)
        }
    }

    walk(rootTreeSha, "", depth = 0)
    return matched
}

private fun gitObjectSha1(digest: MessageDigest, type: GitObjectType, data: ByteArray): String {
    digest.reset()
    digest.update("${type.gitName} ${data.size}\u0000".toByteArray(Charsets.US_ASCII))
    digest.update(data)
    return toHex(digest.digest(), 0, SHA1_BYTES)
}

internal fun gitObjectSha1(type: GitObjectType, data: ByteArray): String =
    gitObjectSha1(MessageDigest.getInstance("SHA-1"), type, data)

internal fun sha1(bytes: ByteArray, offset: Int, length: Int): ByteArray {
    val digest = MessageDigest.getInstance("SHA-1")
    digest.update(bytes, offset, length)
    return digest.digest()
}

internal fun toHex(bytes: ByteArray, offset: Int, length: Int): String {
    val chars = CharArray(length * 2)
    for (i in 0 until length) {
        val v = bytes[offset + i].toInt() and 0xFF
        chars[i * 2] = HEX_CHARS[v ushr 4]
        chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
    }
    return String(chars)
}
