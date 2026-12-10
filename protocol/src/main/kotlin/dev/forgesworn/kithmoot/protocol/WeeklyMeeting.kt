package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.add
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** The signed weekly invitation format shared with KithMoot Web and Desktop. */
object WeeklyMeeting {
    private val fragmentPattern = Regex("[A-Za-z0-9_-]{1,16384}")
    private val firstPattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}")
    private val zonePattern = Regex("[A-Za-z][A-Za-z0-9_+/\\-]{0,79}")
    private val signaturePattern = Regex("[0-9a-f]{128}")
    private const val PATH = "/n/weekly.html"

    class Schedule(val title: String, val first: String, val zone: String, val minutes: Int) {
        internal val hostZone: ZoneId
        internal val firstLocal: LocalDateTime

        init {
            require(title.isNotEmpty() && DisplayName.sanitise(title) == title) { "Enter a short meeting name." }
            require(firstPattern.matches(first)) { "Choose a start date and time." }
            firstLocal = try { LocalDateTime.parse(first) }
                catch (_: java.time.DateTimeException) { throw IllegalArgumentException("Choose a start date and time.") }
            require(zonePattern.matches(zone) && zone in ZoneId.getAvailableZoneIds()) { "Choose a time zone." }
            hostZone = ZoneId.of(zone)
            require(startAt(firstLocal) != null) {
                "That local time is skipped when the clocks change. Choose another time."
            }
            require(minutes in 1..1440) { "Choose a duration between 1 minute and 24 hours." }
        }

        // The first offset is the earlier instant in a repeated hour.
        private fun startAt(local: LocalDateTime): Instant? =
            hostZone.rules.getValidOffsets(local).firstOrNull()?.let(local::toInstant)

        fun upcoming(now: Instant): Instant {
            val today = now.atZone(hostZone).toLocalDate()
            val days = ChronoUnit.DAYS.between(firstLocal.toLocalDate(), today)
            var local = firstLocal.plusWeeks((days / 7 - 1).coerceAtLeast(0))
            while (true) {
                val start = startAt(local)
                if (start != null && start.plusSeconds(minutes * 60L).isAfter(now)) return start
                local = local.plusWeeks(1)
            }
        }
    }

    // Avoid putting the invitation capability into an exception message or default toString.
    class Invitation internal constructor(val schedule: Schedule, val roomLink: String, val weeklyLink: String)

    fun isWeeklyLink(link: String): Boolean = runCatching {
        val uri = URI(link)
        uri.scheme.equals("https", ignoreCase = true) && uri.rawPath == PATH
    }.getOrDefault(false)

    fun authorise(roomLink: String, now: Long): String {
        NodeRooms.parseLink(roomLink, now)?.let {
            require(it.endsAt == null) { "Weekly meetings need a standing room." }
            return it.authority
        }
        val room = decodeInvitationUrl(roomLink)
        require(room != null && room.policy?.members.isNullOrEmpty()) { "Use a group invitation to schedule a meeting." }
        return room.invitation.roomAuthority
    }

    fun create(roomLink: String, schedule: Schedule, authority: ByteArray, now: Long): Invitation {
        val room = URI(roomLink)
        require(room.rawPath in setOf("/j", "/j/", "/j/index.html")) { "Use a KithMoot room invitation." }
        val origin = origin(room)
        val fragment = room.rawFragment.orEmpty()
        require(fragmentPattern.matches(fragment)) { "Use a KithMoot room invitation." }
        val canonicalRoom = "$origin/j/#$fragment"
        require(Schnorr.publicKeyHex(authority) == authorise(canonicalRoom, now)) { "Only the room host can schedule a meeting." }
        val sig = Schnorr.sign(digest(schedule, fragment), authority).toHex()
        val payload = listOf("title" to schedule.title, "first" to schedule.first, "zone" to schedule.zone,
            "minutes" to schedule.minutes.toString(), "invite" to fragment, "sig" to sig)
            .joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, Charsets.UTF_8.name())}" }
        return Invitation(schedule, canonicalRoom, "$origin$PATH#$payload")
    }

    fun read(link: String, now: Long): Invitation? = runCatching {
        val uri = URI(link)
        require(uri.rawPath == PATH)
        val origin = origin(uri)
        val raw = uri.rawFragment.orEmpty()
        require(raw.length in 1..19_999)
        val fields = mutableMapOf<String, String>()
        fun decode(value: String) = URLDecoder.decode(value, Charsets.UTF_8.name())
        for (entry in raw.split('&')) {
            fields.putIfAbsent(decode(entry.substringBefore('=')), decode(entry.substringAfter('=', "")))
        }
        val fragment = fields.getValue("invite")
        require(fragmentPattern.matches(fragment))
        val schedule = Schedule(fields.getValue("title"), fields.getValue("first"), fields.getValue("zone"),
            requireNotNull(fields.getValue("minutes").toIntOrNull()))
        val room = "$origin/j/#$fragment"
        val sig = fields.getValue("sig")
        require(signaturePattern.matches(sig) &&
            Schnorr.verify(sig.hexToBytes(), digest(schedule, fragment), authorise(room, now).hexToBytes()))
        Invitation(schedule, room, "$origin$PATH#$raw")
    }.getOrNull()

    private fun origin(uri: URI): String {
        require(uri.scheme.equals("https", ignoreCase = true) && uri.host != null && uri.rawUserInfo == null &&
            (uri.port == -1 || uri.port in 1..65535)) { "Use a secure KithMoot site." }
        return URI("https", null, uri.host, uri.port, null, null, null).toASCIIString()
    }

    private fun digest(schedule: Schedule, fragment: String): ByteArray = Digests.sha256(buildJsonArray {
        add("kithmoot/weekly-meeting/v1")
        add(fragment)
        add(schedule.title)
        add(schedule.first)
        add(schedule.zone)
        add(schedule.minutes)
    }.toString().encodeToByteArray())
}
