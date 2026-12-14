package com.cappielloantonio.tempo.dlna

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.net.*
import java.util.UUID
import java.util.concurrent.*

/** A single opaque path and upstream track per session. DLNA is restricted to one peer. */
internal class TrackRelay(local: InetAddress, private val allowed: (InetAddress) -> Boolean,
                          private val stream: String, private val requested: () -> Unit,
                          private val failed: () -> Unit) : Closeable {
    constructor(local: InetAddress, peer: InetAddress, stream: String, failed: () -> Unit) :
        this(local, { it == peer }, stream, {}, failed)
    private val firstRequest = java.util.concurrent.atomic.AtomicBoolean(true)
    private val path = "/${UUID.randomUUID()}"
    private val server = ServerSocket(0, 4, local)
    val url = "http://${local.hostAddress}:${server.localPort}$path"
    private val client = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val workers = Executors.newFixedThreadPool(4)

    fun start() {
        workers.execute {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: Exception) { break }
                if (!allowed(socket.inetAddress) || sockets.size >= 3) {
                    socket.close()
                    continue
                }
                sockets.add(socket)
                try {
                    check(!server.isClosed)
                    workers.execute {
                        try { socket.use { serve(it) } }
                        catch (_: Exception) { /* Renderers often cancel probes. */ }
                        finally { sockets.remove(socket) }
                    }
                } catch (_: Exception) { socket.close(); sockets.remove(socket) }
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 5000
        val input = socket.getInputStream().buffered()
        val header = StringBuilder()
        while (!header.endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b < 0 || header.length >= 16384) return
            header.append(b.toChar())
        }
        val lines = header.lines()
        val parts = lines.first().split(' ')
        if (parts.size != 3 || parts[1] != path || parts[0] !in listOf("GET", "HEAD")) return
        val request = Request.Builder().url(stream).header("Accept-Encoding", "identity")
        val range = lines.firstOrNull { it.startsWith("Range:", true) }?.substringAfter(':')?.trim()
        if (range != null && range.matches(Regex("bytes=[0-9]*-[0-9]*"))) request.header("Range", range)
        val output = socket.getOutputStream()
        if (server.isClosed) return
        val response = try { client.newCall(request.build()).execute() }
            catch (_: Exception) { if (!server.isClosed) failed(); return }
        response.use {
            if (!it.isSuccessful) {
                output.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".toByteArray())
                failed()
                return
            }
            val headers = buildString {
                append("HTTP/1.1 ").append(if (it.code == 206) "206 Partial Content" else "200 OK")
                append("\r\nConnection: close\r\ntransferMode.dlna.org: Streaming\r\n")
                for (key in listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges"))
                    it.header(key)?.let { value -> append("$key: $value\r\n") }
                append("\r\n")
            }
            output.write(headers.toByteArray())
            if (parts[0] == "GET") {
                if (firstRequest.compareAndSet(true, false)) requested()
                it.body.byteStream().copyTo(output)
            }
        }
    }

    override fun close() {
        server.close()
        sockets.forEach { runCatching { it.close() } }
        client.dispatcher.cancelAll()
        workers.shutdownNow()
        client.connectionPool.evictAll()
    }
}
