package dev.localreels.protocol

import java.net.*
import java.security.MessageDigest
import java.util.concurrent.*
import org.junit.Test

class ResumeTest {
    @Test(timeout = 30000) fun damagedPrefix() = resume(true)
    @Test(timeout = 30000) fun completePrefix() = resume(false)

    private fun resume(damaged: Boolean) {
        val address = InetAddress.getLoopbackAddress()
        val pool = Executors.newSingleThreadExecutor()
        val size = 100L * 1024 * 1024
        val file = Entry(0, "large.mp4", "video/mp4", size, 0, byteArrayOf())
        try {
            ServerSocket(0, 1, address).use { server ->
                val task = pool.submit(Callable {
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        Wire(socket.getInputStream(), socket.getOutputStream()).serve(listOf(file), {}) { index, offset, buf, n ->
                            check(index == 0)
                            buf.fill((offset / BLOCK).toByte(), 0, n)
                        }
                    }
                })
                Socket(address, server.localPort).use { socket ->
                    socket.soTimeout = 5000
                    val client = Wire(socket.getInputStream(), socket.getOutputStream())
                    val digest = MessageDigest.getInstance("SHA-256")
                    val data = ByteArray(BLOCK)
                    client.accept()
                    var reused = 0L
                    var verify = true
                    for (offset in 0L until size step BLOCK.toLong()) {
                        data.fill((offset / BLOCK).toByte())
                        if (damaged && offset == size / 2) data[11]++
                        if (verify) verify = client.verify(file, offset, data, BLOCK)
                        if (verify) reused += BLOCK else client.read(file, offset, data, BLOCK, true)
                        digest.update(data)
                    }
                    check(reused == if (damaged) size / 2 else size)
                    check(MessageDigest.isEqual(client.digest(), digest.digest()))
                    client.finish(true)
                    check(task.get(5, TimeUnit.SECONDS))
                }
            }
        } finally { pool.shutdownNow() }
    }
}
