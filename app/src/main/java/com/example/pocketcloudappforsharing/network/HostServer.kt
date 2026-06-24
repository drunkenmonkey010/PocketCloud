package com.example.pocketcloudappforsharing.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.PrintWriter
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

class HostServer(
    private val port: Int,
    private val onListRequest: () -> List<Pair<String, Long>>,
    private val onGetRequest: (fileName: String, output: BufferedOutputStream) -> Boolean,
    private val onUploadRequest: (fileName: String, input: BufferedInputStream) -> Boolean
) {
    private val scope = CoroutineScope(Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val clients = ConcurrentHashMap<Socket, PrintWriter>()
    private val clientsMutex = Mutex()

    fun start() {
        stop()
        serverSocket = ServerSocket(port)
        acceptJob = scope.launch {
            while (true) {
                val client = serverSocket?.accept() ?: break
                handleClient(client)
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        serverSocket?.close()
        serverSocket = null
        scope.launch {
            clientsMutex.withLock {
                clients.forEach { (socket, writer) ->
                    kotlin.runCatching { writer.close() }
                    kotlin.runCatching { socket.close() }
                }
                clients.clear()
            }
        }
    }

    fun broadcastRefresh() {
        scope.launch {
            clientsMutex.withLock {
                val iterator = clients.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    val writer = entry.value
                    val ok = kotlin.runCatching {
                        writer.println("REFRESH")
                        writer.flush()
                        true
                    }.getOrElse { false }
                    if (!ok) {
                        kotlin.runCatching { entry.key.close() }
                        iterator.remove()
                    }
                }
            }
        }
    }

    private fun handleClient(socket: Socket) {
        scope.launch {
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            val writer = PrintWriter(output, true)
            clientsMutex.withLock { clients[socket] = writer }
            try {
                while (true) {
                    val line = readAsciiLine(input) ?: break
                    when {
                        line.equals("LIST", ignoreCase = true) -> {
                            val items = onListRequest()
                            items.forEach { (name, size) -> writer.println("$name|$size") }
                            writer.println("END")
                            writer.flush()
                        }
                        // No explicit idle timeout; loop continues to accept next commands
                        line.startsWith("GET ") -> {
                            val name = line.removePrefix("GET ").trim()
                            val ok = onGetRequest(name, output)
                            kotlin.runCatching { output.flush() }
                            if (!ok) {
                                writer.println("ERROR")
                                writer.flush()
                            }
                            // End this client session after GET to delimit binary stream
                            break
                        }
                        line.startsWith("UPLOAD ") -> {
                            val name = line.removePrefix("UPLOAD ").trim()
                            // Read the rest of the stream until client closes output
                            val ok = onUploadRequest(name, input)
                            if (ok) {
                                broadcastRefresh()
                            }
                            // End session after upload to delimit binary stream
                            break
                        }
                        else -> {
                            writer.println("UNKNOWN")
                            writer.flush()
                        }
                    }
                }
            } finally {
                clientsMutex.withLock { clients.remove(socket)?.close() }
                kotlin.runCatching { socket.close() }
            }
        }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }
}


