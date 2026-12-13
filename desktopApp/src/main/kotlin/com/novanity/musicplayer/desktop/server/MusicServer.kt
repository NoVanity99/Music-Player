package com.novanity.musicplayer.desktop.server

import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Serves a [FolderLibrary] the way the cloud did, so every app works with it unchanged:
 *
 *   GET /library            the song list (with an ETag, so unchanged lists cost nothing)
 *   GET /library/version    changes whenever the song list does
 *   GET /stream/:id         a song's audio, with Range support for seeking
 *   GET /cover/:id          cover art
 *   GET /art/:id.jpg        a cover without the key (Discord fetches it itself)
 *
 * Everything but /art needs the app's access key in the `X-App-Key` header.
 *
 * A small HTTP/1.1 server of its own (one request per connection), because players open a new
 * connection for every seek while the last one is still being written, and the JDK's built-in
 * server sometimes dropped those.
 */
class MusicServer(private val library: FolderLibrary, private val key: String, port: Int) {
    private val socket = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(port), 128)
    }
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "music-server").apply { isDaemon = true } }
    @Volatile private var running = false

    val port: Int get() = socket.localPort

    fun start() {
        running = true
        Thread({
            while (running) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                pool.execute { serve(client) }
            }
        }, "music-server-accept").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        runCatching { socket.close() }
        pool.shutdownNow()
    }

    private class Request(val method: String, val path: String, val headers: Map<String, String>) {
        fun header(name: String) = headers[name.lowercase()]
    }

    private class Reply(val out: OutputStream, val head: Boolean) {
        val headers = linkedMapOf(
            "Access-Control-Allow-Origin" to "*",
            "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
            "Access-Control-Allow-Headers" to "$KEY_HEADER, Range, If-None-Match",
            "Access-Control-Expose-Headers" to "Content-Length, Content-Range, Accept-Ranges, ETag",
            "Connection" to "close",
        )

        fun begin(status: Int, length: Long) {
            headers["Content-Length"] = length.toString()
            val text = buildString {
                append("HTTP/1.1 ").append(status).append(' ').append(REASONS[status] ?: "OK").append("\r\n")
                headers.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
                append("\r\n")
            }
            out.write(text.toByteArray(Charsets.ISO_8859_1))
        }

        fun send(status: Int, body: ByteArray = ByteArray(0)) {
            begin(status, body.size.toLong())
            if (!head) out.write(body)
        }

        fun json(status: Int, body: String) {
            headers["Content-Type"] = "application/json; charset=utf-8"
            headers["Cache-Control"] = "no-store"
            send(status, body.toByteArray())
        }
    }

    private fun serve(client: Socket) {
        client.use { s ->
            try {
                s.soTimeout = 30_000
                s.tcpNoDelay = true
                val request = readRequest(s.getInputStream()) ?: return
                val out = BufferedOutputStream(s.getOutputStream(), 1 shl 16)
                val reply = Reply(out, request.method == "HEAD")
                try {
                    handle(request, reply)
                } catch (e: IOException) {
                    throw e
                } catch (e: Exception) {
                    runCatching { reply.json(500, """{"error":"server_error"}""") }
                }
                out.flush()
            } catch (_: IOException) {
                // the player hung up (a seek or skip): nothing to do
            }
        }
    }

    /** The request line and headers (there's never a body). Null for a broken request. */
    private fun readRequest(input: InputStream): Request? {
        val lines = ArrayList<String>()
        val line = StringBuilder()
        var total = 0
        while (true) {
            val c = input.read()
            if (c < 0) return null
            if (++total > 32 * 1024) return null
            if (c == '\n'.code) {
                val text = line.toString().trimEnd('\r')
                line.setLength(0)
                if (text.isEmpty()) break
                lines += text
            } else {
                line.append(c.toChar())
            }
        }
        val parts = lines.firstOrNull()?.split(' ') ?: return null
        if (parts.size < 2) return null
        val headers = lines.drop(1).mapNotNull { h ->
            val i = h.indexOf(':')
            if (i <= 0) null else h.substring(0, i).trim().lowercase() to h.substring(i + 1).trim()
        }.toMap()
        val rawPath = parts[1].substringBefore('?')
        val path = runCatching { URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8") }.getOrDefault(rawPath)
        return Request(parts[0].uppercase(), path, headers)
    }

    private fun handle(req: Request, reply: Reply) {
        if (req.method == "OPTIONS") return reply.send(204)
        if (req.method != "GET" && req.method != "HEAD") {
            reply.headers["Allow"] = "GET, HEAD, OPTIONS"
            return reply.json(405, """{"error":"method_not_allowed"}""")
        }
        val path = req.path.trimEnd('/').ifEmpty { "/" }

        Regex("^/art/([a-f0-9]{16,64})(?:\\.jpg)?$").find(path)?.let { m ->
            return sendFile(req, reply, library.coverFile(m.groupValues[1]), "image/jpeg")
        }
        if (!sameKey(req.header(KEY_HEADER).orEmpty(), key)) {
            return reply.json(401, """{"error":"unauthorized","message":"Missing or wrong access key"}""")
        }
        when {
            path == "/library" -> {
                val body = library.body
                val etag = "\"${library.version}\""
                reply.headers["Content-Type"] = "application/json; charset=utf-8"
                reply.headers["Cache-Control"] = "private, no-cache"
                reply.headers["ETag"] = etag
                if (req.header("If-None-Match")?.removePrefix("W/") == etag) return reply.send(304)
                reply.send(200, body)
            }
            path == "/library/version" -> reply.json(200, """{"version":"${library.version}"}""")
            path.startsWith("/stream/") -> {
                val id = path.removePrefix("/stream/")
                val song = library.songs.firstOrNull { it.id == id }
                sendFile(req, reply, library.fileFor(id), song?.mime ?: "application/octet-stream")
            }
            path.startsWith("/cover/") -> sendFile(req, reply, library.coverFile(path.removePrefix("/cover/")), "image/jpeg")
            else -> reply.json(404, """{"error":"not_found"}""")
        }
    }

    /** A whole file or the requested part of it. */
    private fun sendFile(req: Request, reply: Reply, file: File?, type: String) {
        if (file == null || !file.isFile) return reply.json(404, """{"error":"not_found","message":"No such song or cover"}""")
        val size = file.length()
        reply.headers["Content-Type"] = type
        reply.headers["Accept-Ranges"] = "bytes"
        reply.headers["Cache-Control"] = "public, max-age=31536000, immutable"
        val range = req.header("Range")?.let { parseRange(it, size) }
        if (isInvalid(range)) {
            reply.headers["Content-Range"] = "bytes */$size"
            return reply.send(416)
        }
        val (start, end) = (range as? LongRange)?.let { it.first to it.last } ?: (0L to size - 1)
        val length = if (size == 0L) 0L else end - start + 1
        if (range is LongRange) reply.headers["Content-Range"] = "bytes $start-$end/$size"
        reply.begin(if (range is LongRange) 206 else 200, length)
        if (reply.head || length == 0L) return
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val buf = ByteArray(1 shl 16)
            var left = length
            while (left > 0) {
                val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                reply.out.write(buf, 0, n)
                left -= n
            }
        }
    }

    companion object {
        const val KEY_HEADER = "X-App-Key"
        private val INVALID = Any()
        private val REASONS = mapOf(
            200 to "OK", 204 to "No Content", 206 to "Partial Content", 304 to "Not Modified", 401 to "Unauthorized",
            404 to "Not Found", 405 to "Method Not Allowed", 416 to "Range Not Satisfiable", 500 to "Internal Server Error",
        )

        /** Compares digests in constant time, so timing doesn't leak the key. */
        fun sameKey(given: String, expected: String): Boolean {
            val md = { s: String -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()) }
            return expected.isNotEmpty() && MessageDigest.isEqual(md(given), md(expected))
        }

        /**
         * "bytes=0-99", "bytes=100-" or "bytes=-500" (the last 500 bytes). Returns the range, the
         * INVALID marker for a range that can't be served (416), or null to send the whole file.
         */
        fun parseRange(header: String, size: Long): Any? {
            val m = Regex("^bytes=(\\d*)-(\\d*)$").find(header.trim()) ?: return null
            val (a, b) = m.destructured
            if ((a.isEmpty() && b.isEmpty()) || size == 0L) return INVALID
            if (a.isEmpty()) {
                val suffix = b.toLong()
                if (suffix == 0L) return INVALID
                return maxOf(0L, size - suffix)..(size - 1)
            }
            val start = a.toLong()
            val end = if (b.isEmpty()) size - 1 else minOf(b.toLong(), size - 1)
            if (start >= size || start > end) return INVALID
            return start..end
        }

        fun isInvalid(range: Any?) = range === INVALID
    }
}
