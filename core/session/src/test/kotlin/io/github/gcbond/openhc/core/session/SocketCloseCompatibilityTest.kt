package io.github.gcbond.openhc.core.session

import java.io.Closeable
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SocketCloseCompatibilityTest {
    @Test fun tcpCleanupHasConcreteOverloadsForPreCloseableAndroidSockets() {
        val companion = SocketRunner::class.java.getDeclaredField("Companion").let {
            it.isAccessible = true
            it.get(null)
        }
        val methods = companion.javaClass.declaredMethods.filter { it.name == "closeQuietly" }
        assertFalse(methods.any { it.parameterTypes.contentEquals(arrayOf(Closeable::class.java)) })
        val socket = Socket()
        val server = ServerSocket(0)
        val datagram = DatagramSocket()
        try {
            for ((type, value) in listOf(Socket::class.java to socket, ServerSocket::class.java to server, DatagramSocket::class.java to datagram)) {
                val close = methods.single { it.parameterTypes.contentEquals(arrayOf(type)) }
                close.isAccessible = true
                close.invoke(companion, value)
                close.invoke(companion, value)
            }
            assertTrue(socket.isClosed)
            assertTrue(server.isClosed)
            assertTrue(datagram.isClosed)
        } finally {
            socket.close()
            server.close()
            datagram.close()
        }
    }
}
