package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RelaySocketFactory
import dev.forgesworn.kithmoot.session.RoomIdentity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import java.net.URI

private const val ASK_CONFIRM_MS = 6000L
/** The node's relay said no to the request itself, so waiting for the keeper would not help. */
internal const val ASK_REFUSED_BY_NODE = "This room's node did not take the request. Check this phone's date and time are set automatically, then ask again."
internal const val ASK_UNANSWERED_BY_NODE = "This room's node did not answer. Check your connection, then ask again."

/** A link permits only one bounded encrypted ask. The waiting socket has no
 * room grant; a validated root answer is persisted before room access begins.
 * Decline is silent and never deletes data or chooses another relay. */
internal suspend fun joinNodeAsGuest(record: NodeRoomRecord, identity: RoomIdentity, store: NodeStore, sockets: RelaySocketFactory,
    allowed: () -> Boolean, now: () -> Long = { System.currentTimeMillis() / 1000 }, name: String? = null,
    onWaiting: (Long) -> Unit = {}): NodeCustody = coroutineScope {
    check(allowed())
    val node = requireNotNull(NodeRooms.read(record.wire, now(), record.authority))
    val ask = NodeAdmissions.request(node, identity.deviceSecretKey, identity.credential.toJson(), now(), name,
        lifetime = NODE_ASK_SECONDS - NODE_ASK_CLOCK_MARGIN_SECONDS)
    val transport = NodeRoomTransport.create(node, LocalSigner(identity.deviceSecretKey), NodeDoor.ASK, sockets, this, now, allowed)
    val admitted = CompletableDeferred<NodeCustody>()
    var receiving: Job? = null
    val permissionWatch = launch { while (isActive) { if (!allowed()) throw NodeRequestException(403); delay(1000) } }
    try {
        transport.start()
        withTimeout(8000) { transport.connected.first { node.relay in it } }
        android.util.Log.i("KithMootJoin", "node ask door connected")
        receiving = launch(start = CoroutineStart.UNDISPATCHED) {
            transport.subscribe(listOf(Filter(kinds = listOf(1059), tags = mapOf("#p" to listOf(identity.devicePubkey))))).collect { event ->
                if (admitted.isCompleted || !allowed()) return@collect
                val answer = NodeAdmissions.readAnswer(node, identity.deviceSecretKey, event.toJson(), ask.requestId, ask.expiresAt, now())
                if (answer !is NodeRoomAdmission) return@collect
                try {
                    check(allowed())
                    fun update(current: NodeCustody?): NodeCustody {
                        require(current == null || current.node.event.id == node.event.id && current.device == identity.devicePubkey && current.pendingClose == null)
                        val receiver = GrantReceiver.restore(node.authority, node.room, identity.devicePubkey, current?.receiver)
                        receiver.offer(answer.grant)
                        require(receiver.grantsFor(URI(node.origin).host, now()).any { it.event.id == NodeEvidence.string(answer.grant, "id") })
                        val idSeals = identity.sealKeys; val idPqs = identity.pqSealKeys
                        val curSeals = current?.sealKeys.orEmpty(); val curPqs = current?.pqSealKeys.orEmpty()
                        val values = try {
                            buildJsonObject {
                                current?.wire?.forEach { (key, value) -> put(key, value) }
                                put("v", 1); put("node", node.wire); put("participant", identity.participant); put("deviceKey", identity.deviceSecretKey.toHex())
                                put("credential", identity.credential.toJson()); put("secret", answer.secret.toHex()); put("phase", "admitted")
                                put("grant", answer.grant); put("epochHint", answer.epochHint); put("receiver", receiver.snapshot())
                                putNodeSealKeys(idSeals, idPqs, curSeals, curPqs)
                            }
                        } finally {
                            zeroSealKeys(idSeals, idPqs); zeroSealKeys(curSeals, curPqs)
                        }
                        return NodeCustody.read(values)
                    }
                    val saved = store.admit(identity.participant, node.room, ::update)
                    check(allowed()); admitted.complete(saved)
                } finally { answer.secret.fill(0) }
            }
        }
        check(allowed())
        val began = android.os.SystemClock.elapsedRealtime()
        val published = transport.publishConfirmed(ask.event, ASK_CONFIRM_MS)
        val waited = android.os.SystemClock.elapsedRealtime() - began
        // An answer of no comes back at once; silence runs to the end of the wait.
        val refused = !published && waited < ASK_CONFIRM_MS - 500
        android.util.Log.i("KithMootJoin", "node ask published: $published${if (published) "" else " outcome=${if (refused) "refused" else "no answer"} after=${waited}ms"}")
        if (!published) throw NodeJoinRefusal(if (refused) ASK_REFUSED_BY_NODE else ASK_UNANSWERED_BY_NODE)
        onWaiting(ask.expiresAt)
        withTimeout(maxOf(1, minOf(NODE_ASK_SECONDS, ask.expiresAt - now())) * 1000) { admitted.await() }
    } finally { transport.close(); receiving?.cancel(); permissionWatch.cancel() }
}
