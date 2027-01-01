package com.fourkhdhub

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

// TBox sometimes wraps one MKV in a ZIP or ZIP64 stream of fixed-size, uncompressed
// DEFLATE blocks. Only that layout can be mapped directly to video byte ranges.
internal class ArchiveVideo private constructor(
    val size: Long, private val offset: Long, private val remote: URL
) {
    private fun archiveOffset(position: Long) = offset + position / BLOCK * (BLOCK + 5)
    // The player reopens the header and seeks to the cue table when resuming.
    // Retain only the first and last eight decoded blocks per session (512 KiB).
    private val metadata = ConcurrentHashMap<Long, ByteArray>()

    fun copy(start: Long, end: Long, out: OutputStream) {
        require(start in 0 until size && end in start until size)
        var position = start
        while (position <= end) {
            val cached = metadata[position / BLOCK]
            if (cached != null) {
                val skip = (position % BLOCK).toInt()
                val count = minOf(cached.size - skip.toLong(), end - position + 1).toInt()
                out.write(cached, skip, count)
                position += count
                continue
            }
            val lastBlock = minOf(end / BLOCK, position / BLOCK + 511)
            val lastByte = archiveOffset(lastBlock * BLOCK) + 4 + minOf(BLOCK.toLong(), size - lastBlock * BLOCK)
            range(remote, archiveOffset(position), lastByte) { input, _ ->
                position = copyBlocks(input, out, position, end, size, lastBlock) { block, bytes, length ->
                    if (block < 8 || block > (size - 1) / BLOCK - 8) {
                        metadata.putIfAbsent(block, bytes.copyOf(length))
                    }
                }
            }
        }
    }

    companion object {
        private const val BLOCK = 32768
        private const val SAMPLE = 4096
        private fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 65535

        private fun <T> range(url: URL, start: Long, end: Long, read: (InputStream, Long) -> T): T {
            val c = url.openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 8000
                c.readTimeout = 15000
                c.setRequestProperty("Range", "bytes=$start-$end")
                c.setRequestProperty("Accept-Encoding", "identity")
                if (c.responseCode != 206) throw IOException("No byte range")
                val header = c.getHeaderField("Content-Range").orEmpty()
                if (!header.startsWith("bytes $start-$end/")) throw IOException("Incorrect range")
                return c.inputStream.use { read(it, header.substringAfter('/').toLong()) }
            } finally {
                c.disconnect()
            }
        }

        fun inspect(url: URL): ArchiveVideo? {
            if (url.protocol != "https" || !url.host.endsWith(".workers.dev")) return null
            val head = ByteArray(SAMPLE)
            val total = range(url, 0, SAMPLE - 1L) { input, length ->
                DataInputStream(input).readFully(head)
                length
            }
            if (total < SAMPLE * 2 || head[0] != 80.toByte() || head[1] != 75.toByte()) return null
            val tail = ByteArray(SAMPLE)
            range(url, total - SAMPLE, total - 1) { input, _ -> DataInputStream(input).readFully(tail) }
            return parse(url, head, tail, total)
        }

        fun parse(url: URL, head: ByteArray, tail: ByteArray, total: Long): ArchiveVideo? {
            val h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            val t = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
            if (head.size < 40 || tail.size < 80 || h.getInt(0) != 0x04034b50 ||
                h.u16(6) and 1 != 0 || h.u16(8) != 8) return null
            val offset = 30 + h.u16(26) + h.u16(28)
            if (offset + 13 > head.size || h.get(offset).toInt() != 0 ||
                h.u16(offset + 1) != BLOCK || h.u16(offset + 3) != 65535 - BLOCK) return null
            if (!Playback.videoHeader(head.copyOfRange(offset + 5, offset + 13))) return null
            val index = (tail.size - 46 downTo 24).firstOrNull { t.getInt(it) == 0x02014b50 } ?: return null
            val zip64 = t.getInt(index + 20) == -1 && t.getInt(index + 24) == -1
            val descriptor = if (zip64) 24 else 16
            if (t.getInt(index - descriptor) != 0x08074b50) return null
            val (length, compressed) = if (zip64) {
                val extra = index + 46 + t.u16(index + 28)
                if (extra + 20 > tail.size || t.u16(extra) != 1 || t.u16(extra + 2) < 16) return null
                t.getLong(extra + 4) to t.getLong(extra + 12)
            } else {
                (t.getInt(index + 24).toLong() and 0xffffffffL) to
                    (t.getInt(index + 20).toLong() and 0xffffffffL)
            }
            if (length !in BLOCK.toLong()..(256L shl 30)) return null
            if (compressed != length + 5 * ((length + BLOCK - 1) / BLOCK)) return null
            if (offset + compressed + descriptor != total - tail.size + index) return null
            return ArchiveVideo(length, offset.toLong(), url)
        }

        internal fun copyBlocks(
            input: InputStream, out: OutputStream, start: Long, end: Long, size: Long, lastBlock: Long,
            onBlock: ((Long, ByteArray, Int) -> Unit)? = null
        ): Long {
            val data = DataInputStream(input)
            val bytes = ByteArray(BLOCK)
            var pos = start
            while (pos <= end && pos / BLOCK <= lastBlock) {
                val skip = (pos % BLOCK).toInt()
                val length = minOf(BLOCK.toLong(), size - pos + skip).toInt()
                val final = pos - skip + length == size
                if (data.read() != (if (final) 1 else 0) ||
                    data.read() + data.read() * 256 != length ||
                    data.read() + data.read() * 256 != 65535 - length) throw IOException("Unsupported ZIP block")
                data.readFully(bytes, 0, length)
                onBlock?.invoke(pos / BLOCK, bytes, length)
                val count = minOf(length - skip.toLong(), end - pos + 1).toInt()
                out.write(bytes, skip, count)
                pos += count
            }
            return pos
        }
    }
}
