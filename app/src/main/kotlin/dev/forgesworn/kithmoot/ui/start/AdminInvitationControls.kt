package dev.forgesworn.kithmoot.ui.start

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.mls.ExperimentalInvitationTarget
import dev.forgesworn.kithmoot.mls.InvitationWordPrompt
import dev.forgesworn.kithmoot.mls.ManualJoinCode
import dev.forgesworn.kithmoot.mls.PrivateGroupTransfer
import dev.forgesworn.kithmoot.mls.PrivateGroupTransfer.Kind
import dev.forgesworn.kithmoot.mls.VmlsBoxes
import dev.forgesworn.kithmoot.ui.settings.admin2ProductSelected
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Manual private ceremony. Every byte exchange remains private and explicit. */
@Composable
internal fun AdminInvitationControls(boxes: VmlsBoxes, persona: String, signer: () -> dev.forgesworn.kithmoot.account.ParticipantSigner?) {
    val state by boxes.state.collectAsState()
    val consent by boxes.adminInvitationConsent.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var session by remember(persona) { mutableStateOf("") }
    var name by remember { mutableStateOf("Private group") }
    var box by remember { mutableStateOf("") }
    var guestHomeCode by remember { mutableStateOf("") }
    var targetPersona by remember { mutableStateOf("") }
    var targetDevice by remember { mutableStateOf("") }
    var targetRendezvous by remember { mutableStateOf("") }
    var targetHome by remember { mutableStateOf("") }
    var trustedInviter by remember { mutableStateOf("") }
    val inviterKeyValid = remember(trustedInviter) { trustedInviter.matches(Regex("[0-9a-f]{64}")) }
    var authenticated by remember(persona, trustedInviter) { mutableStateOf(false) }
    val compareWords = admin2ProductSelected
    var joinCode by remember(persona) { mutableStateOf("") }
    var invitationText by remember(persona) { mutableStateOf("") }
    var replyText by remember(persona) { mutableStateOf("") }
    val authorization = remember(invitationText, compareWords) {
        if (compareWords) runCatching { PrivateGroupTransfer.readInvitation(invitationText) }.getOrNull().orEmpty()
        else invitationText
    }
    val protectedReply = remember(authorization, replyText, compareWords) {
        if (compareWords) runCatching { PrivateGroupTransfer.readReply(authorization, replyText) }.getOrNull() else null
    }
    val response = if (compareWords) protectedReply?.raw.orEmpty() else replyText
    var prompt by remember(persona, session, authorization) { mutableStateOf<InvitationWordPrompt?>(null) }
    var sentReply by remember(persona, session, authorization) { mutableStateOf<PrivateGroupTransfer.Reply?>(null) }
    DisposableEffect(boxes, persona) { onDispose { boxes.clearAdminWords() } }
    // Keep the exact witnessed exchange visible until the user answers.
    // In particular, tapping or selecting the reply to share it must not require a second import.
    val comparing = prompt != null && prompt === boxes.adminWordPrompt(persona, session)
    fun clearComparison() { prompt = null }
    fun setInvitation(value: String) {
        invitationText = value
        replyText = ""
        clearComparison()
    }
    fun pasted(value: String): String = if (compareWords)
        runCatching { PrivateGroupTransfer.pasted(value) }.getOrDefault("") else value.trim()
    var registrationRequest by remember(persona) { mutableStateOf("") }
    var registrationReview by remember { mutableStateOf("") }
    var registrationReceipt by remember(persona) { mutableStateOf("") }
    var roles by remember(persona, session) { mutableStateOf<dev.forgesworn.kithmoot.mls.ExperimentalAdminRoles?>(null) }
    var roleIntent by remember(persona, session) { mutableStateOf<Pair<dev.forgesworn.kithmoot.mls.ExperimentalAdminRoles, dev.forgesworn.kithmoot.mls.ExperimentalAdminDevice>?>(null) }
    var removeLeaf by remember { mutableStateOf("") }
    var review by remember(persona, authorization, trustedInviter, authenticated) { mutableStateOf("") }
    fun run(action: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try { message = action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { message = error.message ?: "Operation refused." }
            finally { busy = false }
        }
    }
    OutlinedCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Private invitations", style = MaterialTheme.typography.titleMedium)
            Text("Manual private ceremony on one paired home. Group admins manage membership: only current designated device admins may invite, add or remove members, promote or demote. A role belongs to one exact MLS device leaf. Node keeper authority is separate. Use an authenticated private channel; this panel publishes nothing to relays or a directory.")
            OutlinedTextField(guestHomeCode, { guestHomeCode = it.trim() }, label = { Text("Guest home pairing code") }, maxLines = 4)
            Button({ run {
                val actor = requireNotNull(signer()).also { check(it.pubkey == persona) }
                boxes.pairPrivateInvitationHome(actor, guestHomeCode) { signer() === actor && actor.pubkey == persona }
                guestHomeCode = ""
                "Home paired. Ask its keeper to authorize this phone's MLS device separately, then check the box. Pairing grants no storage rights."
            } }, enabled = !busy) { Text("Pair guest home without storage grant") }
            OutlinedTextField(name, { name = it }, label = { Text("Local room name") })
            OutlinedTextField(box, { box = it.trim() }, label = { Text("Paired group home node (hex)") })
            Text("Paired homes: ${state.boxes.joinToString { it.box }}")
            Button({ run { boxes.createAdminInvitationRoom(persona, box, name).also { session = it } } }, enabled = !busy && !comparing) { Text("Create private group") }
            OutlinedTextField(session, { clearComparison(); session = it.trim() }, enabled = !busy, readOnly = comparing, label = { Text("Local session id (hex)") })
            Button({ run { roles = boxes.currentAdminRoles(persona, session); "Applied native MLS roles loaded." } }, enabled = !busy) { Text("Refresh current device admin roles") }
            roles?.let { current ->
                Text("MLS epoch: ${current.epoch}\nAdmin set: ${current.commitment}\nThis device is ${if (current.ownIsAdmin) "a group admin" else "a member"}. Node keeper rights are separate.")
                current.devices.forEach { member ->
                    Text("Persona: ${member.persona}\nDevice: ${member.device}\nLeaf: ${member.leaf}\nRole: ${if (member.admin) "Group admin" else "Member"}")
                    if (current.ownIsAdmin) TextButton({ roleIntent = current to member }, enabled = !busy && (!member.admin || current.devices.count { it.admin } > 1)) {
                        Text(if (member.admin) "Demote this device" else "Promote this device")
                    }
                }
            }
            Text("Issue to the exact device agreed privately. The invitation lasts six hours. Joining needs more than one hour of validity remaining. Expiry must fit the inviter’s current room binding.")
            if (compareWords) {
                Text("Joining a group", style = MaterialTheme.typography.titleSmall)
                Text("Show the join code to your inviter or send it privately. Keep this screen open until you have compared words. Leaving it requires a new code.")
                state.boxes.filter { it.routeId.isNotBlank() }.forEach { home ->
                    TextButton({ run {
                        clearComparison()
                        joinCode = boxes.beginAdminJoin(persona, home.box, home.routeId) {
                            signer()?.pubkey == persona && boxes.state.value.boxes.any { it.box == home.box && it.routeId == home.routeId }
                        }
                        "Share this join code with your inviter."
                    } }, enabled = !busy && !comparing) { Text("Make join code for ${home.name}") }
                }
                Text("Inviting someone", style = MaterialTheme.typography.titleSmall)
                Text("Paste the code they sent you and check their account and device before issuing the invitation.")
                OutlinedTextField(joinCode, { clearComparison(); joinCode = pasted(it) }, enabled = !busy, readOnly = comparing,
                    label = { Text("Join code") }, maxLines = 4)
                AdminTransferCodes(joinCode, null, !busy, !comparing, Kind.JOIN) { clearComparison(); joinCode = it }
                val destination = remember(joinCode) { runCatching { ManualJoinCode.parse(joinCode) }.getOrNull() }
                if (joinCode.isNotBlank() && destination == null) Text("Enter one complete join code.")
                destination?.let {
                    SelectionContainer { Text("Account\n" + it.persona + "\nDevice\n" + it.device +
                        "\nRendezvous key\n" + it.rendezvous + "\nPaired home\n" + it.home) }
                }
            } else {
                OutlinedTextField(targetPersona, { targetPersona = it.trim() }, label = { Text("Intended persona") })
                OutlinedTextField(targetDevice, { targetDevice = it.trim() }, label = { Text("Intended MLS device") })
                OutlinedTextField(targetRendezvous, { targetRendezvous = it.trim() }, label = { Text("Intended rendezvous key") })
                OutlinedTextField(targetHome, { targetHome = it.trim() }, label = { Text("Intended leaf home") })
            }
            Button({ run {
                clearComparison()
                val expiry = System.currentTimeMillis() / 1000 + 6 * 3600
                val target = if (compareWords) ManualJoinCode.parse(joinCode).target(expiry)
                    else ExperimentalInvitationTarget(targetPersona, targetDevice, targetRendezvous, targetHome, expiry)
                val raw = boxes.issuePrivateAdminInvitation(persona, session, target)
                setInvitation(if (compareWords) PrivateGroupTransfer.invitation(raw) else raw)
                "Invitation protected. Share it only with the intended person in private."
            } }, enabled = !busy && !comparing) { Text("Issue private invitation") }
            OutlinedTextField(invitationText, { setInvitation(pasted(it)); review = "" }, enabled = !busy, readOnly = comparing,
                label = { Text(if (compareWords) "Private invitation" else "Private invitation bytes (base64)") }, maxLines = 6)
            if (compareWords && invitationText.isNotBlank() && authorization.isEmpty()) Text("Enter one complete invitation.")
            OutlinedTextField(trustedInviter, { trustedInviter = it.trim() }, enabled = !busy, label = { Text("Inviter persona from independent trusted source") })
            Row {
                Checkbox(authenticated, { authenticated = it }, enabled = !busy)
                Text("I selected this persona through an authenticated contact or private ceremony, independently of the invitation.")
            }
            key(persona, session, trustedInviter, authenticated) {
                AdminTransferCodes(invitationText, null, !busy, !comparing && authenticated && inviterKeyValid,
                    if (compareWords) Kind.INVITATION else null) {
                    setInvitation(it); review = ""
                }
            }
            Button({ run { boxes.reviewPrivateAdminInvitation(persona, trustedInviter, authorization).also { review = it } } }, enabled = !busy && !comparing && authenticated && inviterKeyValid && authorization.isNotEmpty()) { Text("Review intended context") }
            if (review.isNotEmpty()) {
                SelectionContainer { Text(review) }
                Button({ run { boxes.acceptPrivateAdminInvitation(persona, trustedInviter, authorization, name).also { session = it } } }, enabled = !busy && !comparing && authenticated && inviterKeyValid) { Text("Confirm context and accept invitation") }
            }
            Button({ run {
                clearComparison()
                val raw = boxes.exportPrivateAdminInvitationResponse(persona, session, authorization)
                if (compareWords) {
                    prompt = boxes.adminWordPrompt(persona, session)
                    val nonce = prompt?.reveal ?: sentReply?.takeIf { it.raw == raw }?.nonce
                    if (nonce == null) {
                        replyText = ""
                        return@run "Already confirmed. If they lost your reply, start a new invitation."
                    }
                    replyText = PrivateGroupTransfer.reply(authorization, raw, nonce)
                    sentReply = PrivateGroupTransfer.Reply(raw, nonce)
                } else replyText = raw
                "Show your reply or send it privately. Keep this screen open while comparing words."
            } }, enabled = !busy && !comparing && (!compareWords || authorization.isNotBlank())) { Text("Export original response / retry") }
            OutlinedTextField(replyText, { clearComparison(); replyText = pasted(it) }, enabled = !busy, readOnly = comparing,
                label = { Text(if (compareWords) "Private reply" else "Private response bytes (base64)") }, maxLines = 6)
            if (compareWords && replyText.isNotBlank() && protectedReply == null) Text("Check the reply and its original invitation.")
            key(persona, session) {
                AdminTransferCodes(replyText, authorization, !busy, !comparing && authorization.isNotEmpty(),
                    if (compareWords) Kind.REPLY else null) { clearComparison(); replyText = it }
            }
            if (!comparing) Button({ run {
                val status = boxes.importPrivateAdminInvitationResponse(persona, session, authorization, response, protectedReply?.nonce)
                if (compareWords) prompt = boxes.adminWordPrompt(persona, session)
                status
            } }, enabled = !busy && (!compareWords || protectedReply != null)) { Text(if (compareWords) "Check their reply" else "Durably accept response") }
            prompt?.takeIf { it === boxes.adminWordPrompt(persona, session) }?.let { view ->
                var heard by remember(view) { mutableStateOf("") }
                Text("Compare safety words", style = MaterialTheme.typography.titleMedium)
                Text("Speak in person or on a call where you recognise their voice. Read these three words to them.")
                Text(view.say, style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(heard, { heard = it }, enabled = !busy, label = { Text("Three words you hear from them") })
                Button({ run {
                    boxes.answerAdminWords(persona, session, view, heard)
                    clearComparison()
                    if (view.reveal == null) "Words confirmed. You can request registration." else "Words confirmed. Waiting for the group."
                } }, enabled = !busy && heard.isNotBlank()) { Text("Check and confirm") }
                TextButton({ run {
                    boxes.answerAdminWords(persona, session, view, null)
                    clearComparison()
                    sentReply = null
                    replyText = ""
                    "Invitation stopped. Make a new join code to try again."
                } }, enabled = !busy) { Text("Words do not match. Stop invitation") }
            }
            Button({ run { boxes.exportAdminInvitationRegistrationRequest(persona, session, authorization, response).also { registrationRequest = it }; "Copy this minimal request privately to an independently authorized node keeper." } }, enabled = !busy) { Text("Export keeper registration request") }
            OutlinedTextField(registrationRequest, { registrationRequest = it.trim(); registrationReview = "" }, label = { Text("Private keeper request (base64)") }, maxLines = 4)
            Text("Independent keeper: import only this request. Group membership and the private invitation are unnecessary for registration.")
            Button({ run { boxes.reviewInvitationRegistrationRequest(registrationRequest).also { registrationReview = it } } }, enabled = !busy) { Text("Review keeper request") }
            if (registrationReview.isNotEmpty()) {
                SelectionContainer { Text(registrationReview) }
                Button({ run { boxes.registerInvitationRequest(persona, registrationRequest).also { registrationReceipt = it }; "Return this signed receipt privately to the MLS member." } }, enabled = !busy) { Text("Authorize this keeper registration") }
            }
            OutlinedTextField(registrationReceipt, { registrationReceipt = it.trim() }, label = { Text("Node-signed registration receipt (base64)") }, maxLines = 4)
            Button({ run { boxes.addPrivateAdminInvitationMember(persona, session, authorization, response, registrationReceipt) } }, enabled = !busy) { Text("Verify receipt and authorize admin MLS Add") }
            OutlinedTextField(removeLeaf, { removeLeaf = it.trim() }, label = { Text("Exact member device leaf to remove") })
            Button({ run { boxes.removeAdminInvitationMember(persona, session, removeLeaf) } }, enabled = !busy) { Text("Authorize admin MLS Remove") }
            Text("Existing room controls drive Welcome, required Update and messages. Delivery currently requires the same paired home for the group and each member. Trusted local restart preserves this phone’s sealed state; a lost or untrusted state requires a fresh invitation and rejoin.")
            if (message.isNotEmpty()) SelectionContainer { Text(message) }
        }
    }
    roleIntent?.let { (reviewed, member) ->
        AlertDialog(onDismissRequest = { roleIntent = null },
            title = { Text(if (member.admin) "Demote this device?" else "Promote this device?") },
            text = { SelectionContainer { Text("Persona: ${member.persona}\nDevice: ${member.device}\nExact leaf: ${member.leaf}\nReviewed admin set: ${reviewed.commitment}\nThis changes only this device's MLS role. It grants no node storage rights.") } },
            confirmButton = { TextButton({ roleIntent = null; run { boxes.changeAdminRole(persona, session, member.leaf, !member.admin, reviewed.commitment).also { roles = null } } }) { Text("Confirm device role") } },
            dismissButton = { TextButton({ roleIntent = null }) { Text("Cancel") } })
    }
    consent?.let { ask ->
        val c = ask.context
        AlertDialog(
            onDismissRequest = { boxes.answerAdminInvitationConsent(ask, false) },
            title = { Text("Sign this private invitation?") },
            text = {
                SelectionContainer {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("Profile: ${c.profile}\nPolicy: ${c.policy}\nAdmin set: ${c.adminSetCommitment}\nInvitation: ${c.invitationId}\nPersona: ${ask.persona}\nDevice: ${ask.device}\nOriginal credential: ${ask.credentialId}\nGroup: ${c.group}\nGroup home: ${c.groupHome}\nInstallation: ${c.installation}\nInviter rendezvous: ${c.inviterRendezvous}\nTarget persona: ${c.joinerPersona}\nTarget device: ${c.joinerDevice}\nTarget rendezvous: ${c.joinerRendezvous}\nTarget leaf home: ${c.leafHome}\nReturn: ${c.returnNode ?: "authenticated private OOB"}\nInvitation expires: ${c.expiresAt}\nSigning deadline: ${ask.deadline}")
                        Text("This approval applies only to this invitation.")
                    }
                }
            },
            confirmButton = { TextButton({ boxes.answerAdminInvitationConsent(ask, true) }) { Text("Sign invitation") } },
            dismissButton = { TextButton({ boxes.answerAdminInvitationConsent(ask, false) }) { Text("Refuse") } },
        )
    }
}
