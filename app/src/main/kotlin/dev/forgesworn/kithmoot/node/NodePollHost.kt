package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.account.publicKeyFrom
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import dev.forgesworn.kithmoot.protocol.VeilPollTally
import dev.forgesworn.kithmoot.protocol.VeilRoomPoll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Poll management for one opening of a keeper’s room. The root key stays in the room store. */
internal class NodePollHost(
    private val room: NodeRoomRecord,
    private val joinBase: String,
    private val now: () -> Long,
    private val roomAllowed: () -> Boolean,
    private val loadGroups: () -> List<NodeVeilGroup> = { emptyList() },
    private val loadRoot: () -> ByteArray?,
) {
    private val closed = AtomicBoolean(false)
    private val client = NodeClient(now = now, allowed = ::permitted)
    private var offset: Long? = null
    private data class Opening(val question: String, val members: List<String>, val seconds: Int, val quorum: Int)
    private var pending: Pair<Opening, VeilRoomPoll.Motion>? = null

    fun permitted(): Boolean = !closed.get() && roomAllowed()
    fun close() { closed.set(true) }

    suspend fun list(): List<NodePollRow> = withRoot { _, signer ->
        val list = retryNodeRead { client.listPolls(room, signer) }
        offset = list.now - now()
        list.polls
    }

    suspend fun groups(): List<Pair<NodeVeilGroup, List<String>>> = withContext(Dispatchers.IO) {
        check(permitted())
        val groups = loadGroups()
        check(permitted())
        groups.map { it to NodeVeilGroups.members(groups, it.id) }
            .filter { (_, keys) -> keys.size in 2..VeilRoomPoll.MAX_VOTERS }
    }

    suspend fun open(question: String, roster: String, seconds: Int, quorum: Int, expectedGroup: String? = null): String = withRoot { root, signer ->
        val members = roster.lineSequence().map(String::trim).filter(String::isNotEmpty).take(VeilRoomPoll.MAX_VOTERS + 1)
            .map { publicKeyFrom(it) ?: throw Input("Use one enrolment public key per line.") }.toList()
        val circle = try { VeilRoomPoll.Circle.from(members) }
            catch (_: IllegalArgumentException) { throw Input("Enter 2 to ${VeilRoomPoll.MAX_VOTERS} distinct enrolment public keys.") }
        if (expectedGroup != null && groups().find { it.first.id == expectedGroup }?.second != circle.members) {
            throw Input("This group changed. Choose it again to check who can vote.")
        }
        if (quorum !in 1..members.size) throw Input("Minimum turnout must fit the eligible group.")
        val opening = Opening(question.trim(), circle.members, seconds, quorum)
        val motion = pending?.takeIf { it.first == opening }?.second ?: run {
            val opens = nodeNow() - 1
            val closes = opens + seconds
            if (room.endsAt?.let { closes >= it } == true) throw Input("Choose a voting time that fits before the room ends.")
            VeilRoomPoll.signMotion(root, circle, UUID.randomUUID().toString(), opening.question, opens, closes, quorum)
                .also { pending = opening to it }
        }
        try { client.openPoll(room, signer, motion).also { pending = null } }
        catch (failure: NodeRequestException) {
            if (failure.code == "invalid-poll-window") pending = null
            throw failure
        }
    }

    suspend fun publish(row: NodePollRow): VeilPollTally.Result = withRoot { _, signer ->
        client.publishPoll(room, signer, row, nodeNow() + 30)
    }

    suspend fun result(row: NodePollRow): VeilPollTally.Result = withContext(Dispatchers.IO) {
        client.readPoll(room, row).verifiedResult(nodeNow() + 30)
    }

    suspend fun resultLink(row: NodePollRow): String? {
        val verified = result(row)
        if (!permitted()) return null
        require(row.closesAt in 1..253_402_300_799L)
        val snapshot = buildJsonObject {
            put("v", 1)
            put("question", row.question)
            put("ayes", verified.yes)
            put("noes", verified.no)
            put("closesAt", row.closesAt)
        }
        return "${joinBase}poll-result.html#result=" + Base64.getUrlEncoder().withoutPadding().encodeToString(snapshot.toString().encodeToByteArray())
    }

    fun link(row: NodePollRow, voter: Boolean): String? {
        if (!permitted()) return null
        val base = "${joinBase}poll.html#node=${URLEncoder.encode(room.origin, Charsets.UTF_8.name())}&poll=${row.id}"
        return if (voter) "$base&authority=${room.authority}&ticket=${row.ticket}" else base
    }

    private fun nodeNow(): Long = now() + requireNotNull(offset)

    private suspend fun <T> withRoot(run: suspend (ByteArray, LocalSigner) -> T): T = withContext(Dispatchers.IO) {
        check(permitted())
        val root = requireNotNull(loadRoot())
        try { run(root, LocalSigner(root)) } finally { root.fill(0) }
    }

    class Input(message: String) : IllegalArgumentException(message)
}
