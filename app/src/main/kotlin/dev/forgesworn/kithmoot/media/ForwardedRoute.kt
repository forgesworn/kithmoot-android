package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription

/** UDP carries speech best. TLS on 443 passes where little else does. */
internal fun forwardedRouteOrder(urls: List<String>): List<String> = urls.sortedBy {
    when {
        it.startsWith("turn:") && it.endsWith("transport=udp") -> 0
        it.startsWith("turns:") && it.contains(":443?") -> 1
        it.startsWith("turns:") -> 2
        else -> 3
    }
}

/** The first address that [reaches], each with a head start on the next. */
internal suspend fun firstRoute(urls: List<String>, headStartMs: Long = 700, timeoutMs: Long = 8000,
    reaches: suspend (String) -> Boolean): String = withTimeout(timeoutMs) {
    coroutineScope {
        val answers = Channel<Pair<String, Boolean>>(Channel.UNLIMITED)
        val attempts = CoroutineScope(coroutineContext).launch {
            for (url in urls) {
                val refused = CompletableDeferred<Unit>()
                launch { val ok = reaches(url); answers.send(url to ok); if (!ok) refused.complete(Unit) }
                withTimeoutOrNull(headStartMs) { refused.await() }
            }
        }
        try {
            repeat(urls.size) { val (url, ok) = answers.receive(); if (ok) return@coroutineScope url }
            throw IllegalStateException("No relay can be reached")
        } finally { attempts.cancel() }
    }
}

/** Find which of the node's own relay addresses this network lets through,
 * before asking for a place in a call. An audience has one connection per
 * device, so a wrong guess there would cost everybody a new round.
 *
 * Only the room's signed addresses are tried, and no other kind of candidate
 * may be gathered. The trial connections carry no media and leave the shared
 * audio device alone. */
internal suspend fun findForwardedRoute(factory: PeerConnectionFactory, scope: CoroutineScope,
    urls: List<String>, username: String, credential: String): String {
    require(urls.isNotEmpty())
    return withContext(scope.coroutineContext.minusKey(kotlinx.coroutines.Job)) {
        firstRoute(forwardedRouteOrder(urls)) { url -> relayAnswers(factory, url, username, credential) }
    }
}

private suspend fun relayAnswers(factory: PeerConnectionFactory, url: String, username: String, credential: String): Boolean {
    val found = CompletableDeferred<Boolean>()
    val server = PeerConnection.IceServer.builder(listOf(url)).setUsername(username).setPassword(credential).createIceServer()
    val configuration = PeerConnection.RTCConfiguration(forwardedRtpServers(listOf(server))).apply {
        iceTransportsType = PeerConnection.IceTransportsType.RELAY
        sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
    }
    val peer = factory.createPeerConnection(configuration, object : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate?) { if (candidate?.sdp?.contains(" typ relay") == true) found.complete(true) }
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) found.complete(false)
        }
        override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
        override fun onAddStream(stream: MediaStream?) = Unit
        override fun onRemoveStream(stream: MediaStream?) = Unit
        override fun onDataChannel(channel: DataChannel?) = Unit
        override fun onRenegotiationNeeded() = Unit
    }) ?: return false
    var channel: DataChannel? = null
    try {
        channel = peer.createDataChannel("", DataChannel.Init())
        val described = object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription?) = Unit
            override fun onSetSuccess() = Unit
            override fun onCreateFailure(message: String?) { found.complete(false) }
            override fun onSetFailure(message: String?) { found.complete(false) }
        }
        peer.setLocalDescription(described)
        return found.await()
    } finally {
        runCatching { channel?.dispose() }
        peer.dispose()
    }
}
