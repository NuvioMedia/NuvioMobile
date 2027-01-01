@file:OptIn(ExperimentalForeignApi::class)

package com.nuvio.app.features.player

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.SO_REUSEADDR
import platform.posix.accept
import platform.posix.bind
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.shutdown
import platform.posix.SHUT_RDWR
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import kotlin.concurrent.Volatile

private const val MAX_REQUEST_HEAD_BYTES = 64 * 1024
private const val LOOPBACK_ADDRESS = 0x0100007Fu // 127.0.0.1 in network byte order
private const val REOPEN_DELAY_MS = 500L

internal actual class LoopbackServer actual constructor(
    scope: CoroutineScope,
    private val respond: suspend (requestHead: String) -> ByteArray,
) : AutoCloseable {
    @Volatile
    private var closed = false

    @Volatile
    private var listener = openListener(0)

    actual val port: Int = boundPort(listener)

    init {
        check(listener >= 0 && port > 0) { "Could not listen on the loopback interface" }
        scope.launch(Dispatchers.IO) {
            while (isActive && !closed) {
                val connection = accept(listener, null, null)
                if (connection < 0) {
                    if (closed) break
                    // iOS takes the socket back while the app is suspended; the player knows this port.
                    closeSocket(listener)
                    delay(REOPEN_DELAY_MS)
                    if (!closed) listener = openListener(port)
                    if (closed) closeSocket(listener)
                    continue
                }
                enable(connection, SO_NOSIGPIPE)
                scope.launch(Dispatchers.IO) {
                    try {
                        answer(connection)
                    } finally {
                        closeSocket(connection)
                    }
                }
            }
        }
    }

    private suspend fun answer(connection: Int) {
        val buffer = ByteArray(4 * 1024)
        var head = ""
        while (!head.endsWith("\r\n\r\n")) {
            val count = buffer.usePinned { recv(connection, it.addressOf(0), buffer.size.convert(), 0) }.toInt()
            if (count <= 0 || head.length > MAX_REQUEST_HEAD_BYTES) return
            head += buffer.decodeToString(0, count)
        }
        val response = respond(head)
        var sent = 0
        response.usePinned { pinned ->
            while (sent < response.size) {
                val count = send(connection, pinned.addressOf(sent), (response.size - sent).convert(), 0).toInt()
                if (count <= 0) return
                sent += count
            }
        }
    }

    actual override fun close() {
        if (closed) return
        closed = true
        // Wakes the thread waiting in accept.
        shutdown(listener, SHUT_RDWR)
        closeSocket(listener)
    }
}

private fun closeSocket(descriptor: Int) {
    if (descriptor >= 0) platform.posix.close(descriptor)
}

private fun enable(descriptor: Int, option: Int) = memScoped {
    val on = alloc<IntVar>().apply { value = 1 }
    setsockopt(descriptor, SOL_SOCKET, option, on.ptr, sizeOf<IntVar>().convert())
}

/** A socket listening on 127.0.0.1:[port], or on any free port for 0; negative when it failed. */
private fun openListener(port: Int): Int = memScoped {
    val descriptor = socket(AF_INET, SOCK_STREAM, 0)
    if (descriptor < 0) return descriptor
    enable(descriptor, SO_REUSEADDR)
    val address = alloc<sockaddr_in>().apply {
        sin_len = sizeOf<sockaddr_in>().convert()
        sin_family = AF_INET.convert()
        sin_port = swapBytes(port).convert()
        sin_addr.s_addr = LOOPBACK_ADDRESS
    }
    val listening = bind(descriptor, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0 &&
        listen(descriptor, 16) == 0
    if (listening) descriptor else (-1).also { closeSocket(descriptor) }
}

private fun boundPort(descriptor: Int): Int = memScoped {
    val address = alloc<sockaddr_in>()
    val length = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
    if (getsockname(descriptor, address.ptr.reinterpret(), length.ptr) != 0) return -1
    swapBytes(address.sin_port.toInt())
}

private fun swapBytes(port: Int): Int = ((port and 0xFF) shl 8) or ((port shr 8) and 0xFF)
