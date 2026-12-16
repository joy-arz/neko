package dev.localreels.protocol

import java.io.*
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class ProtocolTest {
    private val item = Entry(0, "movie.mp4", "video/mp4", BLOCK + 8L, 2000, byteArrayOf(8, 9))
    private fun wire(input: ByteArray = byteArrayOf(), out: OutputStream = ByteArrayOutputStream()) =
        Wire(input.inputStream(), out)

    @Test fun roundTrip() {
        val out = ByteArrayOutputStream()
        wire(out = out).offer(listOf(item))
        val result = wire(out.toByteArray()).receive().single()
        assertEquals(item, result.copy(thumbnail = item.thumbnail))
        assertArrayEquals(item.thumbnail, result.thumbnail)
    }

    @Test fun rejectInvalidMetadata() {
        assertThrows(IllegalArgumentException::class.java) { item.copy(name = "../abc") }
        assertThrows(IllegalArgumentException::class.java) { item.copy(mime = "application/exe") }
        assertThrows(IllegalArgumentException::class.java) { item.copy(thumbnail = ByteArray(49153)) }
        assertThrows(IllegalArgumentException::class.java) { item.copy(size = -1) }
        assertThrows(IllegalArgumentException::class.java) { wire(byteArrayOf(1,0,0,0,33)).receive() }
        assertEquals("Media", clean(".."))
        assertEquals("_a_b_c", clean("../a\\b\u202ec"))
    }

    @Test fun rejectOverflowAndInvalidReads() {
        item.checkRange(8, BLOCK)
        listOf(-1L to 4, 0L to 0, 9L to BLOCK, Long.MAX_VALUE to 8, 0L to BLOCK + 1).forEach { (p,n) ->
            assertThrows(IllegalArgumentException::class.java) { item.checkRange(p, n) }
        }
        val request = ByteArrayOutputStream()
        DataOutputStream(request).apply { writeByte(2); writeInt(1); writeLong(0); writeInt(1) }
        assertThrows(IndexOutOfBoundsException::class.java) {
            wire(request.toByteArray()).serve(listOf(item), { fail() }) { _,_,_,_ -> fail() }
        }
    }

    @Test fun seekThenAccept() {
        val request = ByteArrayOutputStream()
        val client = wire(ByteArray(item.size.toInt() + 35), request)
        val buf = ByteArray(BLOCK)
        client.read(item, BLOCK.toLong(), buf, 3)
        client.accept()
        assertThrows(IllegalStateException::class.java) { client.read(item, 0, buf, 1) }
        client.read(item, 0, buf, BLOCK, true)
        client.read(item, BLOCK.toLong(), buf, 8, true)
        client.digest()
        client.finish(true)
        val out = ByteArrayOutputStream()
        val data = ByteArray(item.size.toInt()) { it.toByte() }
        var accepted = false
        assertTrue(wire(request.toByteArray(), out).serve(listOf(item), { accepted = true }) { _,offset,bytes,n ->
            if (n != 3) assertTrue(accepted)
            data.copyInto(bytes, 0, offset.toInt(), offset.toInt() + n)
        })
        assertArrayEquals(data.copyOfRange(BLOCK, BLOCK + 3) + data +
            MessageDigest.getInstance("SHA-256").digest(data), out.toByteArray())
    }
}
