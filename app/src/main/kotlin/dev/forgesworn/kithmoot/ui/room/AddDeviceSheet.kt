package dev.forgesworn.kithmoot.ui.room

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.protocol.LivePersistentContext
import dev.forgesworn.kithmoot.protocol.decodeInvitationUrl
import dev.forgesworn.kithmoot.protocol.encodeLivePersistentDescriptor
import dev.forgesworn.kithmoot.session.conferenceEndsLine
import dev.forgesworn.kithmoot.ui.RoomState
import dev.forgesworn.kithmoot.ui.qr.QrCode

/**
 * The pairing link, and the one sentence that has to land.
 *
 * A join link invites somebody. This one does not: it carries a device key and a
 * signed credential, so whoever opens it *is* the person who minted it, in that
 * room, until the credential expires. That difference is the whole risk in this
 * feature, so the warning is the first thing on the sheet, in the error colour,
 * above the link rather than under it.
 */
@Composable
fun AddDeviceSheet(
    link: String,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 32.dp),
    ) {
        Text(
            text = "Add a device",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(16.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.errorContainer)
                .padding(16.dp),
        ) {
            Icon(
                Icons.Filled.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "This link is you. Only ever send it to your own device.",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }

        Spacer(Modifier.height(20.dp))
        Text(
            text = "Open it on your other phone, tablet or laptop and it joins as another " +
                "of your devices. The room sees one of you either way.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )

        Spacer(Modifier.height(20.dp))
        Text(
            text = "Scan this on your other KithMoot device",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(12.dp))
        QrCode(
            text = link,
            contentDescription = "Device pairing QR code",
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )

        Spacer(Modifier.height(20.dp))
        Text(
            text = link,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .padding(14.dp)
                .heightIn(max = 220.dp),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface,
        )

        Spacer(Modifier.height(20.dp))
        Button(
            onClick = { copy(context, link) },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) {
            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(10.dp))
            Text("Copy link", style = MaterialTheme.typography.titleMedium)
        }

        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = { dev.forgesworn.kithmoot.ui.share(context, link) },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp),
        ) {
            Text("Send to my other device", style = MaterialTheme.typography.titleMedium)
        }

        Spacer(Modifier.height(20.dp))
        Text(
            text = "The credential in it lasts a day and works in this room only. " +
                "A device that takes it up cannot pass it on.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(24.dp))
        OutlinedButton(
            onClick = onDone,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp),
        ) {
            Text("Done", style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** A copy of the room's own link, for the people you actually mean to invite. */
@Composable
fun ShareRoomRow(joinUrl: String, modifier: Modifier = Modifier, canShare: () -> Boolean = { true }) {
    val context = LocalContext.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Button(
            onClick = { if (canShare()) copy(context, joinUrl) },
            modifier = Modifier.weight(1f).heightIn(min = 56.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) {
            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text("Copy join link", style = MaterialTheme.typography.titleSmall)
        }
        Spacer(Modifier.width(10.dp))
        OutlinedButton(
            onClick = { if (canShare()) dev.forgesworn.kithmoot.ui.share(context, joinUrl) },
            modifier = Modifier.heightIn(min = 56.dp),
        ) {
            Text("Send", style = MaterialTheme.typography.titleSmall)
        }
    }
}

/**
 * Invite people: the room's link as a large QR, for somebody across the
 * table to scan with their camera or KithMoot, with Copy and Send beneath it
 * for everybody else. Any member can show it; the link only invites, it is
 * not the room's traffic key. A conference room says when it ends, since the
 * link stops working then. [nearbyCode] is what joining over Bluetooth needs
 * as well as the link; it has no default, so no caller can forget it.
 */
@Composable
internal fun InviteSheet(
    joinUrl: String,
    nearbyCode: String?,
    endsAt: Long?,
    canRotateInvitation: Boolean,
    onRotateInvitation: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    canShare: () -> Boolean = { true },
    note: String = INVITE_NOTE_ASK,
    onMintOwnLink: (() -> Unit)? = null,
    onRecoverExposedLink: (() -> Unit)? = null,
    onScheduleWeeklyMeeting: (() -> Unit)? = null,
) {
    if (!canShare()) return
    var recovering by remember(joinUrl) { mutableStateOf(false) }
    if (recovering && onRecoverExposedLink != null) AlertDialog(
        onDismissRequest = { recovering = false },
        title = { Text("Replace this room’s shared key?") },
        text = { Text("The conversation stays in this room. Send the new invitation privately to the people you want to keep in the room and approve each device as it returns. This ends any call you have in this room. This device keeps the host key.") },
        confirmButton = { TextButton(onClick = { recovering = false; onDone(); onRecoverExposedLink() }) { Text("Replace shared key") } },
        dismissButton = { TextButton(onClick = { recovering = false }) { Text("Cancel") } },
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 32.dp),
    ) {
        Text("Invite people", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(8.dp))
        Text(
            note,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // This phone cannot answer for the link below: offer one it can.
        if (onMintOwnLink != null) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = onMintOwnLink, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Make a link from this phone") }
            Text(
                "A new link that this phone answers. Keep the room open here so it can let people in. Anyone already in the room stays.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        endsAt?.let {
            Spacer(Modifier.height(8.dp))
            Text(conferenceEndsLine(it), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        }
        Spacer(Modifier.height(16.dp))
        // White behind the code whatever the theme: scanners want the quiet
        // zone light, and a dark sheet would swallow it.
        QrCode(
            text = joinUrl,
            contentDescription = "Room invitation QR code",
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(androidx.compose.ui.graphics.Color.White)
                .padding(12.dp),
        )
        Spacer(Modifier.height(20.dp))
        ShareRoomRow(joinUrl, canShare = canShare)
        if (nearbyCode != null) NearbyCodeButtons(nearbyCode, canShare)
        if (onScheduleWeeklyMeeting != null) {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = onScheduleWeeklyMeeting, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Schedule a weekly meeting")
            }
        }
        if (canRotateInvitation) {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = onRotateInvitation, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("New link") }
            Text(
                "The old link stops admitting new people. Anyone already in the room stays.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onRecoverExposedLink != null) {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { recovering = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Recover from a shared room key")
            }
        }
        Spacer(Modifier.height(20.dp))
        OutlinedButton(onClick = onDone, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Text("Done", style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** The nearby code under the link: joining over Bluetooth needs both, and this is where the link is. */
@Composable
private fun NearbyCodeButtons(code: String, canShare: () -> Boolean) {
    val context = LocalContext.current
    Spacer(Modifier.height(20.dp))
    Text("Nearby code", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
    Text(NEARBY_CODE_NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = { if (canShare()) shareNearbyCode(context, code) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Send nearby code") }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = { if (canShare()) copy(context, code, "KithMoot nearby code") },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Copy nearby code") }
}

internal fun shareNearbyCode(context: Context, code: String) =
    dev.forgesworn.kithmoot.ui.share(context, code, chooserTitle = "Send nearby code")

private fun copy(context: Context, text: String, label: String = "KithMoot link") {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

/**
 * What somebody types to join this room over Bluetooth, beside its link, or
 * null when there is nobody to answer it. Only the phone that keeps the room
 * answers a nearby request, so only that phone hands the code out. It is made
 * from the link on screen, so replacing the link replaces the code with it.
 */
internal fun nearbyCodeFor(state: RoomState): String? {
    // A retired link leaves no URL behind, and the room stays on screen.
    if (!state.route.nearby || state.nativeHosting == null || !state.canShareInvitation) return null
    return try {
        decodeInvitationUrl(state.joinUrl)?.invitation?.takeIf { it.persistent }
            ?.let { encodeLivePersistentDescriptor(LivePersistentContext(it, state.roomId)) }
    } catch (_: IllegalArgumentException) { null }
}

internal const val NEARBY_CODE_NOTE =
    "To join over Bluetooth, they put the link into KithMoot, tap Join nearby with Bluetooth and enter this code."

/** A room this phone keeps on Bluetooth alone: the link does nothing by itself. */
internal const val INVITE_NOTE_NEARBY_ONLY =
    "People need this link and the nearby code below. You let them in, so keep this room on screen while they join."

/** A room this phone keeps on Bluetooth and the Internet: the link is enough, and the code is for Bluetooth. */
internal const val INVITE_NOTE_KEEPER =
    "Anyone who scans this or is forwarded the link can ask to join, and you let them in. " +
        "Keep the room open here so this phone can answer them."

/** A room somebody else keeps, opened here on Bluetooth alone: this phone has no code to give. */
internal const val INVITE_NOTE_NEARBY_MEMBER =
    "Over Bluetooth this link isn't enough. People also need the nearby code, from the phone that keeps this room."

/** On this phone the room is Bluetooth only, and another phone keeps it. */
internal fun nearbyMemberOnly(state: RoomState): Boolean =
    state.nativeHosting == null && state.route.nearby && !state.route.internet

/** The sheet's words for the room on screen. A room this phone keeps always asks, whatever kind of link it has. */
internal fun inviteSheetNote(state: RoomState): String = when {
    nearbyMemberOnly(state) -> INVITE_NOTE_NEARBY_MEMBER
    state.nativeHosting == null -> state.inviteNote
    state.route.internet -> INVITE_NOTE_KEEPER
    else -> INVITE_NOTE_NEARBY_ONLY
}

/** Who answers the room's link from this phone, for the privacy dial: the same facts as [inviteNote]. */
internal fun linkDoor(legacy: Boolean, persistent: Boolean, status: dev.forgesworn.kithmoot.storage.AdmissionStatus,
                      knocks: Boolean = false): dev.forgesworn.kithmoot.ui.settings.RoomDoor = when {
    legacy -> dev.forgesworn.kithmoot.ui.settings.RoomDoor.LEGACY
    // A link that knocks (version 8): only the device that made the room answers it.
    knocks -> dev.forgesworn.kithmoot.ui.settings.RoomDoor.OWNER
    persistent -> dev.forgesworn.kithmoot.ui.settings.RoomDoor.WALK_IN
    status is dev.forgesworn.kithmoot.storage.AdmissionStatus.Unavailable -> dev.forgesworn.kithmoot.ui.settings.RoomDoor.OTHERS
    status is dev.forgesworn.kithmoot.storage.AdmissionStatus.Native -> dev.forgesworn.kithmoot.ui.settings.RoomDoor.NATIVE
    else -> dev.forgesworn.kithmoot.ui.settings.RoomDoor.THIS_DEVICE
}

/** A link that admits anyone who opens it, with nobody needing to be online. */
internal const val INVITE_NOTE_WALK_IN =
    "Anyone who scans this or is forwarded the link can walk in. It is an invitation, not the room's traffic key."

/** A link whose arrivals ask, and this phone answers them while the room is open here. */
internal const val INVITE_NOTE_ASK =
    "Anyone who scans this or is forwarded the link can ask to join, and this phone lets them in. " +
        "Keep the room open here so it can answer them. It is an invitation, not the room's traffic key."

/**
 * What the invite sheet tells the person about the link, from whether it
 * admits by itself ([persistent]) and whether this phone can answer for it
 * ([status]). It used to say "can walk in" for every link, and a Mac asking
 * with one this phone could no longer answer for waited for ever.
 */
internal fun inviteNote(status: dev.forgesworn.kithmoot.storage.AdmissionStatus, persistent: Boolean, canMintOwn: Boolean = false): String = when {
    persistent -> INVITE_NOTE_WALK_IN
    status is dev.forgesworn.kithmoot.storage.AdmissionStatus.Unavailable ->
        "Anyone who opens this link can ask to join, but this phone can no longer let them in with it" +
            (when {
                status.reason.startsWith("delegation") -> ": the permission it was given by the device that made the link has run out."
                status.reason == "no invitation key on this device" -> ": it was made on another device."
                else -> "."
            }) + (if (canMintOwn) " Make a link from this phone below and share that one instead." else " Only the device that made it can answer, with the room open there.")
    else -> INVITE_NOTE_ASK
}
