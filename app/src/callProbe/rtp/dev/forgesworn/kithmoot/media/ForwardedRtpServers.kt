package dev.forgesworn.kithmoot.media

import android.os.Build
import org.webrtc.PeerConnection

/** Compiled into the disposable .callprobe debug APK only. The host address
 * belongs to the emulator. No network DNS, direct peers or custom URLs. */
internal fun forwardedRtpServers(servers: List<PeerConnection.IceServer>): List<PeerConnection.IceServer> {
    check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
    val server = servers.single()
    val url = server.urls.single()
    require(Regex("""turn:(?:forwarded|node)\.example:[0-9]{4,5}\?transport=udp""").matches(url) ||
        url == "turn:node.example:34893?transport=tcp")
    return listOf(PeerConnection.IceServer.builder("turn:10.0.2.2:" + url.substringAfterLast(':'))
        .setUsername(server.username).setPassword(server.password).createIceServer())
}
