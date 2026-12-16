@file:Suppress("DEPRECATION")
package dev.localreels.share

import android.content.Context
import android.net.*
import android.net.nsd.*
import android.os.Handler
import android.os.Looper
import dev.localreels.protocol.clean
import java.net.*

private const val SERVICE = "_localreels._tcp."
data class Peer(val name: String, val address: InetSocketAddress)

fun endpoint(text: String): InetSocketAddress {
    val parts = text.trim().split(':')
    require(parts.size == 2)
    val octets = parts[0].split('.')
    require(octets.size == 4)
    val ip = InetAddress.getByAddress(octets.map {
        require(it.matches(Regex("[0-9]{1,3}")) && it.toInt() <= 255)
        it.toInt().toByte()
    }.toByteArray())
    require(ip.isSiteLocalAddress)
    return InetSocketAddress(ip, parts[1].toInt().also { require(it in 1..65535) })
}

internal class Discovery(private val context: Context, private val id: String, private val name: String,
                         private val changed: (List<Peer>) -> Unit, private val warning: () -> Unit,
                         private val lost: () -> Unit) : AutoCloseable {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val nsd = context.getSystemService(NsdManager::class.java)
    // Cellular can be the default route while Wi-Fi still reaches local peers.
    private val request = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .build()
    private val link = (listOfNotNull(cm.activeNetwork) + cm.allNetworks).distinct().firstNotNullOf { candidate ->
        val caps = cm.getNetworkCapabilities(candidate) ?: return@firstNotNullOf null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)) return@firstNotNullOf null
        cm.getLinkProperties(candidate)?.linkAddresses?.firstOrNull {
            it.address is Inet4Address && it.address.isSiteLocalAddress
        }?.let { candidate to it.address }
    }
    val network = link.first
    val ip = link.second
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    private var resolving = false
    private val pending = linkedMapOf<String, NsdServiceInfo>()
    private val seen = mutableMapOf<String, NsdServiceInfo>()
    private val peers = linkedMapOf<String, Peer>()
    private fun post(block: () -> Unit) { main.post { if (!closed) block() } }

    private val watch = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(n: Network) { if (network == n) post(lost) }
        override fun onLinkPropertiesChanged(n: Network, props: LinkProperties) {
            if (network == n && props.linkAddresses.none { it.address == ip }) post(lost)
        }
    }

    private val registration = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) {}
        override fun onServiceUnregistered(info: NsdServiceInfo) {}
        override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) = post(warning)
        override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
    }

    private val listener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) {}
        override fun onDiscoveryStopped(type: String) {}
        override fun onStartDiscoveryFailed(type: String, code: Int) = post(warning)
        override fun onStopDiscoveryFailed(type: String, code: Int) {}
        override fun onServiceLost(info: NsdServiceInfo) = post {
            seen.remove(info.serviceName)
            pending.remove(info.serviceName)
            peers.remove(info.serviceName)
            changed(peers.values.toList())
        }
        override fun onServiceFound(info: NsdServiceInfo) = post {
            if (seen.size < 100 && info.serviceName != "Neko-$id") {
                seen[info.serviceName] = info
                pending[info.serviceName] = info
                resolveNext()
            }
        }
    }

    private fun resolveNext() {
        if (resolving) return
        val key = pending.keys.firstOrNull() ?: return
        val info = pending.remove(key) ?: return
        resolving = true
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(service: NsdServiceInfo, code: Int) = post {
                    resolving = false
                    resolveNext()
                }
                override fun onServiceResolved(service: NsdServiceInfo) = post {
                    val host = if (android.os.Build.VERSION.SDK_INT >= 34)
                        service.hostAddresses.firstOrNull { it is Inet4Address } else service.host
                    val label = service.attributes["name"]?.decodeToString()
                    if (seen[key] === info && host is Inet4Address && host.isSiteLocalAddress &&
                        service.port in 1..65535 && label != null && service.attributes["id"]?.decodeToString() != id) {
                        peers[key] = Peer(clean(label).take(24), InetSocketAddress(host, service.port))
                        changed(peers.values.toList())
                    }
                    resolving = false
                    resolveNext()
                }
            })
        } catch (_: RuntimeException) {
            resolving = false
            warning()
        }
    }

    fun start(port: Int) {
        require(cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true)
        cm.registerNetworkCallback(request, watch)
        // Cover disconnection between choosing the address and registering the callback.
        require(cm.getLinkProperties(network)?.linkAddresses?.any { it.address == ip } == true)
        val service = NsdServiceInfo().apply {
            serviceType = SERVICE
            serviceName = "Neko-$id"
            this.port = port
            setAttribute("name", name)
            setAttribute("id", id)
            if (android.os.Build.VERSION.SDK_INT >= 33) network = this@Discovery.network
        }
        runCatching { nsd.registerService(service, NsdManager.PROTOCOL_DNS_SD, registration) }.onFailure { warning() }
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 33)
                nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, network, context.mainExecutor, listener)
            else nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { warning() }
    }

    override fun close() {
        closed = true
        runCatching { cm.unregisterNetworkCallback(watch) }
        runCatching { nsd.stopServiceDiscovery(listener) }
        runCatching { nsd.unregisterService(registration) }
    }
}
