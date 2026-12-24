package dev.forgesworn.kithmoot.media

import android.os.Build
import org.webrtc.PeerConnection

/** Compiled into the disposable .callprobe debug APK only. The host address
 * belongs to the emulator. No network DNS, direct peers or custom URLs. */
internal fun forwardedRtpServers(servers: List<PeerConnection.IceServer>): List<PeerConnection.IceServer> {
    check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
    val server = servers.single()
    val url = server.urls.single()
    // The local relay's own certificate cannot satisfy WebRTC, so its TLS
    // addresses are tried and fail as they would on a network that breaks TLS.
    val parts = requireNotNull(Regex("""(turns?):(?:forwarded|node|turn\.node)\.example:([0-9]{3,5}\?transport=(?:udp|tcp))""").matchEntire(url))
    return listOf(PeerConnection.IceServer.builder("${parts.groupValues[1]}:10.0.2.2:${parts.groupValues[2]}")
        .setUsername(server.username).setPassword(server.password).createIceServer())
}
