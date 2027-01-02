package com.katworld

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// One random, loopback-only resource per fallback. Never accept a destination
// URL from the client. Stop listening after the player disconnects and goes idle.
internal object PikaStream {
    private val sessions = Semaphore(4)

    fun serve(video: PikaArchive.Video): String? {
        if (!sessions.tryAcquire()) return null
        val server = try {
            ServerSocket(0, 3, InetAddress.getByName("127.0.0.1"))
        } catch (e: IOException) {
            sessions.release()
            throw e
        }
        val path = "/${UUID.randomUUID()}/video.${if (video.mp4) "mp4" else "mkv"}"
        thread(isDaemon = true, name = "PikaHD playback") {
            try {
                val slots = Semaphore(3)
                server.soTimeout = 120_000
                while (true) {
                    val socket = try {
                        server.accept()
                    } catch (_: SocketTimeoutException) {
                        if (slots.availablePermits() == 3) break else continue
                    }
                    // A seek can arrive while the old range is still disconnecting.
                    if (!slots.tryAcquire(3, TimeUnit.SECONDS)) {
                        socket.close()
                        continue
                    }
                    thread(isDaemon = true, name = "PikaHD range") {
                        try {
                            socket.use { serve(it, path, video) }
                        } catch (_: Exception) {
                            // Closing a request when seeking or leaving the player is normal.
                        } finally {
                            slots.release()
                        }
                    }
                }
            } finally {
                server.close()
                sessions.release()
            }
        }
        return "http://127.0.0.1:${server.localPort}$path"
    }

    private fun serve(socket: Socket, path: String, video: PikaArchive.Video) {
        socket.soTimeout = 5000
        val input = socket.getInputStream().buffered()
        val header = StringBuilder()
        while (!header.endsWith("\r\n\r\n")) {
            val byte = input.read()
            if (byte < 0 || header.length >= 8192) return
            header.append(byte.toChar())
        }
        val request = header.lines()
        val first = request.first().split(' ')
        if (first.getOrNull(1) != path || first[0] !in listOf("GET", "HEAD")) return
        val range = request.firstOrNull { it.startsWith("Range:", true) }
        val parts = range?.substringAfter(':')?.trim()?.let {
            Regex("""bytes=(\d+)-(\d*)""").matchEntire(it)?.groupValues
        }
        val start = parts?.get(1)?.toLongOrNull() ?: 0L
        val end = minOf(parts?.get(2)?.toLongOrNull() ?: video.size - 1, video.size - 1)
        val output = socket.getOutputStream()
        if (range != null && (parts == null || start > end)) {
            output.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */${video.size}\r\n\r\n".toByteArray())
            return
        }
        val response = buildString {
            if (range == null) append("HTTP/1.1 200 OK\r\n")
            else append("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $start-$end/${video.size}\r\n")
            append("Content-Type: ${if (video.mp4) "video/mp4" else "video/x-matroska"}\r\nAccept-Ranges: bytes\r\n")
            append("Content-Length: ${end - start + 1}\r\nConnection: close\r\n\r\n")
        }
        output.write(response.toByteArray())
        if (first[0] == "GET") video.copy(start, end, output)
    }
}
