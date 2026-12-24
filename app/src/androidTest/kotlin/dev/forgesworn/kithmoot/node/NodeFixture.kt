package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.storage.RoomStorage
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** A client for the disposable node on the machine that runs the emulator. */
internal fun fixtureNodeHttp(certificate: String, port: Int): OkHttpClient.Builder {
    require(port in 1024..65535)
    val cert = CertificateFactory.getInstance("X.509").generateCertificate(certificate.byteInputStream())
    val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("task-node", cert) }
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
        .trustManagers.single() as X509TrustManager
    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    // URL, Host, SNI and NIP-98 audiences stay node.example:443. Only the
    // test socket destination changes; default hostname verification stays.
    val sockets = object : SocketFactory() {
        override fun createSocket(): Socket = object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                val target = endpoint as InetSocketAddress
                require(target.port == 443 && target.address.hostAddress == "10.0.2.2")
                super.connect(InetSocketAddress("10.0.2.2", port), timeout)
            }
            override fun connect(endpoint: SocketAddress) = connect(endpoint, 0)
        }
        override fun createSocket(host: String, port: Int) = createSocket().apply { connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int) = createSocket().apply { bind(InetSocketAddress(local, localPort)); connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: InetAddress, port: Int) = createSocket().apply { connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int) = createSocket().apply { bind(InetSocketAddress(local, localPort)); connect(InetSocketAddress(host, port)) }
    }
    return OkHttpClient.Builder().socketFactory(sockets).sslSocketFactory(tls.socketFactory, trust)
        .dns(object : Dns { override fun lookup(hostname: String): List<InetAddress> {
            require(hostname == "node.example")
            return listOf(InetAddress.getByAddress(hostname, byteArrayOf(10, 0, 2, 2)))
        } })
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(10, TimeUnit.SECONDS)
}

internal class NativeNodeMemoryStorage : RoomStorage {
    private var bytes: ByteArray? = null
    @Synchronized override fun read() = bytes?.copyOf()
    @Synchronized override fun write(value: ByteArray) { bytes = value.copyOf() }
    @Synchronized override fun reset() { bytes = null }
}
