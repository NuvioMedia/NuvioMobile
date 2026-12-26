package com.nuvio.app.features.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

private const val MAX_REQUEST_HEAD_CHARS = 64 * 1024

internal actual class LoopbackServer actual constructor(
    scope: CoroutineScope,
    private val respond: suspend (requestHead: String) -> ByteArray,
) : AutoCloseable {
    private val socket = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))

    actual val port: Int = socket.localPort

    init {
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                val connection = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                scope.launch(Dispatchers.IO) {
                    try {
                        connection.use { answer(it) }
                    } catch (_: IOException) {
                        // The player closed the connection.
                    }
                }
            }
        }
    }

    private suspend fun answer(connection: Socket) {
        val reader = connection.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val next = reader.read()
            if (next < 0 || head.length >= MAX_REQUEST_HEAD_CHARS) return
            head.append(next.toChar())
        }
        connection.getOutputStream().write(respond(head.toString()))
    }

    actual override fun close() = socket.close()
}
