package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.account.checkedSignedEvent
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.relay.LinkConsent
import dev.forgesworn.kithmoot.relay.LinkConsentState
import dev.forgesworn.kithmoot.relay.LinkJsonRequest
import dev.forgesworn.kithmoot.relay.LinkJsonTransport
import dev.forgesworn.kithmoot.relay.LinkRelayAddress
import dev.forgesworn.kithmoot.storage.PrivateBothyFileVault
import kotlinx.coroutines.future.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.util.Base64

internal const val MAX_BOTHY_FILE_BYTES = 64L * 1024 * 1024

internal class PrivateBothyLocation(val node: String, val hash: String) {
    val eventUrl: String get() = "ws://$node/events"
}

private val privateReference = Regex("fsl://([a-z2-7]{51}[aq])/([0-9a-f]{64})")

internal fun bothyFileOrigin(consent: LinkConsent): String {
    val events = LinkRelayAddress.canonicalForNode(consent.bothyNodeId)
    require(consent.state == LinkConsentState.ACTIVE && events == consent.canonicalUrl)
    return "fsl://${events.removePrefix("ws://").removeSuffix("/events")}/"
}

internal fun privateBothyLocation(url: String, hash: String): PrivateBothyLocation? {
    val match = privateReference.matchEntire(url) ?: return null
    val (node, pathHash) = match.destructured
    return if (pathHash == hash.lowercase()) PrivateBothyLocation(node, pathHash) else null
}

internal suspend fun uploadBothyAttachment(
    hash: String,
    body: ByteArray,
    consent: LinkConsent,
    signer: ParticipantSigner,
    permission: PrivateBothyFileVault.Permission,
    vault: PrivateBothyFileVault,
    transport: LinkJsonTransport,
    now: () -> Long,
    stillAllowed: () -> Boolean,
): String {
    val url = bothyFileOrigin(consent) + hash
    val location = requireNotNull(privateBothyLocation(url, hash))
    require(permission.scope == PrivateBothyFileVault.Scope(consent))
    require(body.size.toLong() in 73L..MAX_BOTHY_FILE_BYTES && Digests.sha256(body).toHex() == hash)
    fun allowed() = stillAllowed() && vault.permission(permission.scope, now()) == permission
    check(allowed()) { "The room or its private file permission changed." }
    val auth = signBothyFile("upload", hash, location.node, consent, signer, permission.until, now, ::allowed)
    val upload = vault.intent(permission, hash, now())
    fun dispatchAllowed() = allowed() && auth.expires > now()
    val reply = transport.request(LinkJsonRequest(consent.routeId, "PUT", "/upload", auth.header, body, ::dispatchAllowed)).await()
    try {
        check(reply.status in listOf(200, 201)) { "Bothy refused the upload (${reply.status}). The upload record was kept." }
        val descriptor = bothyFileResult(reply.body)
        check(descriptor["sha256"]?.jsonPrimitive?.content == hash && descriptor["size"]?.jsonPrimitive?.longOrNull == body.size.toLong()) {
            "The Bothy upload result did not match the file. The upload record was kept."
        }
        vault.markStored(upload)
        check(allowed()) { "The room or its private file permission changed. The upload record was kept." }
        return url
    } finally {
        reply.body.fill(0)
    }
}

internal suspend fun deleteBothyAttachment(
    upload: PrivateBothyFileVault.Upload,
    consent: LinkConsent,
    signer: ParticipantSigner,
    vault: PrivateBothyFileVault,
    transport: LinkJsonTransport,
    now: () -> Long,
    stillAllowed: () -> Boolean,
): String {
    require(upload.scope == PrivateBothyFileVault.Scope(consent) && upload in vault.uploads(upload.scope))
    val location = requireNotNull(privateBothyLocation(bothyFileOrigin(consent) + upload.hash, upload.hash))
    val auth = signBothyFile("delete", upload.hash, location.node, consent, signer, Long.MAX_VALUE, now, stillAllowed)
    val reply = transport.request(LinkJsonRequest(consent.routeId, "DELETE", "/${upload.hash}", auth.header,
        ByteArray(0), { stillAllowed() && auth.expires > now() })).await()
    try {
        check(stillAllowed()) { "The Bothy connection changed. The upload record was kept." }
        val outcome = if (reply.status == 404) {
            // An earlier deletion may have reached Bothy despite a lost receipt.
            val read = transport.request(LinkJsonRequest(consent.routeId, "GET", "/${upload.hash}", "",
                ByteArray(0), stillAllowed)).await()
            try {
                check(stillAllowed() && read.status == 404) { "Bothy did not confirm the file's absence. The upload record was kept." }
                "absent"
            } finally {
                read.body.fill(0)
            }
        } else {
            check(reply.status == 200) { "Bothy refused to remove the file (${reply.status}). The upload record was kept." }
            val result = bothyFileResult(reply.body)
            require(result["sha256"]?.jsonPrimitive?.content == upload.hash)
            when (result["blobDeleted"]?.jsonPrimitive?.booleanOrNull) {
                true -> "deleted"
                false -> "claim-removed"
                null -> error("Bothy did not confirm the file's deletion. The upload record was kept.")
            }
        }
        vault.forget(upload)
        return outcome
    } finally {
        reply.body.fill(0)
    }
}

private data class BothyFileAuthorisation(val header: String, val expires: Long)

private suspend fun signBothyFile(
    action: String,
    hash: String,
    node: String,
    consent: LinkConsent,
    signer: ParticipantSigner,
    until: Long,
    now: () -> Long,
    stillAllowed: () -> Boolean,
): BothyFileAuthorisation {
    require(signer.pubkey == consent.accountPubkey)
    val issued = now()
    val at = (issued - 1).coerceAtLeast(0)
    val expires = minOf(at + 90, until)
    check(expires > issued && stillAllowed()) { "Private file permission changed." }
    val tags = listOf(listOf("t", action), listOf("expiration", expires.toString()), listOf("server", node), listOf("x", hash))
    val content = if (action == "upload") "Upload blob $hash" else "Delete blob $hash"
    val event = checkedSignedEvent(signer.sign(24242, at, tags, content), signer.pubkey, 24242, at, tags, content)
    check(expires > now() && stillAllowed()) { "Private file approval expired or the room changed." }
    val header = "Nostr " + Base64.getEncoder().encodeToString(event.toJson().toString().encodeToByteArray())
    return BothyFileAuthorisation(header, expires)
}

private fun bothyFileResult(body: ByteArray) = Json.parseToJsonElement(
    body.also { require(it.size <= 64 * 1024) }.decodeToString(throwOnInvalidSequence = true),
).jsonObject

/** Reads one encrypted file only over the joined room's existing paired route.
 * The caller retains the room and account checks through the last handoff. */
internal suspend fun fetchBothyAttachment(
    attachment: ChatAttachment,
    consent: LinkConsent,
    destination: File,
    limit: Long,
    transport: LinkJsonTransport,
    stillAllowed: () -> Boolean,
) {
    val location = requireNotNull(privateBothyLocation(attachment.url, attachment.sha256))
    require(consent.state == LinkConsentState.ACTIVE && consent.canonicalUrl == location.eventUrl &&
        LinkRelayAddress.canonicalForNode(consent.bothyNodeId) == location.eventUrl) {
        "This file belongs to a different Bothy."
    }
    val size = attachment.size
    require(size != null && size in 73L..minOf(limit, MAX_BOTHY_FILE_BYTES)) {
        "This private file has an invalid download size."
    }
    fun guard() = check(stillAllowed()) { "The room or its Bothy connection changed." }
    guard()
    val response = transport.request(LinkJsonRequest(consent.routeId, "GET", "/${location.hash}", "",
        ByteArray(0), stillAllowed)).await()
    try {
        guard()
        check(response.status == 200) { "Bothy could not provide this file (${response.status})." }
        require(response.body.size.toLong() == size && Digests.sha256(response.body).toHex() == location.hash) {
            "The download does not match the file in the room."
        }
        destination.writeBytes(response.body)
        guard()
    } finally {
        response.body.fill(0)
    }
}
