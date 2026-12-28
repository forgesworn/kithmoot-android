package dev.forgesworn.kithmoot.epoch

import dev.forgesworn.kithmoot.relay.RoomRoute
import java.util.Collections

/** Public observation only. It confers no signing or command authority. */
data class NativeHostingBinding(
    val room: String, val authority: String, val participant: String,
    val device: String, val route: RoomRoute, val relays: List<String>, val pin: String,
)

enum class NativeHostingStatus { STARTING, READY, RECOVERING, SUSPENDED, FAILED, CLOSED }
enum class NativeHostingLifecycle { ACTIVE, RETIRED, CLOSED }

/** Last observed source metadata, with current foreground ownership separate.
 * Contains no signer, invitation bearer, epoch secret or signed-event body. */
data class NativeHostingState(
    val binding: NativeHostingBinding,
    val status: NativeHostingStatus,
    val lifecycle: NativeHostingLifecycle? = null,
    val epoch: Int? = null,
    val revision: Long? = null,
    /** Non-secret controller observation identity; never persisted authority. */
    val ownerGeneration: Long? = null,
    val approved: List<String> = emptyList(),
    val removed: List<String> = emptyList(),
    val pendingOriginals: List<String> = emptyList(),
    val retirementOriginals: List<String> = emptyList(),
    val missingRetirementSlots: Int = 0,
    val invitationGeneration: Int? = null,
    val replacementGeneration: Int? = null,
    /** Retired invitations the relays have not been told about yet. Their links may still work. */
    val noticesOwedToRelays: Int = 0,
) {
    val canRetry: Boolean get() = status == NativeHostingStatus.RECOVERING &&
        lifecycle in setOf(NativeHostingLifecycle.ACTIVE, NativeHostingLifecycle.RETIRED) &&
        epoch != null && revision != null && ownerGeneration != null && pendingOriginals.isNotEmpty()
    val canChangeMembers: Boolean get() = status == NativeHostingStatus.READY &&
        lifecycle in setOf(NativeHostingLifecycle.ACTIVE, NativeHostingLifecycle.RETIRED) &&
        epoch != null && revision != null && ownerGeneration != null && pendingOriginals.isEmpty() && replacementGeneration == null
    val canShareInvitation: Boolean get() = canChangeMembers && lifecycle == NativeHostingLifecycle.ACTIVE
    val canRetireInvitation: Boolean get() = canShareInvitation
    val canReplaceInvitation: Boolean get() = canChangeMembers && invitationGeneration != null && missingRetirementSlots == 0
    /** False while the relays have yet to be told that an invitation is retired. */
    val oldLinksStopped: Boolean get() = !binding.route.internet || pendingOriginals.isEmpty() && noticesOwedToRelays == 0
    val canResendRetirement: Boolean get() = canChangeMembers &&
        retirementOriginals.isNotEmpty()
    fun paused() = copy(status = if (status == NativeHostingStatus.FAILED) status else NativeHostingStatus.SUSPENDED)

    companion object {
        internal fun starting(binding: NativeKeeperBinding, ownerGeneration: Long? = null) = NativeHostingState(
            NativeHostingBinding(binding.room, binding.authority, binding.participant, binding.device,
                binding.route, frozen(binding.relays), binding.pin), NativeHostingStatus.STARTING,
            ownerGeneration = ownerGeneration,
        )
        internal fun frozen(values: List<String>): List<String> = Collections.unmodifiableList(ArrayList(values))
    }
}
