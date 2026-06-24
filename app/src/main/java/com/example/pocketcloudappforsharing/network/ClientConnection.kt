package com.example.pocketcloudappforsharing.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory

class ClientConnection(private val host: String, private val port: Int, private val socketFactory: SocketFactory? = null) {
    private var socket: Socket? = null
    private var writer: PrintWriter? = null
    private var reader: BufferedReader? = null

    suspend fun connect(timeoutMs: Int = 8000) = withContext(Dispatchers.IO) {
        val s = socketFactory?.createSocket() as? Socket ?: Socket()
        s.connect(InetSocketAddress(host, port), timeoutMs)
        // Infinite read timeout so background REFRESH listener doesn't time out
        s.soTimeout = 0
        socket = s
        writer = PrintWriter(BufferedOutputStream(s.getOutputStream()), true)
        reader = BufferedReader(InputStreamReader(s.getInputStream()))
    }

    suspend fun close() = withContext(Dispatchers.IO) {
        kotlin.runCatching { writer?.close() }
        kotlin.runCatching { reader?.close() }
        kotlin.runCatching { socket?.close() }
        writer = null
        reader = null
        socket = null
    }

    suspend fun list(): List<String> = withContext(Dispatchers.IO) {
        val out = writer ?: error("Not connected")
        val inr = reader ?: error("Not connected")
        out.println("LIST")
        out.flush()
        val items = mutableListOf<String>()
        while (true) {
            val line = inr.readLine() ?: break
            if (line == "END") break
            items.add(line)
        }
        items
    }

    suspend fun get(name: String, sink: BufferedOutputStream) = withContext(Dispatchers.IO) {
        val out = writer ?: error("Not connected")
        out.println("GET $name")
        out.flush()
        val input = BufferedInputStream(socket!!.getInputStream())
        input.copyTo(sink)
        sink.flush()
        close() // server will end session; close locally too
    }

    suspend fun upload(name: String, source: BufferedInputStream) = withContext(Dispatchers.IO) {
        val out = writer ?: error("Not connected")
        out.println("UPLOAD $name")
        out.flush()
        val output = BufferedOutputStream(socket!!.getOutputStream())
        source.copyTo(output)
        output.flush()
        // Half-close output to signal EOF to server (if supported)
        kotlin.runCatching { socket?.shutdownOutput() }
    }

    suspend fun uploadEncrypted(name: String, plainSource: InputStream, key: javax.crypto.SecretKey) = withContext(Dispatchers.IO) {
        val out = writer ?: error("Not connected")
        out.println("UPLOAD $name")
        out.flush()
        val output = BufferedOutputStream(socket!!.getOutputStream())
        com.example.pocketcloudappforsharing.util.AESUtils.encryptStream(plainSource, output, key)
        output.flush()
        kotlin.runCatching { socket?.shutdownOutput() }
    }

    suspend fun readRefreshSignal(onRefresh: () -> Unit) = withContext(Dispatchers.IO) {
        val inr = reader ?: error("Not connected")
        while (true) {
            val line = inr.readLine() ?: break
            if (line == "REFRESH") onRefresh()
            // ignore other control lines
        }
    }
}


