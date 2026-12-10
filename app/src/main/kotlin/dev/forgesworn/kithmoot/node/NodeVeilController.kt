package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import dev.forgesworn.kithmoot.protocol.VeilDeviceRequest
import dev.forgesworn.kithmoot.session.RoomIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject

internal class NodeVeilCancelled : CancellationException("Veil proof exchange cancelled")

internal data class NodeVeilView(val request: VeilDeviceRequest, val busy: Boolean = false, val message: String? = null,
    val roster: JsonObject? = null) {
    override fun toString() = "NodeVeilView(redacted)"
}

/** Holds one proof exchange while the caller still owns its room and device. */
internal class NodeVeilController {
    private sealed interface Action {
        data class Submit(val text: String) : Action { override fun toString() = "Submit(redacted)" }
        data object Refresh : Action
    }
    private class Pending(val request: VeilDeviceRequest, val job: Job, val roster: JsonObject?) {
        val actions = Channel<Action>(1)
    }
    private val lock = Any()
    private val state = MutableStateFlow<NodeVeilView?>(null)
    val view = state.asStateFlow()
    private var pending: Pending? = null

    fun submit(request: VeilDeviceRequest, text: String) {
        if (text.length <= VeilDeviceRequest.MAX_PROOF_LENGTH) send(request, Action.Submit(text))
    }

    fun refresh(request: VeilDeviceRequest) = send(request, Action.Refresh)

    fun cancel() {
        val job = synchronized(lock) {
            pending?.job.also { pending = null; state.value = null }
        }
        job?.cancel(NodeVeilCancelled())
    }

    private fun send(request: VeilDeviceRequest, action: Action) {
        synchronized(lock) {
            val current = pending?.takeIf { it.request === request && it.job.isActive } ?: return
            val shown = state.value?.takeUnless { it.busy } ?: return
            state.value = shown.copy(busy = true, message = null)
            if (current.actions.trySend(action).isFailure) state.value = shown
        }
    }

    /** True after submission. False asks the caller to issue a fresh challenge. */
    suspend fun awaitProof(request: VeilDeviceRequest, now: () -> Long, allowed: () -> Boolean,
        roster: JsonObject? = null, submit: suspend (JsonObject) -> Unit): Boolean = coroutineScope {
        check(allowed())
        val item = Pending(request, requireNotNull(currentCoroutineContext()[Job]), roster)
        synchronized(lock) {
            if (pending != null) throw NodeJoinRefusal("Finish the other Veil membership request first.")
            pending = item
            state.value = NodeVeilView(request, roster = roster)
        }
        try { waitForProof(item, now, allowed, submit) }
        finally {
            synchronized(lock) { if (pending === item) { pending = null; state.value = null } }
            item.actions.cancel()
        }
    }

    private suspend fun waitForProof(item: Pending, now: () -> Long, allowed: () -> Boolean,
        submit: suspend (JsonObject) -> Unit): Boolean {
        fun display(message: String) = synchronized(lock) {
            if (pending === item) state.value = NodeVeilView(item.request, message = message, roster = item.roster)
        }
        while (true) {
            val action = item.actions.receive()
            check(allowed())
            if (action is Action.Refresh) return false
            val text = (action as Action.Submit).text
            val at = now()
            if (at >= item.request.expiresAt) {
                display("This request expired. Get a new request to continue.")
                continue
            }
            val proof = try { item.request.complete(text, at) } catch (_: IllegalArgumentException) {
                display("Paste the completed Veil proof for this request.")
                continue
            }
            try {
                submit(proof)
                check(allowed())
                return true
            } catch (failure: NodeRequestException) {
                display(if (failure.retryable) "The node has not confirmed the proof. Try again."
                    else "The node refused this membership proof. Check your enrolment with the room host.")
            } catch (_: IllegalArgumentException) {
                display("The node returned an invalid Veil admission response.")
            }
        }
    }
}

internal suspend fun NodeVeilController.authoriseRoomDevice(node: NodeRoomRecord, identity: RoomIdentity,
    client: NodeClient, allowed: () -> Boolean, now: () -> Long, policy: NodeVeilPolicy? = null) {
    val end = node.endsAt ?: run { require(policy == null); return }
    val roster = policy?.roster(node)
    val device = LocalSigner(identity.deviceSecretKey)
    while (true) {
        check(allowed())
        val challenge = try { client.veilChallenge(node, device, required = policy != null) } catch (failure: NodeRequestException) {
            if (failure.code == "veil-admission-unavailable") throw NodeJoinRefusal("This device's Veil admission is unavailable.")
            throw failure
        } ?: return
        val request = try { VeilDeviceRequest.prepare(challenge, node.room, end, identity.deviceSecretKey, now()) }
            catch (_: IllegalArgumentException) { throw NodeJoinRefusal("The node returned an invalid Veil challenge.") }
        if (awaitProof(request, now, allowed, roster) { client.submitVeilAdmission(node, it, device) }) return
    }
}
