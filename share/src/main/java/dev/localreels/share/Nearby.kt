package dev.localreels.share

import android.content.Context
import android.os.*
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import dev.localreels.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.net.*
import java.util.UUID

enum class Stage { OFF, STARTING, READY, CONNECTING, PAIR, WAITING, OFFERING, REVIEW, TRANSFER }

data class Status(val stage: Stage = Stage.OFF, val address: String = "", val peers: List<Peer> = emptyList(),
                  val message: String = "", val pair: PairCode? = null, val sending: Boolean = false,
                  val files: List<Entry> = emptyList(), val percent: Int = 0)

interface Selection : AutoCloseable {
    suspend fun describe(): List<Entry>
    fun read(index: Int, offset: Long, buffer: ByteArray, count: Int)
}
typealias SaveOffer = suspend (Wire, List<Entry>, (Int) -> Unit) -> Unit

// State and connection ownership are confined to Main. A cancelled session closes the raw socket
// to interrupt even a blocked TLS read. Only the receiver initiates requests after the offer.
class Nearby(private val context: Context, private val alias: String = "neko-nearby-v1") : AutoCloseable {
    private val prefs = context.getSharedPreferences(alias, Context.MODE_PRIVATE)
    private val id = prefs.getString("id", null) ?: UUID.randomUUID().toString().also {
        prefs.edit().putString("id", it).apply()
    }
    var name = prefs.getString("name", "").orEmpty()
        private set
    private val mutable = MutableStateFlow(Status())
    val status = mutable.asStateFlow()
    private var state: Status
        get() = mutable.value
        set(value) { mutable.value = value }
    private var scope: CoroutineScope? = null
    private var discovery: Discovery? = null
    private var server: ServerSocket? = null
    private var active: Session? = null

    val protectedTransfer get() = state.stage == Stage.TRANSFER ||
        (state.sending && state.stage in listOf(Stage.WAITING, Stage.OFFERING))
    fun leave() { if (!protectedTransfer) close() }

    fun enable(label: String) {
        if (scope != null || label.isBlank()) return
        name = clean(label).take(24)
        prefs.edit().putString("name", name).apply()
        state = Status(Stage.STARTING)
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = owner
        owner.launch {
            try {
                val wifi = Discovery(context, id, name, { state = state.copy(peers = it) },
                    { state = state.copy(message = "Discovery unavailable. Connect by IP instead.") },
                    { stop(if (state.stage == Stage.TRANSFER) "Wi-Fi disconnected. Pair again with the same files to resume." else "Wi-Fi changed. Turn visibility on again.") })
                discovery = wifi
                val listener = ServerSocket()
                server = listener
                withContext(Dispatchers.IO) { listener.bind(InetSocketAddress(wifi.ip, 0), 2) }
                state = Status(Stage.READY, "${wifi.ip.hostAddress}:${listener.localPort}")
                wifi.start(listener.localPort)
                while (isActive) {
                    withContext(Dispatchers.IO) {
                        val incoming = listener.accept()
                        var handedOff = false
                        try {
                            if (incoming.inetAddress is Inet4Address && incoming.inetAddress.isSiteLocalAddress) {
                                withContext(Dispatchers.Main) {
                                    if (active == null) {
                                        begin(incoming, null, null)
                                        handedOff = true
                                    }
                                }
                            }
                        } finally {
                            if (!handedOff) incoming.close()
                        }
                    }
                }
            } catch (e: Exception) {
                if (isActive) stop("Connect to a private Wi-Fi network and allow local network access.")
            }
        }
    }

    fun send(address: InetSocketAddress, selection: Selection) {
        require(address.address is Inet4Address && address.address.isSiteLocalAddress)
        if (state.stage == Stage.READY) begin(Socket(), address, selection)
    }

    private fun begin(socket: Socket, address: InetSocketAddress?, selection: Selection?) {
        val owner = requireNotNull(scope)
        val session = Session(socket)
        active = session
        state = state.copy(stage = Stage.CONNECTING, sending = selection != null, message = "")
        val network = requireNotNull(discovery).network
        session.job = owner.launch {
            session.deadline(90_000)
            try {
                withContext(Dispatchers.IO) {
                    socket.soTimeout = 15000
                    socket.tcpNoDelay = true
                    if (address != null) {
                        network.bindSocket(socket)
                        socket.connect(address, 8000)
                    }
                    secure(socket, selection != null, alias).use { tls ->
                        val wire = Wire(tls.inputStream, tls.outputStream)
                        val code = wire.hello(selection != null, name, tls.session.localCertificates.first().encoded,
                            tls.session.peerCertificates.first().encoded)
                        tls.soTimeout = 90000
                        coroutineScope {
                            val remote = async { wire.awaitConfirmation() }
                            withContext(Dispatchers.Main) {
                                state = state.copy(stage = Stage.PAIR, pair = code)
                                session.confirmed.await()
                            }
                            wire.confirm()
                            remote.await()
                        }
                        if (selection != null) {
                            val files = selection.describe()
                            wire.offer(files)
                            withContext(Dispatchers.Main) {
                                state = state.copy(stage = Stage.OFFERING, files = files)
                                session.deadline(TTL_MS)
                            }
                            val bytes = files.sumOf { it.size }
                            val boundaries = files.runningFold(0L) { sum, file -> sum + file.size }.toSet()
                            var last = -1
                            wire.sent = { count ->
                                session.pulse(count in boundaries)
                                val percent = (count * 100 / bytes).toInt()
                                if (percent != last) {
                                    last = percent
                                    owner.launch { if (active === session) state = state.copy(percent = percent) }
                                }
                            }
                            val done = wire.serve(files, {
                                owner.launch { if (active === session) session.transferring() }
                            }, selection::read)
                            session.result = if (!done) "Offer declined." else if (files.size == 1) "Sent 1 file." else "Sent ${files.size} files."
                        } else {
                            val files = wire.receive()
                            tls.soTimeout = 15000
                            withContext(Dispatchers.Main) {
                                session.wire = wire
                                state = state.copy(stage = Stage.REVIEW, files = files)
                                session.deadline(TTL_MS)
                            }
                            while (!session.decision.isCompleted) {
                                withTimeoutOrNull(3000) { session.decision.await() }
                                if (!session.decision.isCompleted) wire.ping()
                            }
                            val save = session.decision.await()
                            if (save != null) {
                                tls.soTimeout = 90000
                                wire.accept()
                                save(wire, files) { percent ->
                                    owner.launch { if (active === session) state = state.copy(percent = percent) }
                                }
                                session.result = "Saved to Received."
                            } else session.result = "Offer declined."
                            wire.finish(save != null)
                        }
                    }
                }
            } catch (e: Exception) {
                if (isActive && session.result == null) session.result = when (state.stage) {
                    Stage.CONNECTING -> "Could not connect. Check the address and Wi-Fi."
                    Stage.TRANSFER -> "Transfer interrupted. Check storage and pair again with the same files to resume."
                    Stage.WAITING -> "Pairing ended or a file could not be opened."
                    else -> "The other device disconnected."
                }
            } finally {
                if (active === session) end(session.result.orEmpty())
                withContext(NonCancellable + Dispatchers.IO) { runCatching { selection?.close() } }
            }
        }
    }

    private inner class Session(val socket: Socket) {
        var job: Job? = null
        var timer: Job? = null
        var wire: Wire? = null
        var result: String? = null
        val confirmed = CompletableDeferred<Unit>()
        val decision = CompletableDeferred<SaveOffer?>()
        fun deadline(time: Int) {
            timer?.cancel()
            timer = scope?.launch {
                delay(time.toLong())
                if (active === this@Session) end("Session expired.")
            }
        }
        @Volatile private var expiresAt = Long.MAX_VALUE
        fun pulse(publishing: Boolean) {
            expiresAt = SystemClock.elapsedRealtime() + if (publishing) 90_000L else 25_000L
        }
        fun transferring() {
            timer?.cancel()
            if (state.sending) {
                pulse(false)
                timer = scope?.launch {
                    while (isActive && active === this@Session) {
                        delay(2000)
                        if (SystemClock.elapsedRealtime() >= expiresAt) {
                            end("Connection stalled. Pair again with the same files to resume.")
                            break
                        }
                    }
                }
            }
            state = state.copy(stage = Stage.TRANSFER)
        }
    }

    fun confirm() {
        if (state.stage == Stage.PAIR) {
            state = state.copy(stage = Stage.WAITING)
            active?.confirmed?.complete(Unit)
        }
    }
    fun accept(save: SaveOffer) {
        if (state.stage != Stage.REVIEW) return
        active?.apply { transferring(); decision.complete(save) }
    }
    fun decline() {
        if (state.stage == Stage.REVIEW) {
            state = state.copy(stage = Stage.WAITING)
            active?.decision?.complete(null)
        } else end(if (state.stage == Stage.TRANSFER) "Paused. Pair again with the same files to resume." else "Cancelled.")
    }

    fun preview(file: Entry): () -> ParcelFileDescriptor {
        require(state.stage == Stage.REVIEW && file in state.files)
        val wire = requireNotNull(active?.wire)
        return { previewDescriptor(context, file, wire) }
    }

    private fun end(message: String) {
        val session = active ?: return
        active = null
        session.timer?.cancel()
        session.job?.cancel()
        runCatching { session.socket.close() }
        state = Status(Stage.READY, state.address, state.peers, message)
    }
    private fun stop(message: String) {
        end("")
        scope?.cancel()
        scope = null
        discovery?.close()
        discovery = null
        runCatching { server?.close() }
        server = null
        state = Status(message = message)
    }
    override fun close() = stop("")
}

private fun previewDescriptor(context: Context, file: Entry, wire: Wire): ParcelFileDescriptor {
    val worker = HandlerThread("Nearby preview").apply { start() }
    val proxy = object : ProxyFileDescriptorCallback() {
        val buffer = ByteArray(BLOCK)
        var start = -1L
        var count = 0
        override fun onGetSize() = file.size
        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
            if (offset >= file.size) return 0
            try {
                var copied = 0
                while (copied < size && offset + copied < file.size) {
                    val cursor = offset + copied
                    if (cursor < start || cursor >= start + count) {
                        count = minOf(BLOCK.toLong(), file.size - cursor).toInt()
                        wire.read(file, cursor, buffer, count)
                        start = cursor
                    }
                    val pos = (cursor - start).toInt()
                    val n = minOf(size - copied, count - pos)
                    buffer.copyInto(data, copied, pos, pos + n)
                    copied += n
                }
                return copied
            } catch (_: Exception) {
                throw ErrnoException("read", OsConstants.EIO)
            }
        }
        override fun onRelease() { worker.quitSafely() }
    }
    try {
        return context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
            ParcelFileDescriptor.MODE_READ_ONLY, proxy, Handler(worker.looper))
    } catch (e: Exception) {
        worker.quitSafely()
        throw e
    }
}
