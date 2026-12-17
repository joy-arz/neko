package dev.localreels.share

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.net.Socket
import java.security.*
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.*
import javax.security.auth.x500.X500Principal

private class DeviceKey(private val alias: String) : X509ExtendedKeyManager() {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    init {
        if (!store.containsAlias(alias)) {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_NONE, "SHA-256", "SHA-384", "SHA-512")
                .setCertificateSubject(X500Principal("CN=Neko"))
                .setCertificateSerialNumber(BigInteger(120, SecureRandom()))
                .setCertificateNotAfter(Date(4102444800000L)).build()
            KeyPairGenerator.getInstance("EC", "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
        }
    }

    override fun getPrivateKey(name: String) = store.getKey(alias, null) as PrivateKey
    override fun getCertificateChain(name: String) = arrayOf(store.getCertificate(alias) as X509Certificate)
    override fun getClientAliases(type: String, issuers: Array<out Principal>?) =
        if (type == "EC") arrayOf(alias) else null
    override fun getServerAliases(type: String, issuers: Array<out Principal>?) = getClientAliases(type, issuers)
    override fun chooseClientAlias(types: Array<out String>, issuers: Array<out Principal>?, socket: Socket?) =
        alias.takeIf { "EC" in types }
    override fun chooseServerAlias(type: String, issuers: Array<out Principal>?, socket: Socket?) =
        alias.takeIf { type == "EC" }
}

// The certificate proves possession. Human comparison authenticates the peer on every connection.
// A public CA cannot attest to the offline peer. Wire.hello binds both device
// certificates to the displayed code before the two parties confirm the offer.
@android.annotation.SuppressLint("CustomX509TrustManager")
private object SelfSigned : X509TrustManager {
    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    override fun checkClientTrusted(chain: Array<out X509Certificate>, auth: String) {
        val leaf = chain.singleOrNull() ?: throw CertificateException("Expected one device certificate")
        leaf.checkValidity()
        if (leaf.publicKey.algorithm != "EC") throw CertificateException("Expected an EC key")
        try {
            leaf.verify(leaf.publicKey)
        } catch (e: GeneralSecurityException) {
            throw CertificateException(e)
        }
    }
    override fun checkServerTrusted(chain: Array<out X509Certificate>, auth: String) = checkClientTrusted(chain, auth)
}

internal fun secure(socket: Socket, sender: Boolean, alias: String): SSLSocket {
    val context = SSLContext.getInstance("TLS")
    context.init(arrayOf(DeviceKey(alias)), arrayOf(SelfSigned), null)
    val tls = context.socketFactory.createSocket(socket, socket.inetAddress.hostAddress, socket.port, true) as SSLSocket
    tls.useClientMode = sender
    if (!sender) tls.needClientAuth = true
    tls.enabledProtocols = tls.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
    tls.startHandshake()
    return tls
}
