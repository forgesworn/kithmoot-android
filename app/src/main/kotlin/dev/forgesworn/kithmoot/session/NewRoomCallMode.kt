package dev.forgesworn.kithmoot.session

enum class NewRoomCallMode {
    OPEN, MODERATED, LIVE_AUDIO;

    val moderated: Boolean get() = this != OPEN
}
