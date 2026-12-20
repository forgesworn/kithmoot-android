package dev.forgesworn.kithmoot.mixed

import dev.forgesworn.kithmoot.BuildConfig
import dev.forgesworn.kithmoot.account.EngineSessions
import dev.forgesworn.kithmoot.account.checkAdminInvitationInspection
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.mls.VmlsBoxes
import dev.forgesworn.kithmoot.mls.VmlsRuntime
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.storage.bindingRequest
import dev.forgesworn.vmls.ffi.*
import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.json.*

// A second test issuer makes two real Admin2 invitations for the same room
// and installation. It has no access to the app account, signer or storage.
// Its local session and all three disposable keys die with this operation.
private data class RoutePair(val issuer: String, val privateCode: String, val mailboxCode: String)

private fun routePair(target: VmlsAdminInvitationContextV2, now: Long): RoutePair {
    val random = SecureRandom()
    val keys = List(3) { ByteArray(32).also(random::nextBytes) }
    val (identity, device, rendezvous) = keys
    try {
        val issuer = Schnorr.publicKeyHex(identity)
        val credential = Events.sign(identity, 20460, now, listOf(
            listOf("d", issuer), listOf("device", Schnorr.publicKeyHex(device)),
            listOf("expiration", (now + 86400).toString()), listOf("scope", "person"),
        ), "")
        val request = bindingRequest(credential, target.groupHome, now)
        val at = now.toULong()
        EngineSessions(Schnorr.publicKey(device), Schnorr.publicKey(rendezvous)).platform.use { platform ->
            val created = prepareCreateAdminInvitationProfile(platform, at, request, target.groupInstallation).use { pending ->
                val sign = pending.request()
                pending.complete(at, sign.operation, Schnorr.sign(sign.digest, device))
            }
            created.session.use { session ->
                fun advance(step: VmlsStep) {
                    val snapshot = requireNotNull(step.snapshot)
                    snapshot.plaintext.fill(0)
                    session.commitAck(snapshot.generation, snapshot.generation)
                }
                advance(created.step)
                fun issue(route: VmlsReturnRoute): String {
                    val destination = VmlsInvitationTarget(target.joinerPersona, target.joinerDevice,
                        target.joinerRz, target.joinerHome, route, at + 1800uL)
                    return session.prepareAdminInvitation(at, destination).use { pending ->
                        val sign = pending.request()
                        advance(session.completeAdminInvitation(at, pending, sign.operation, Schnorr.sign(sign.digest, device)))
                        val bytes = session.issuedInvitation(sign.context.invitationId, at)
                        try {
                            val original = Base64.getEncoder().encodeToString(bytes)
                            val scanned = invitationScreens(original).invitationFromScreen()
                            check(scanned == original)
                            val inspection = inspectAdminInvitation(at, bytes, emptyList())
                            checkAdminInvitationInspection(inspection)
                            val context = inspection.context
                            check(context.inviterPersona.toHex() == issuer && context.groupId.contentEquals(session.groupId()))
                            check(context.joinerPersona.contentEquals(target.joinerPersona) &&
                                context.joinerDevice.contentEquals(target.joinerDevice) && context.joinerRz.contentEquals(target.joinerRz) &&
                                context.joinerHome.contentEquals(target.joinerHome) && context.groupHome.contentEquals(target.groupHome))
                            when (route) {
                                VmlsReturnRoute.PrivateOob -> check(context.returnRoute == route)
                                is VmlsReturnRoute.LinkMailbox -> check((context.returnRoute as VmlsReturnRoute.LinkMailbox).node.contentEquals(route.node))
                            }
                            scanned
                        } finally { bytes.fill(0) }
                    }
                }
                return RoutePair(issuer, issue(VmlsReturnRoute.PrivateOob), issue(VmlsReturnRoute.LinkMailbox(target.groupHome)))
            }
        }
    } finally { keys.forEach { it.fill(0) } }
}

// No automatic approval driver runs for this operation. Any request for
// consent stalls the test and fails its deadline. Only flags leave Android.
internal suspend fun invitationRefusals(boxes: VmlsBoxes, persona: String, input: JsonObject): JsonObject {
    check(BuildConfig.DEBUG && BuildConfig.LAB_METADATA_OBSERVER && BuildConfig.INVITATION_PROFILE == "admin2")
    require("invitationScreens" in input && "authorization" !in input && "response" !in input)
    val opened = (boxes as VmlsRuntime).startOpen(persona)
    opened.join()
    fun unchanged() {
        check(!opened.isCancelled && boxes.state.value.persona == persona && boxes.state.value.error == null)
        check(boxes.rooms.value.isEmpty() && boxes.consent.value == null && boxes.adminInvitationConsent.value == null)
    }
    unchanged()
    val inviter = input.getValue("inviter").jsonPrimitive.content
    val original = input.invitationFromScreen()
    val now = System.currentTimeMillis() / 1000
    val bytes = Base64.getDecoder().decode(original)
    val actual = try { inspectAdminInvitation(now.toULong(), bytes, emptyList()) } finally { bytes.fill(0) }
    checkAdminInvitationInspection(actual)
    val target = actual.context
    check(target.inviterPersona.toHex() == inviter && target.joinerPersona.toHex() == persona &&
        target.joinerDevice.toHex() == input.getValue("expectedDevice").jsonPrimitive.content &&
        target.returnRoute == VmlsReturnRoute.PrivateOob)
    val controls = routePair(target, now)
    check(controls.issuer != inviter && controls.issuer != persona)
    suspend fun refuses(reason: String, action: suspend () -> String) {
        val failure = try { action(); error("Unexpected invitation success") } catch (e: IllegalArgumentException) { e }
        check(failure.message == reason)
        unchanged()
    }
    refuses("The invitation does not match the independently selected inviter.") {
        boxes.reviewPrivateAdminInvitation(persona, controls.issuer, original)
    }
    // Acceptance currently uses a plain require. The review above gives the
    // named reason. The live join later uses the exact same browser images.
    refuses("Failed requirement.") { boxes.acceptPrivateAdminInvitation(persona, controls.issuer, original, "Unmatched contact") }
    val correct = boxes.reviewPrivateAdminInvitation(persona, controls.issuer, controls.privateCode)
    check(correct.lines().contains("Return: authenticated private OOB"))
    val routeReason = "This invitation requires a separate mailbox. It cannot use the in-person exchange."
    refuses(routeReason) { boxes.reviewPrivateAdminInvitation(persona, controls.issuer, controls.mailboxCode) }
    refuses(routeReason) { boxes.acceptPrivateAdminInvitation(persona, controls.issuer, controls.mailboxCode, "Mailbox only") }
    return buildJsonObject {
        put("wrongInviterReviewRefused", true)
        put("wrongInviterAcceptRefused", true)
        put("fixturePrivateReviewPassed", true)
        put("mailboxReviewRefused", true)
        put("mailboxAcceptRefused", true)
        put("noRoomVisible", true)
    }
}
