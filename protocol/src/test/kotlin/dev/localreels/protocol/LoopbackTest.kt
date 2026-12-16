package dev.localreels.protocol

import java.net.*
import java.security.MessageDigest
import java.util.concurrent.*
import org.junit.Test

class LoopbackTest {
    @Test(timeout = 30000) fun hundredMiB() {
        val address = InetAddress.getLoopbackAddress()
        val pool = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 1, address).use { listener ->
                val sent = Entry(0, "fixture.mp4", "video/mp4", 100L * 1024 * 1024, 0, byteArrayOf())
                val sender = pool.submit(Callable {
                    listener.accept().use { socket ->
                        socket.soTimeout = 5000
                        val wire = Wire(socket.getInputStream(), socket.getOutputStream())
                        val code = wire.hello(true, "Sender", byteArrayOf(1), byteArrayOf(2))
                        check(wire.peerSupportsResume && code.name == "Receiver")
                        wire.confirm()
                        wire.awaitConfirmation()
                        wire.offer(listOf(sent))
                        check(wire.serve(listOf(sent), {}) { _, offset, bytes, n ->
                            bytes.fill((offset / BLOCK).toByte(), 0, n)
                        })
                        code.digits
                    }
                })
                Socket(address, listener.localPort).use { socket ->
                    socket.soTimeout = 5000
                    val wire = Wire(socket.getInputStream(), socket.getOutputStream())
                    val code = wire.hello(false, "Receiver", byteArrayOf(2), byteArrayOf(1))
                    check(wire.peerSupportsResume && code.name == "Sender")
                    wire.confirm()
                    wire.awaitConfirmation()
                    val file = wire.receive().single()
                    check(file.size == sent.size)
                    wire.accept()
                    val hash = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(BLOCK)
                    for (offset in 0L until file.size step BLOCK.toLong()) {
                        wire.read(file, offset, buffer, BLOCK, true)
                        check(buffer.all { it == (offset / BLOCK).toByte() })
                        hash.update(buffer)
                    }
                    check(hash.digest().contentEquals(wire.digest()))
                    wire.finish(true)
                    check(sender.get(5, TimeUnit.SECONDS) == code.digits)
                }
            }
        } finally { pool.shutdownNow() }
    }
}
