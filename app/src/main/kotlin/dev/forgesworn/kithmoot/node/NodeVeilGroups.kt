package dev.forgesworn.kithmoot.node

import android.content.Context
import dev.forgesworn.kithmoot.account.publicKeyFrom
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.protocol.DisplayName
import dev.forgesworn.kithmoot.storage.EncryptedRoomStorage
import dev.forgesworn.kithmoot.storage.RoomStorage
import kotlinx.serialization.json.*
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal data class NodeVeilGroup(val id: String, val name: String, val members: List<String>, val groups: List<String>)

internal class NodeVeilGroups(private val storage: RoomStorage) {
    @Synchronized
    fun read(): List<NodeVeilGroup> {
        val bytes = storage.read() ?: return emptyList()
        try { return decode(bytes) } finally { bytes.fill(0) }
    }

    @Synchronized
    fun replace(expected: List<NodeVeilGroup>, replacement: List<NodeVeilGroup>, current: () -> Boolean): List<NodeVeilGroup> {
        check(read() == expected && current()) { "The node or its saved groups changed. Open the groups again." }
        val checked = validate(replacement)
        val bytes = encode(checked)
        try {
            check(current()) { "The paired node changed." }
            storage.write(bytes)
        } finally {
            bytes.fill(0)
        }
        return checked
    }

    companion object {
        private const val MAX_GROUPS = 256
        private const val MAX_ENTRIES = 4096
        private const val MAX_TEXT = 1024 * 1024
        private const val MAX_BYTES = 3 * MAX_TEXT
        private val idPattern = Regex("[a-zA-Z0-9_-]{1,64}")

        fun android(context: Context, pair: NodePair, sponsorship: Boolean = false): NodeVeilGroups {
            val purpose = if (sponsorship) "sponsors." else ""
            val alias = "kithmoot.node-groups.v1.$purpose${pair.owner}.${pair.serviceKey}"
            return NodeVeilGroups(EncryptedRoomStorage(context, alias, MAX_BYTES, alias.encodeToByteArray()))
        }

        fun decode(bytes: ByteArray): List<NodeVeilGroup> {
            require(bytes.size <= MAX_BYTES) { "The saved groups are too large to read." }
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            require(text.length <= MAX_TEXT) { "The saved groups are too large to read." }
            val array = Json.parseToJsonElement(text).jsonArray
            require(array.size <= MAX_GROUPS)
            return validate(array.map {
                val group = it.jsonObject
                fun items(name: String, limit: Int): List<String> {
                    val items = group.getValue(name).jsonArray
                    require(items.size <= limit)
                    return items.map { item -> item.jsonPrimitive.checkedText() }
                }
                NodeVeilGroup(group.text("id"), group.text("name"), items("members", MAX_ENTRIES), items("groups", MAX_GROUPS))
            })
        }

        fun encode(groups: List<NodeVeilGroup>): ByteArray {
            val text = JsonArray(validate(groups).map { group ->
                buildJsonObject {
                    put("id", group.id)
                    put("name", group.name)
                    put("members", JsonArray(group.members.map(::JsonPrimitive)))
                    put("groups", JsonArray(group.groups.map(::JsonPrimitive)))
                }
            }).toString()
            require(text.length <= MAX_TEXT) { "The groups are too large to save." }
            return text.encodeToByteArray()
        }

        fun validate(groups: List<NodeVeilGroup>): List<NodeVeilGroup> {
            require(groups.size <= MAX_GROUPS) { "Too many groups on this device." }
            val result = groups.map { group ->
                val name = DisplayName.sanitise(group.name)
                require(!name.isNullOrEmpty() && idPattern.matches(group.id)) { "Give the group a name." }
                require(group.members.size <= MAX_ENTRIES && group.groups.size <= MAX_GROUPS) { "The group is too large." }
                val keys = group.members.map {
                    requireNotNull(publicKeyFrom(it)) { "Enter public enrolment keys as npubs or 64 hex characters." }
                }
                NodeVeilGroup(group.id, name, keys.distinct().sorted(), group.groups.distinct().sorted())
            }
            val byId = result.associateBy { it.id }
            require(byId.size == result.size) { "Duplicate group IDs." }
            val visiting = mutableSetOf<String>()
            val done = mutableSetOf<String>()
            fun visit(id: String) {
                if (id in done) return
                require(visiting.add(id)) { "A group cannot include itself through another group." }
                val group = requireNotNull(byId[id]) { "An included group is missing." }
                group.groups.forEach(::visit)
                visiting.remove(id)
                done.add(id)
            }
            byId.keys.forEach(::visit)
            return result
        }

        fun members(groups: List<NodeVeilGroup>, id: String): List<String> {
            val byId = groups.associateBy { it.id }
            val seen = mutableSetOf<String>()
            val members = sortedSetOf<String>()
            fun include(groupId: String) {
                if (!seen.add(groupId)) return
                val group = requireNotNull(byId[groupId]) { "This group is missing." }
                members.addAll(group.members)
                group.groups.forEach(::include)
            }
            include(id)
            return members.toList()
        }
    }
}

/** The passphrase-protected group backup format used by Web and Desktop. */
internal object NodeVeilGroupBackup {
    private const val FORMAT = "kithmoot.veil-groups.v1"
    const val MAX_BYTES = 4 * 1024 * 1024 + 512
    private val base64 = Base64.getUrlEncoder().withoutPadding()

    fun encrypt(pair: NodePair, groups: List<NodeVeilGroup>, passphrase: CharArray): ByteArray {
        val salt = Entropy.bytes(16)
        val nonce = Entropy.bytes(12)
        val plaintext = NodeVeilGroups.encode(groups)
        try {
            val encrypted = cipher(Cipher.ENCRYPT_MODE, pair, passphrase, salt, nonce).doFinal(plaintext)
            return buildJsonObject {
                put("format", FORMAT)
                put("salt", base64.encodeToString(salt))
                put("nonce", base64.encodeToString(nonce))
                put("ciphertext", base64.encodeToString(encrypted))
            }.toString().encodeToByteArray()
        } finally {
            plaintext.fill(0)
        }
    }

    fun decrypt(pair: NodePair, bytes: ByteArray, passphrase: CharArray): List<NodeVeilGroup> {
        require(bytes.size <= MAX_BYTES) { "This group backup is too large to open." }
        val envelope = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
        require(envelope.keys == setOf("format", "salt", "nonce", "ciphertext") && envelope.text("format") == FORMAT)
        val salt = decode(envelope.text("salt").also { require(it.length == 22) })
        val nonce = decode(envelope.text("nonce").also { require(it.length == 16) })
        val encrypted = decode(envelope.text("ciphertext"))
        require(salt.size == 16 && nonce.size == 12 && encrypted.size >= 18)
        val plaintext = cipher(Cipher.DECRYPT_MODE, pair, passphrase, salt, nonce).doFinal(encrypted)
        try { return NodeVeilGroups.decode(plaintext) } finally { plaintext.fill(0) }
    }

    private fun decode(value: String): ByteArray = Base64.getUrlDecoder().decode(value).also {
        require(base64.encodeToString(it) == value)
    }

    private fun cipher(mode: Int, pair: NodePair, passphrase: CharArray, salt: ByteArray, nonce: ByteArray): Cipher {
        val first = passphrase.indexOfFirst { !it.isWhitespace() }
        val last = passphrase.indexOfLast { !it.isWhitespace() }
        require(passphrase.size <= 256 && first >= 0 && last - first + 1 >= 16) {
            "Use a passphrase of 16 to 256 characters."
        }
        val spec = PBEKeySpec(passphrase, salt, 600_000, 256)
        val key = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
            finally { spec.clearPassword() }
        try {
            val aad = JsonArray(listOf(FORMAT, pair.owner, pair.serviceKey).map(::JsonPrimitive))
            return Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                updateAAD(aad.toString().encodeToByteArray())
            }
        } finally {
            key.fill(0)
        }
    }
}

private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.checkedText()
private fun JsonPrimitive.checkedText(): String {
    require(isString)
    return content
}
