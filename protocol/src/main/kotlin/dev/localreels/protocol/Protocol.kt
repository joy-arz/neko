package dev.localreels.protocol

import java.io.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

const val MAX_ITEMS = 32
const val BLOCK = 256 * 1024
const val TTL_MS = 300_000
private const val MAGIC = 0x4e4b4f01
private const val OFFER = 1
private const val READ = 2
private const val ACCEPT = 3
private const val DONE = 4
private const val DECLINE = 5
private const val PING = 6
private const val VERIFY = 7
// Old peers trim the received name and never send a 24-space suffix.
private val resumeMarker = " ".repeat(24)

private val unsafe = Regex("""[\p{C}/\\:*?"<>|]""")
fun clean(value: String) = value.replace(unsafe, "_").trim().trim('.',' ').take(64)
    .trimEnd { it.isHighSurrogate() || it == '.' || it == ' ' }.ifEmpty { "Media" }

data class Entry(val id: Int, val name: String, val mime: String, val size: Long,
                 val durationMs: Long, val thumbnail: ByteArray) {
    init {
        require(id in 0 until MAX_ITEMS && name == clean(name))
        require(mime.matches(Regex("(image|video)/[a-zA-Z0-9.+_-]{1,48}")))
        require(size in 1..(1L shl 40) && durationMs >= 0 && thumbnail.size <= 49152)
    }

    fun checkRange(offset: Long, count: Int) {
        require(count in 1..BLOCK && offset >= 0 && offset <= size - count)
    }
}

data class PairCode(val name: String, val digits: String)
private fun sha() = MessageDigest.getInstance("SHA-256")

class Wire(input: InputStream, output: OutputStream) {
    var peerId = ""
        private set
    var peerSupportsResume = false
        private set
    var sent: (Long) -> Unit = {}

    private val source = DataInputStream(BufferedInputStream(input))
    private val sink = DataOutputStream(BufferedOutputStream(output))
    private fun bytes(n: Int) = ByteArray(n).also { source.readFully(it) }

    // Both sides commit before seeing the other's nonce. Order is always sender first.
    fun hello(sender: Boolean, name: String, localCert: ByteArray, peerCert: ByteArray): PairCode {
        val nonce = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val local = sha().digest(localCert)
        val remote = sha().digest(peerCert)
        require(!local.contentEquals(remote))
        peerId = remote.joinToString("") { "%02x".format(it) }
        sink.writeInt(MAGIC)
        sink.writeBoolean(sender)
        sink.writeUTF(clean(name).take(24) + resumeMarker)
        sink.write(sha().digest(local + nonce))
        sink.flush()
        require(source.readInt() == MAGIC && source.readBoolean() != sender)
        val peerName = source.readUTF()
        val peer = clean(peerName).take(24)
        val commitment = bytes(32)
        sink.write(nonce)
        sink.flush()
        val other = bytes(32)
        require(MessageDigest.isEqual(commitment, sha().digest(remote + other)))
        peerSupportsResume = peerName.endsWith(resumeMarker)
        val transcript = if (sender) local + remote + nonce + other else remote + local + other + nonce
        val number = java.math.BigInteger(1, sha().digest(transcript)).mod(java.math.BigInteger.valueOf(1000000))
        return PairCode(peer, String.format(Locale.ROOT, "%06d", number))
    }

    fun confirm() {
        sink.writeByte(1)
        sink.flush()
    }

    fun awaitConfirmation() {
        require(source.readUnsignedByte() == 1)
    }

    fun offer(files: List<Entry>) {
        require(files.size in 1..MAX_ITEMS)
        sink.writeByte(OFFER)
        sink.writeInt(files.size)
        files.forEachIndexed { index, f ->
            require(f.id == index)
            sink.writeInt(index)
            sink.writeUTF(f.name)
            sink.writeUTF(f.mime)
            sink.writeLong(f.size)
            sink.writeLong(f.durationMs)
            sink.writeInt(f.thumbnail.size)
            sink.write(f.thumbnail)
        }
        sink.flush()
    }

    fun receive(): List<Entry> {
        require(source.readUnsignedByte() == OFFER)
        return List(source.readInt().also { require(it in 1..MAX_ITEMS) }) { index ->
            require(source.readInt() == index)
            Entry(index, clean(source.readUTF()), source.readUTF(), source.readLong(), source.readLong(),
                bytes(source.readInt().also { require(it in 0..49152) }))
        }
    }

    // Once accepted, only a sequential pass is legal. Each final block carries its file digest.
    fun serve(files: List<Entry>, accepted: () -> Unit, read: (Int, Long, ByteArray, Int) -> Unit): Boolean {
        var index = -1
        var position = 0L
        var total = 0L
        var failedProof = false
        val hash = sha()
        val buffer = ByteArray(BLOCK)
        while (true) {
            when (val op = source.readUnsignedByte()) {
                READ, VERIFY -> {
                    if (op == VERIFY) require(index >= 0 && !failedProof)
                    val id = source.readInt()
                    val file = files[id]
                    val offset = source.readLong()
                    val n = source.readInt()
                    file.checkRange(offset, n)
                    if (index >= 0) require(id == index && offset == position)
                    read(id, offset, buffer, n)
                    if (op == VERIFY) {
                        // Never reveal a hash of the receiver's private partial to the peer.
                        val proof = sha().apply { update(buffer, 0, n) }.digest()
                        sink.write(proof)
                        sink.flush()
                        if (!source.readBoolean()) {
                            failedProof = true
                            continue
                        }
                    } else sink.write(buffer, 0, n)
                    if (index >= 0) {
                        hash.update(buffer, 0, n)
                        position += n
                        total += n
                        sent(total)
                        if (position == file.size) {
                            sink.write(hash.digest())
                            position = 0
                            index++
                            failedProof = false
                        }
                    }
                    sink.flush()
                }
                PING -> { sink.writeByte(PING); sink.flush() }
                ACCEPT -> { require(index == -1); index = 0; accepted() }
                DONE -> { require(index == files.size); return true }
                DECLINE -> return false
                else -> throw IOException("Unknown request")
            }
        }
    }

    private var saving = false
    @Synchronized fun ping() {
        sink.writeByte(PING)
        sink.flush()
        require(source.readUnsignedByte() == PING)
    }

    @Synchronized fun accept() {
        check(!saving)
        saving = true
        sink.writeByte(ACCEPT)
        sink.flush()
    }

    @Synchronized fun read(file: Entry, offset: Long, buffer: ByteArray, n: Int, download: Boolean = false) {
        check(download == saving)
        file.checkRange(offset, n)
        require(n <= buffer.size)
        sink.writeByte(READ)
        sink.writeInt(file.id)
        sink.writeLong(offset)
        sink.writeInt(n)
        sink.flush()
        source.readFully(buffer, 0, n)
    }

    @Synchronized fun verify(file: Entry, offset: Long, buffer: ByteArray, n: Int): Boolean {
        check(saving)
        file.checkRange(offset, n)
        require(n <= buffer.size)
        sink.writeByte(VERIFY)
        sink.writeInt(file.id)
        sink.writeLong(offset)
        sink.writeInt(n)
        sink.flush()
        val matches = MessageDigest.isEqual(bytes(32), sha().apply { update(buffer, 0, n) }.digest())
        sink.writeBoolean(matches)
        sink.flush()
        return matches
    }

    @Synchronized fun digest() = bytes(32)

    @Synchronized fun finish(done: Boolean) {
        sink.writeByte(if (done) DONE else DECLINE)
        sink.flush()
    }
}
