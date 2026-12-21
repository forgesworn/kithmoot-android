package dev.forgesworn.kithmoot.relay

import dev.forgesworn.kithmoot.storage.RoomStorage

/** Device-wide policy. The relay and its grant are kept outside account and route exports. */
class LinkDeviceAccess(private val storage: RoomStorage) {
    @Synchronized fun install(relay: String, code: String) {
        validateRelay(relay)
        require(code.matches(Regex("[a-f0-9]{64}")))
        val address = relay.encodeToByteArray()
        val record = ByteArray(PREFIX + address.size)
        try {
            record[0] = 1
            repeat(32) { index ->
                record[1 + index] = ((code[index * 2].digitToInt(16) shl 4) or code[index * 2 + 1].digitToInt(16)).toByte()
            }
            address.copyInto(record, PREFIX)
            storage.write(record)
        } finally { record.fill(0) }
    }

    @Synchronized fun remove() = storage.reset()

    /** Absence alone permits ordinary routing. An unreadable record must stop startup. */
    internal fun <T> start(ordinary: () -> T, admitted: (String, ByteArray) -> T): T {
        val record = synchronized(this) { storage.read() } ?: return ordinary()
        try {
            require(record.size in (PREFIX + 1)..(PREFIX + 2048) && record[0] == 1.toByte())
            val relay = record.decodeToString(PREFIX, record.size, throwOnInvalidSequence = true)
            validateRelay(relay)
            val key = record.copyOfRange(1, PREFIX)
            try { return admitted(relay, key) } finally { key.fill(0) }
        } finally { record.fill(0) }
    }

    fun relay(): String? = start<String?>({ null }) { relay, _ -> relay }

    private fun validateRelay(value: String) {
        require(value.length <= 2048 && value.matches(ADDRESS))
        val parts = value.removePrefix("wss://").split('/')
        require(parts.first().length <= 253 && parts.first().split('.').all {
            it.length in 1..63 && !it.startsWith('-') && !it.endsWith('-')
        } && parts.first().last().isLetter())
        require(parts.drop(1).none { it == ".." || it == "." })
    }

    private companion object {
        const val PREFIX = 33
        val ADDRESS = Regex("wss://[a-z0-9.-]+/[a-zA-Z0-9._~/-]*")
    }
}
