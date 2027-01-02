package com.katworld

import java.io.DataInputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Read the index and the selected member only. No files are extracted to disk.
internal typealias ReadRange = (Long, Int) -> ByteArray

private fun ByteArray.le() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
private fun ByteBuffer.u16(pos: Int) = getShort(pos).toInt() and 65535
private fun ByteBuffer.u32(pos: Int) = getInt(pos).toLong() and 0xffffffffL
private const val BLOCK = 32768
private const val MAX32 = 0xffffffffL

internal class PikaArchive private constructor(
    private val entries: List<Entry>, private val limit: Long, private val read: ReadRange
) {
    private data class Entry(val name: String, val offset: Long, val size: Long, val method: Int) {
        fun number(season: Int): Part? {
            val path = name.replace('_', ' ')
            val file = path.substringAfterLast('/').substringBeforeLast('.').trim()
            val parent = Regex("""(?i)\b(?:season|s)[ .-]*(\d{1,3})\b""")
                .find(path.substringBeforeLast('/', ""))?.groupValues?.get(1)?.toIntOrNull() ?: season
            return file.part(parent) ?: file.toIntOrNull()?.takeIf { it in 1..999 }?.let { Part(parent, it) }
        }
    }

    fun parts(season: Int) = entries.mapNotNull { it.number(season) }.distinct()

    fun open(target: Part?, pack: Boolean): Video? {
        val entry = if (target == null) entries.singleOrNull() else
            entries.firstOrNull { it.number(target.season) == target }
                ?: entries.singleOrNull()?.takeIf { !pack && it.number(target.season) == null }
        entry ?: return null
        val local = read(entry.offset, 30).le()
        if (local.getInt(0) != 0x04034b50 || local.u16(6) and 1 != 0 ||
            local.u16(8) != entry.method) return null
        val start = entry.offset + 30 + local.u16(26) + local.u16(28)
        val overhead = if (entry.method == 8) ((entry.size + BLOCK - 1) / BLOCK) * 5 else 0L
        if (start + entry.size + overhead > limit) return null
        val video = Video(entry.size, start, entry.method == 8, read)
        val first = read(start, if (entry.method == 8) 13 else 8)
        val bytes = if (entry.method == 8) {
            val n = minOf(entry.size, BLOCK.toLong()).toInt()
            if (first[0].toInt() != (if (entry.size <= BLOCK) 1 else 0) ||
                first.le().u16(1) != n || first.le().u16(3) != 65535 - n) return null
            first.copyOfRange(5, 13)
        } else first
        return when {
            bytes.le().getInt(0) == 0xa3df451a.toInt() -> video
            String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp" -> video.apply { mp4 = true }
            else -> null
        }
    }

    internal class Video(val size: Long, private val offset: Long, private val blocks: Boolean,
                         private val read: ReadRange) {
        var mp4 = false
        // The same stored DEFLATE block layout as 4KHDHub's TBox files.
        // Ordinary compressed streams cannot be sought by byte offset.
        fun slice(position: Long, count: Int): ByteArray {
            require(position >= 0 && count in 1..1048576 && position <= size - count)
            if (!blocks) return read(offset + position, count)
            val first = position / BLOCK
            val last = (position + count - 1) / BLOCK
            val length = minOf((last + 1) * BLOCK, size) - first * BLOCK + 5 * (last - first + 1)
            val bytes = read(offset + first * (BLOCK + 5), length.toInt())
            val input = bytes.le()
            val out = ByteArray(count)
            var cursor = 0
            var written = 0
            for (index in first..last) {
                val n = minOf(size - index * BLOCK, BLOCK.toLong()).toInt()
                val final = index * BLOCK + n == size
                require(input.get(cursor).toInt() == (if (final) 1 else 0) &&
                    input.u16(cursor + 1) == n && input.u16(cursor + 3) == 65535 - n)
                val skip = if (index == first) (position % BLOCK).toInt() else 0
                val take = minOf(n - skip, count - written)
                bytes.copyInto(out, written, cursor + 5 + skip, cursor + 5 + skip + take)
                written += take
                cursor += 5 + n
            }
            return out
        }

        fun copy(start: Long, end: Long, output: OutputStream) {
            var pos = start
            while (pos <= end) {
                val chunk = slice(pos, minOf(1048576L, end - pos + 1).toInt())
                output.write(chunk)
                pos += chunk.size
            }
        }
    }

    companion object {
        fun read(link: String, ref: String): PikaArchive {
            val url = URL(link)
            require(url.protocol == "https" && url.userInfo == null && url.port in listOf(-1, 443))
            require(InetAddress.getAllByName(url.host).none {
                it.isAnyLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress ||
                    it.isSiteLocalAddress || it.isMulticastAddress
            })
            var size = 0L
            val range: ReadRange = { start, count ->
                val end = start + count - 1
                val connection = url.openConnection() as HttpURLConnection
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 7000
                    connection.readTimeout = 15000
                    connection.setRequestProperty("Range", "bytes=$start-$end")
                    connection.setRequestProperty("Accept-Encoding", "identity")
                    connection.setRequestProperty("Referer", ref)
                    require(connection.responseCode == 206)
                    val header = connection.getHeaderField("Content-Range").orEmpty()
                    if (size == 0L) size = header.substringAfter('/').toLong()
                    require(header == "bytes $start-$end/$size")
                    ByteArray(count).also { bytes ->
                        DataInputStream(connection.inputStream).use { it.readFully(bytes) }
                    }
                } finally {
                    connection.disconnect()
                }
            }
            require(range(0, 4).le().getInt(0) == 0x04034b50)
            return parse(size, range)
        }

        internal fun parse(size: Long, read: ReadRange): PikaArchive {
            require(size in 52L..(512L shl 30))
            val last = read(size - 22, 22).le()
            val length = if (last.getInt(0) == 0x06054b50 && last.u16(20) == 0) 22
                else minOf(size, 65557L).toInt()
            val tail = if (length == 22) last else read(size - length, length).le()
            val eocd = (length - 22 downTo 0).first {
                tail.getInt(it) == 0x06054b50 && it + 22 + tail.u16(it + 20) == length
            }
            require(tail.getInt(eocd + 4) == 0)
            var total = tail.u16(eocd + 10).toLong()
            var bytes = tail.u32(eocd + 12)
            var offset = tail.u32(eocd + 16)
            val end = size - length + eocd
            if (bytes == MAX32 || offset == MAX32 || total == 65535L) {
                require(end >= 20)
                val locator = read(end - 20, 20).le()
                require(locator.getInt(0) == 0x07064b50 && locator.getInt(16) == 1)
                val index = locator.getLong(8)
                require(index in 0..end - 76)
                val extended = read(index, 56).le()
                require(extended.getInt(0) == 0x06064b50 && extended.getLong(16) == 0L)
                total = extended.getLong(32)
                bytes = extended.getLong(40)
                offset = extended.getLong(48)
            }
            require(total in 1..4096 && bytes in 46..2097152 && offset in 0..end - bytes)
            val directory = read(offset, bytes.toInt()).le()
            val entries = mutableListOf<Entry>()
            var pos = 0
            repeat(total.toInt()) {
                val p = pos
                require(p + 46 <= bytes && directory.getInt(p) == 0x02014b50)
                val method = directory.u16(p + 10)
                val nameSize = directory.u16(p + 28)
                val extra = p + 46 + nameSize
                val finish = extra + directory.u16(p + 30)
                pos = finish + directory.u16(p + 32)
                require(pos <= bytes)
                if (directory.u16(p + 8) and 1 != 0 || method !in listOf(0, 8)) return@repeat
                val name = String(directory.array(), p + 46, nameSize, Charsets.UTF_8)
                if (!Regex("""(?i)\.(mkv|mp4|m4v|webm)$""").containsMatchIn(name)) return@repeat
                var unpacked = directory.u32(p + 24)
                var packed = directory.u32(p + 20)
                var local = directory.u32(p + 42)
                if (MAX32 in listOf(unpacked, packed, local)) {
                    var at = extra
                    while (at + 4 <= finish && directory.u16(at) != 1) at += 4 + directory.u16(at + 2)
                    require(at + 4 <= finish)
                    val stop = at + 4 + directory.u16(at + 2)
                    at += 4
                    fun extended(value: Long): Long {
                        if (value != MAX32) return value
                        require(at + 8 <= stop && stop <= finish)
                        at += 8
                        return directory.getLong(at - 8)
                    }
                    unpacked = extended(unpacked)
                    packed = extended(packed)
                    local = extended(local)
                }
                if (unpacked !in 8..size || local !in 0..offset - 30) return@repeat
                val overhead = if (method == 8) 5 * ((unpacked + BLOCK - 1) / BLOCK) else 0L
                if (packed == unpacked + overhead) entries.add(Entry(name, local, unpacked, method))
            }
            return PikaArchive(entries, offset, read)
        }
    }
}
