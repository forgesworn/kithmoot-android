package dev.forgesworn.kithmoot.session

/** No relay is known to have kept the room's new key. It may still be held by one: try again with the same session. */
class RekeyUnconfirmedException(cause: Throwable? = null) : IllegalStateException("No relay confirmed the room's new key", cause)
