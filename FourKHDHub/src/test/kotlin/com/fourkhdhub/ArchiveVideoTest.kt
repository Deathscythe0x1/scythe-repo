package com.fourkhdhub

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class ArchiveVideoTest {
    @Test fun standardZipUsesUnsignedSizesAboveTwoGiB() {
        val url = java.net.URL("https://example.org/video")
        val head = java.nio.ByteBuffer.allocate(128).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        head.putInt(0, 0x04034b50).putShort(8, 8)
        head.putShort(31, 32768.toShort()).putShort(33, 32767)
        head.position(35)
        head.put(byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte()))
        val tail = java.nio.ByteBuffer.allocate(128).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val size = 2726011316L
        val packed = size + 5 * ((size + 32767) / 32768)
        tail.putInt(16, 0x08074b50).putInt(32, 0x02014b50)
        tail.putInt(52, packed.toInt()).putInt(56, size.toInt())
        val total = 30L + packed + 16 + 96
        assertEquals(size, ArchiveVideo.parse(url, head.array(), tail.array(), total)?.size)
        assertNull(ArchiveVideo.parse(url, head.array(), tail.array(), total + 1))
    }

    @Test fun smallerUhdAndNonRemuxSourcesComeFirst() {
        val small = Source.from("2160p HEVC", "", "2.54 GB")
        assertTrue(small.priority < Source.from("2160p HEVC", "", "8.17 GB").priority)
        assertTrue(Source.from("1080p x264", "", "6 GB").priority <
            Source.from("1080p AVC REMUX", "", "24 GB").priority)
    }

    @Test fun unalignedSeekSpansTwoStoredBlocks() {
        val content = ByteArray(33000) { (it % 213).toByte() }
        val zip = ByteArrayOutputStream()
        for (pos in content.indices step 32768) {
            val length = minOf(32768, content.size - pos)
            zip.write(if (pos + length == content.size) 1 else 0)
            zip.write(length)
            zip.write(length shr 8)
            zip.write(length.inv())
            zip.write(length.inv() shr 8)
            zip.write(content, pos, length)
        }
        val out = ByteArrayOutputStream()
        val blocks = mutableMapOf<Long, ByteArray>()
        val end = ArchiveVideo.copyBlocks(zip.toByteArray().inputStream(), out, 32754, 32842, content.size.toLong(), 1) { index, bytes, length ->
            blocks[index] = bytes.copyOf(length)
        }
        assertArrayEquals(content.copyOfRange(0, 32768), blocks[0L])
        assertArrayEquals(content.copyOfRange(32768, content.size), blocks[1L])
        assertEquals(32843L, end)
        assertArrayEquals(content.copyOfRange(32754, 32843), out.toByteArray())
    }

    @Test(expected = IOException::class)
    fun compressedOrInvalidBlocksAreRejected() {
        ArchiveVideo.copyBlocks(byteArrayOf(3, 0, 0, 0, 0).inputStream(), ByteArrayOutputStream(), 0, 16, 64, 0)
    }
}
