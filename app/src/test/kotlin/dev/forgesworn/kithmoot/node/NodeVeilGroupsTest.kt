package dev.forgesworn.kithmoot.node

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class NodeVeilGroupsTest {
    private val pair = NodePair("https://node.example", "b".repeat(64), "a".repeat(64))
    private val passphrase = "des mots de passe en été".toCharArray()
    private val nested = NodeVeilGroup("ops", "Opérations", listOf("1".repeat(64)), emptyList())
    private val parent = NodeVeilGroup("all", "Full group", listOf("2".repeat(64)), listOf(nested.id))
    private val groups = listOf(nested, parent)

    @Test fun readsTheWebBackupAndBindsItToTheOriginalAccountAndNode() {
        val backup = checkNotNull(javaClass.getResourceAsStream("/veil-groups-web-backup.json")).use { it.readBytes() }
        assertEquals(groups, NodeVeilGroupBackup.decrypt(pair, backup, passphrase))
        assertFails { NodeVeilGroupBackup.decrypt(pair.copy(serviceKey = "c".repeat(64)), backup, passphrase) }
        assertFails { NodeVeilGroupBackup.decrypt(pair.copy(owner = "d".repeat(64)), backup, passphrase) }
        val encoded = NodeVeilGroupBackup.encrypt(pair, groups, passphrase)
        assertEquals(groups, NodeVeilGroupBackup.decrypt(pair, encoded, passphrase))
    }

    @Test fun nestedGroupsDeduplicateAndRejectCycles() {
        val repeated = parent.copy(members = parent.members + nested.members)
        assertEquals(groups.flatMap { it.members }.sorted(), NodeVeilGroups.members(listOf(nested, repeated), parent.id))
        assertFails { NodeVeilGroups.validate(listOf(nested.copy(groups = listOf(parent.id)), parent)) }
        assertFails { NodeVeilGroups.validate(listOf(parent)) }
    }

    @Test fun replacingGroupsFencesConcurrentEditsAndPairChanges() {
        val store = NodeVeilGroups(NodeMemoryStorage())
        store.replace(emptyList(), groups) { true }
        assertFails { store.replace(emptyList(), listOf(nested)) { true } }
        assertFails { store.replace(groups, listOf(nested)) { false } }
        assertEquals(groups, store.read())
    }
}
