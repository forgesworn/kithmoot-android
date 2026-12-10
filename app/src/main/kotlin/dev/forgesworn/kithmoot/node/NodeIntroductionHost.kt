package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.account.publicKeyFrom
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class NodeIntroductionHost(
    private val node: NodeRoomRecord,
    private val actor: ParticipantSigner,
    private val store: NodeIntroductions?,
    val pair: NodePair?,
    private val groups: NodeVeilGroups?,
    private val now: () -> Long,
    val current: () -> Boolean,
    private val root: () -> ByteArray?,
    private val blocked: (String) -> Boolean,
) {
    val keeper get() = store != null
    val canSponsorBot get() = NodeIntroductionWire.canSponsorBot(node, now())

    suspend fun create(guest: String, bot: Boolean): String {
        check(current())
        val result = NodeIntroductionWire.create(node, actor, guest, now(), bot)
        check(current())
        return result
    }

    suspend fun policy() = withKeeper { store, _ -> store.sponsors() }
    suspend fun entries() = withKeeper { store, key -> store.list(key, now()).filterNot { blocked(it.sponsor) } }
    suspend fun groups() = withKeeper { _, _ -> groups?.read().orEmpty() }

    suspend fun preview(id: String): NodeSponsorGroup = withKeeper { _, _ ->
        NodeSponsorGroup(id, NodeVeilGroups.members(groups?.read().orEmpty(), id))
    }

    suspend fun save(expected: NodeSponsors, accounts: String, reviewed: NodeSponsorGroup?) = withKeeper { store, key ->
        val keys = accounts.trim().split(Regex("\\s+")).filter(String::isNotEmpty).map {
            requireNotNull(publicKeyFrom(it)) { "Use account npubs or public keys." }
        }
        store.saveSponsors(expected, NodeSponsors(keys, reviewed), key, now(), current)
    }

    suspend fun add(envelope: String) = withKeeper { store, key -> store.add(envelope, key, now(), current) }
    suspend fun remove(id: String) = withKeeper { store, key -> store.remove(id, key, now(), current) }

    private suspend fun <T> withKeeper(action: (NodeIntroductions, ByteArray) -> T): T = withContext(Dispatchers.IO) {
        check(current())
        val vault = checkNotNull(store)
        val key = checkNotNull(root()) { "Open the room you manage to read its introductions." }
        try { action(vault, key).also { check(current()) } } finally { key.fill(0) }
    }
}
