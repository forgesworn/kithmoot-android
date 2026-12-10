package dev.forgesworn.kithmoot.storage

import dev.forgesworn.kithmoot.relay.LinkConsent
import kotlinx.serialization.json.*

/** Local permission and upload provenance share the same encrypted, atomic record. */
internal class PrivateBothyFileVault(private val storage: RoomStorage) {
    data class Scope(val account: String, val room: String, val node: String, val route: String) {
        constructor(consent: LinkConsent) : this(consent.accountPubkey, consent.roomId, consent.bothyNodeId, consent.routeId)

        init {
            require(listOf(account, room, node).all { hex.matches(it) } && routeId.matches(route))
        }
    }

    data class Permission(val scope: Scope, val token: String, val until: Long) {
        init { require(token.matches(routeId) && until > 0) }
    }

    data class Upload(val scope: Scope, val hash: String, val stored: Boolean) {
        init { require(hex.matches(hash)) }
    }

    private data class State(val permissions: List<Permission>, val uploads: List<Upload>)

    @Synchronized fun allow(scope: Scope, until: Long): Permission {
        val state = load()
        val permission = Permission(scope, java.util.UUID.randomUUID().toString(), until)
        save(state.copy(permissions = state.permissions.filterNot { it.scope.account == scope.account && it.scope.room == scope.room } + permission))
        return permission
    }

    @Synchronized fun revoke(account: String, room: String) {
        val state = load()
        val remaining = state.permissions.filterNot { it.scope.account == account && it.scope.room == room }
        if (remaining != state.permissions) save(state.copy(permissions = remaining))
    }

    @Synchronized fun permission(scope: Scope, now: Long): Permission? =
        load().permissions.singleOrNull { it.scope == scope && it.until > now }

    @Synchronized fun intent(permission: Permission, hash: String, now: Long): Upload {
        val state = load()
        check(permission.until > now && permission in state.permissions) { "Private file permission changed." }
        val upload = Upload(permission.scope, hash, stored = false)
        check(state.uploads.none { it.scope == upload.scope && it.hash == hash }) { "An upload record already exists for this file." }
        save(state.copy(uploads = state.uploads + upload))
        return upload
    }

    @Synchronized fun markStored(upload: Upload) {
        val state = load()
        check(upload in state.uploads) { "The private file upload record changed." }
        save(state.copy(uploads = state.uploads.map { if (it == upload) it.copy(stored = true) else it }))
    }

    @Synchronized fun forget(upload: Upload) {
        val state = load()
        check(upload in state.uploads) { "The private file upload record changed." }
        save(state.copy(uploads = state.uploads - upload))
    }

    @Synchronized fun uploads(scope: Scope): List<Upload> = load().uploads.filter { it.scope == scope }

    private fun load(): State {
        val bytes = storage.read() ?: return State(emptyList(), emptyList())
        try {
            require(bytes.size <= MAX_BYTES)
            val root = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
            require(root.getValue("version").jsonPrimitive.int == 1)
            fun JsonObject.scope() = Scope(
                getValue("account").jsonPrimitive.content, getValue("room").jsonPrimitive.content,
                getValue("node").jsonPrimitive.content, getValue("route").jsonPrimitive.content,
            )
            val permissions = root.getValue("permissions").jsonArray.map {
                val o = it.jsonObject
                Permission(o.scope(), o.getValue("token").jsonPrimitive.content, o.getValue("until").jsonPrimitive.long)
            }
            val uploads = root.getValue("uploads").jsonArray.map {
                val o = it.jsonObject
                Upload(o.scope(), o.getValue("hash").jsonPrimitive.content, o.getValue("stored").jsonPrimitive.boolean)
            }
            require(permissions.distinctBy { it.scope.account to it.scope.room }.size == permissions.size)
            require(uploads.distinctBy { it.scope to it.hash }.size == uploads.size)
            return State(permissions, uploads)
        } finally {
            bytes.fill(0)
        }
    }

    private fun save(state: State) {
        fun JsonObjectBuilder.scope(scope: Scope) {
            put("account", scope.account); put("room", scope.room)
            put("node", scope.node); put("route", scope.route)
        }
        val bytes = buildJsonObject {
            put("version", 1)
            put("permissions", buildJsonArray {
                for (permission in state.permissions) add(buildJsonObject {
                    scope(permission.scope); put("token", permission.token); put("until", permission.until)
                })
            })
            put("uploads", buildJsonArray {
                for (upload in state.uploads) add(buildJsonObject {
                    scope(upload.scope); put("hash", upload.hash); put("stored", upload.stored)
                })
            })
        }.toString().encodeToByteArray()
        try {
            check(bytes.size <= MAX_BYTES) { "The private file journal is full. Review its uploads before adding another." }
            storage.write(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private companion object {
        const val MAX_BYTES = 256 * 1024
        val hex = Regex("[0-9a-f]{64}")
        val routeId = Regex("[A-Za-z0-9._:-]{1,128}")
    }
}
