package dev.localreels.app

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import dev.localreels.media.MediaItem
import dev.localreels.share.*
import dev.localreels.protocol.BLOCK
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class NearbyTest {
    private val driver = InstrumentationRegistry.getInstrumentation()
    private val app = driver.targetContext.applicationContext as LocalReelsApplication

    private suspend fun Nearby.await(stage: Stage): Status {
        return withTimeoutOrNull(25000) { status.first { it.stage == stage } }
            ?: error("Waiting for $stage, got ${status.value.stage} ${status.value.message}")
    }

    @Test fun nearby() = runBlocking {
        val sender = Nearby(app, "sender-test-2")
        val receiver = Nearby(app, "receiver-test-2")
        val dir = File(app.cacheDir, "nearby-test").apply { mkdirs() }
        val originals = listOf("seek.mp4", "sample.avif").map { name ->
            File(dir, name).apply { driver.context.assets.open(name).use { writeBytes(it.readBytes()) } }
        }
        originals.first().appendBytes(ByteArray(BLOCK * 2) { (it % 227).toByte() })
        val items = originals.map { MediaItem(Uri.fromFile(it).toString(), it.name, "",
            if (it.extension == "mp4") "video/mp4" else "image/avif", it.extension == "mp4") }
        try {
            withContext(Dispatchers.Main) { receiver.enable("Juniper"); sender.enable("Fern") }
            val address = endpoint(receiver.await(Stage.READY).address)
            sender.await(Stage.READY)
            val discovered = withTimeoutOrNull(10000) { sender.status.first { s -> s.peers.any { it.address == address } } }
            android.util.Log.i("NearbyTest", "Found receiver via NSD: ${discovered != null}")
            repeat(4) { run ->
                withContext(Dispatchers.Main) {
                    sender.send(address, LocalSelection(app, items))
                }
                val a = sender.await(Stage.PAIR)
                val b = receiver.await(Stage.PAIR)
                check(a.pair!!.digits.length == 6 && a.pair!!.digits == b.pair!!.digits)
                check(a.pair!!.name == "Juniper" && b.pair!!.name == "Fern")
                if (run == 3) {
                    withContext(Dispatchers.Main) { sender.decline() }
                    receiver.await(Stage.READY)
                    return@repeat
                }
                withContext(Dispatchers.Main) { sender.confirm() }
                sender.await(Stage.WAITING)
                delay(250)
                check(receiver.status.value.stage == Stage.PAIR && receiver.status.value.files.isEmpty())
                if (run == 0) {
                    withContext(Dispatchers.Main) { receiver.decline() }
                } else {
                    withContext(Dispatchers.Main) { receiver.confirm() }
                    val files = receiver.await(Stage.REVIEW).files
                    check(files.size == 2 && files[0].durationMs > 0 && files.all { it.thumbnail.isNotEmpty() })
                    check(files.last().mime == "image/avif")
                    files.forEachIndexed { i, entry ->
                        val open = withContext(Dispatchers.Main) { receiver.preview(entry) }
                        ParcelFileDescriptor.AutoCloseInputStream(open()).use { stream ->
                            val bytes = originals[i].readBytes()
                            stream.channel.position(entry.size - 5)
                            check(stream.readBytes().contentEquals(bytes.takeLast(5).toByteArray()))
                            if (entry.size > BLOCK) {
                                stream.channel.position(27)
                                check(stream.readBytes().contentEquals(bytes.copyOfRange(27, bytes.size)))
                            }
                            stream.channel.position(0)
                            check(stream.readBytes().contentEquals(bytes))
                        }
                    }
                    if (run == 1) withContext(Dispatchers.Main) { receiver.decline() }
                    else withContext(Dispatchers.Main) {
                        receiver.accept { wire, entries, _ ->
                            entries.forEachIndexed { i, entry ->
                                val bytes = ByteArray(entry.size.toInt())
                                val block = ByteArray(BLOCK)
                                for (offset in bytes.indices step BLOCK) {
                                    val n = minOf(BLOCK, bytes.size - offset)
                                    wire.read(entry, offset.toLong(), block, n, true)
                                    block.copyInto(bytes, offset, 0, n)
                                }
                                check(bytes.contentEquals(originals[i].readBytes()))
                                check(wire.digest().contentEquals(MessageDigest.getInstance("SHA-256").digest(bytes)))
                            }
                        }
                    }
                }
                val outcome = sender.await(Stage.READY)
                receiver.await(Stage.READY)
                if (run == 1) check(outcome.message.contains("declined")) { outcome.message }
                if (run == 2) check(outcome.message.startsWith("Sent")) { outcome.message }
            }
        } finally {
            withContext(Dispatchers.Main) { receiver.close(); sender.close() }
            dir.deleteRecursively()
        }
        Unit
    }
}
