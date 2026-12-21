package dev.forgesworn.kithmoot.protocol

import java.text.Normalizer
import java.util.Locale

/**
 * Local lookalike and changed-key contact matcher.
 *
 * Pure JVM implementation mirroring `src/lookalike.ts` in the reference client
 * and verified against `identity-lookalike-v1.json`. Uses only authorised
 * local contacts and checks, performs zero network requests, and never grants
 * access, merges identities or labels anyone an impostor.
 */
enum class ContactSource(val wire: String, val rank: Int) {
    VERIFIED("verified", 4),
    SIGNET("signet", 3),
    CARD("card", 2),
    FOLLOW("follow", 1);

    companion object {
        fun fromWire(value: String): ContactSource =
            entries.firstOrNull { it.wire == value } ?: throw IllegalArgumentException("Unknown contact source: $value")
    }
}

enum class LookalikeStatus(val wire: String) {
    NONE("none"),
    KNOWN("known"),
    KNOWN_RENAMED("known-renamed"),
    WARNING("warning");

    companion object {
        fun fromWire(value: String): LookalikeStatus =
            entries.firstOrNull { it.wire == value } ?: throw IllegalArgumentException("Unknown lookalike status: $value")
    }
}

enum class LookalikeField(val wire: String) {
    NAME("name"),
    NIP05("nip05"),
}

enum class LookalikeReason(val wire: String, val rank: Int) {
    INVISIBLE_MARKS("invisible-marks", 6),
    EXACT_NAME("exact-name", 5),
    EXACT_NIP05("exact-nip05", 5),
    CONFUSABLE_CHARACTERS("confusable-characters", 4),
    CONFUSABLE_NIP05("confusable-nip05", 4),
    SIMILAR_SPELLING("similar-spelling", 3),
    SIMILAR_NIP05("similar-nip05", 3);

    companion object {
        fun fromWire(value: String): LookalikeReason =
            entries.firstOrNull { it.wire == value } ?: throw IllegalArgumentException("Unknown lookalike reason: $value")
    }
}

data class KnownIdentityContact(
    val pubkey: String,
    val name: String? = null,
    val nip05: String? = null,
    val source: ContactSource,
    val checked: Boolean = false,
    val checkedAt: Long? = null,
)

data class LookalikeCandidate(
    val pubkey: String? = null,
    val name: String? = null,
    val nip05: String? = null,
)

data class LookalikeMatch(
    val contactPubkey: String,
    val contactName: String? = null,
    val contactNip05: String? = null,
    val contactSource: ContactSource,
    val contactChecked: Boolean,
    val contactCheckedAt: Long? = null,
    val field: LookalikeField,
    val reason: LookalikeReason,
    val changedCheckedKey: Boolean,
    val difference: String,
)

data class NormalisedIdentityLabel(
    val raw: String,
    val stripped: String,
    val folded: String,
    val skeleton: String,
    val compactSkeleton: String,
    val hasInvisibleOrBidi: Boolean,
    val invisibleCodePoints: List<String>,
)

data class KnownContactSummary(
    val pubkey: String,
    val name: String? = null,
    val nip05: String? = null,
    val source: ContactSource,
    val checked: Boolean,
    val checkedAt: Long? = null,
)

data class LookalikeAssessment(
    val status: LookalikeStatus,
    val knownContact: KnownContactSummary? = null,
    val previousName: String? = null,
    val matches: List<LookalikeMatch> = emptyList(),
    val summary: String? = null,
    val verifyHint: String? = null,
)

object IdentityLookalike {
    private val HEX64 = Regex("^[0-9a-f]{64}$")
    private val MULTI_SPACE = Regex(" +")
    private val SEPARATOR_PATTERN = Regex("[\\s._-]+")

    private val CONFUSABLE_MAP: Map<Int, String> = mapOf(
        // Digits & ASCII visual homoglyphs
        '0'.code to "o",
        '1'.code to "l",
        '|'.code to "l",
        // Cyrillic lowercase
        0x0430 to "a",
        0x0432 to "b",
        0x0433 to "r",
        0x0435 to "e",
        0x0454 to "e",
        0x043A to "k",
        0x043C to "m",
        0x043D to "h",
        0x043E to "o",
        0x043F to "n",
        0x0440 to "p",
        0x0441 to "c",
        0x0442 to "t",
        0x0443 to "y",
        0x0445 to "x",
        0x0455 to "s",
        0x0456 to "i",
        0x0458 to "j",
        0x0475 to "v",
        0x04BB to "h",
        0x04CF to "l",
        0x0501 to "d",
        0x051B to "q",
        0x051D to "w",
        // Greek lowercase
        0x03B1 to "a",
        0x03B2 to "b",
        0x03B5 to "e",
        0x03B6 to "z",
        0x03B7 to "n",
        0x03B9 to "i",
        0x03BA to "k",
        0x03BC to "u",
        0x03BD to "v",
        0x03BF to "o",
        0x03C1 to "p",
        0x03C2 to "c",
        0x03C4 to "t",
        0x03C5 to "u",
        0x03C7 to "x",
        0x03F2 to "c",
        // Latin extended, IPA & small capitals
        0x00DF to "ss",
        0x00E6 to "ae",
        0x00F0 to "d",
        0x00F8 to "o",
        0x0111 to "d",
        0x0131 to "i",
        0x0142 to "l",
        0x0153 to "oe",
        0x017F to "s",
        0x0192 to "f",
        0x0237 to "j",
        0x0261 to "g",
        0x026A to "i",
        0x0280 to "r",
        0x028F to "y",
        0x1D00 to "a",
        0x1D04 to "c",
        0x1D05 to "d",
        0x1D07 to "e",
        0x1D0A to "j",
        0x1D0B to "k",
        0x1D0D to "m",
        0x1D0F to "o",
        0x1D18 to "p",
        0x1D1B to "t",
        0x1D1C to "u",
        0x1D20 to "v",
        0x1D21 to "w",
        0x1D22 to "z",
        0x2113 to "l",
        // Punctuation lookalikes
        0x2010 to "-",
        0x2011 to "-",
        0x2012 to "-",
        0x2013 to "-",
        0x2014 to "-",
        0x2015 to "-",
        0x2212 to "-",
        0x2018 to "'",
        0x2019 to "'",
        0x201C to "\"",
        0x201D to "\"",
    )

    private fun isInvisibleOrBidi(cp: Int): Boolean = when {
        cp <= 0x0008 || cp == 0x000B || cp == 0x000C || cp in 0x000E..0x001F -> true
        cp in 0x007F..0x009F -> true
        cp == 0x00AD || cp == 0x034F || cp == 0x061C || cp == 0x115F || cp == 0x1160 -> true
        cp == 0x17B4 || cp == 0x17B5 || cp == 0x180E || cp == 0xFEFF || cp == 0xFFA0 -> true
        cp in 0x200B..0x200F -> true
        cp in 0x202A..0x202E -> true
        cp in 0x2060..0x206F -> true
        cp in 0xFE00..0xFE0F -> true
        cp in 0xE0000..0xE007F -> true
        cp in 0xE0100..0xE01EF -> true
        else -> false
    }

    private fun isWhitespaceCp(cp: Int): Boolean = when (cp) {
        0x0009, 0x000A, 0x000D, 0x0020, 0x00A0, 0x1680,
        0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
        else -> cp in 0x2000..0x200A
    }

    private fun isCombiningMark(cp: Int): Boolean =
        cp in 0x0300..0x036F ||
            cp in 0x1AB0..0x1AFF ||
            cp in 0x1DC0..0x1DFF ||
            cp in 0x20D0..0x20FF ||
            cp in 0xFE20..0xFE2F

    private fun formatCodePoint(cp: Int): String = "U+" + cp.toString(16).uppercase(Locale.ROOT).padStart(4, '0')

    private fun codePointsOf(s: String): List<Int> {
        val out = ArrayList<Int>(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            out.add(cp)
            i += Character.charCount(cp)
        }
        return out
    }

    private fun stripCombining(value: String): String {
        val nfd = Normalizer.normalize(value, Normalizer.Form.NFD)
        val out = StringBuilder(nfd.length)
        var i = 0
        while (i < nfd.length) {
            val cp = nfd.codePointAt(i)
            if (!isCombiningMark(cp)) out.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return out.toString()
    }

    private fun collapseSpaces(value: String): String = MULTI_SPACE.replace(value, " ").trim()

    private fun foldMidWordCapitalI(nfkc: String): String = nfkc.split(' ').joinToString(" ") { token ->
        val cps = codePointsOf(token)
        val hasLower = cps.any { Character.getType(it) == Character.LOWERCASE_LETTER.toInt() }
        if (!hasLower) token
        else buildString(token.length) {
            for ((idx, cp) in cps.withIndex()) {
                if (idx > 0 && cp == 'I'.code) append('l') else appendCodePoint(cp)
            }
        }
    }

    fun normaliseLabel(raw: String): NormalisedIdentityLabel {
        val invisibleSeen = LinkedHashSet<String>()
        val cleaned = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            i += Character.charCount(cp)
            if (isInvisibleOrBidi(cp)) {
                invisibleSeen.add(formatCodePoint(cp))
                continue
            }
            if (isWhitespaceCp(cp)) cleaned.append(' ') else cleaned.appendCodePoint(cp)
        }
        val stripped = collapseSpaces(cleaned.toString())
        val nfkc = Normalizer.normalize(stripped, Normalizer.Form.NFKC)
        val folded = collapseSpaces(stripCombining(nfkc.lowercase(Locale.ROOT)))

        val midIFolded = foldMidWordCapitalI(nfkc)
        val baseForSkeleton = stripCombining(midIFolded.lowercase(Locale.ROOT))
        val mapped = StringBuilder(baseForSkeleton.length)
        var j = 0
        while (j < baseForSkeleton.length) {
            val cp = baseForSkeleton.codePointAt(j)
            j += Character.charCount(cp)
            val rep = CONFUSABLE_MAP[cp]
            if (rep != null) mapped.append(rep) else mapped.appendCodePoint(cp)
        }
        val skeleton = collapseSpaces(mapped.toString().replace("rn", "m").replace("vv", "w"))
        val compactSkeleton = SEPARATOR_PATTERN.replace(skeleton, "")

        return NormalisedIdentityLabel(
            raw = raw,
            stripped = stripped,
            folded = folded,
            skeleton = skeleton,
            compactSkeleton = compactSkeleton,
            hasInvisibleOrBidi = invisibleSeen.isNotEmpty(),
            invisibleCodePoints = invisibleSeen.toList(),
        )
    }

    fun damerauLevenshtein(a: String, b: String): Int {
        val s = codePointsOf(a)
        val t = codePointsOf(b)
        val m = s.size
        val n = t.size
        if (m == 0) return n
        if (n == 0) return m
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in 0..m) dp[i][0] = i
        for (j in 0..n) dp[0][j] = j
        for (i in 1..m) {
            for (j in 1..n) {
                val cost = if (s[i - 1] == t[j - 1]) 0 else 1
                var best = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && s[i - 1] == t[j - 2] && s[i - 2] == t[j - 1]) {
                    best = minOf(best, dp[i - 2][j - 2] + 1)
                }
                dp[i][j] = best
            }
        }
        return dp[m][n]
    }

    private fun isSmallSpellingDifference(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty() || a == b) return false
        val minLen = minOf(a.length, b.length)
        val maxLen = maxOf(a.length, b.length)
        if (minLen < 3) return false
        val dist = damerauLevenshtein(a, b)
        if (minLen >= 8) return dist <= 2
        if (minLen >= 4) return dist == 1
        return maxLen == 4 && dist == 1 && (a.startsWith(b) || b.startsWith(a))
    }

    private fun leadingLowerLVsCapitalI(candStripped: String, knownStripped: String): Boolean {
        val candTokens = candStripped.split(' ')
        val knownTokens = knownStripped.split(' ')
        if (candTokens.size != knownTokens.size) return false
        var swappedAny = false
        val normCand = ArrayList<String>(candTokens.size)
        val normKnown = ArrayList<String>(knownTokens.size)
        for (idx in candTokens.indices) {
            val ct = candTokens[idx]
            val kt = knownTokens[idx]
            val cFirst = ct.firstOrNull()
            val kFirst = kt.firstOrNull()
            if ((cFirst == 'l' && kFirst == 'I') || (cFirst == 'I' && kFirst == 'l')) {
                swappedAny = true
                normCand.add("l" + ct.substring(1))
                normKnown.add("l" + kt.substring(1))
            } else {
                normCand.add(ct)
                normKnown.add(kt)
            }
        }
        if (!swappedAny) return false
        return normaliseLabel(normCand.joinToString(" ")).skeleton == normaliseLabel(normKnown.joinToString(" ")).skeleton
    }

    private fun scriptName(cp: Int): String = when {
        cp in 0x0400..0x052F -> "Cyrillic"
        cp in 0x0370..0x03FF -> "Greek"
        cp in 0xFF00..0xFFEF -> "fullwidth"
        cp in 0x0030..0x0039 -> "digit"
        cp <= 0x007F -> "Latin"
        else -> "Unicode"
    }

    private fun describeConfusableDifference(candRaw: String, knownRaw: String): String {
        val candCps = codePointsOf(candRaw)
        val knownCps = codePointsOf(knownRaw)
        val details = mutableListOf<String>()
        val limit = minOf(candCps.size, knownCps.size)
        for (idx in 0 until limit) {
            if (details.size >= 3) break
            val cCp = candCps[idx]
            val kCp = knownCps[idx]
            if (cCp == kCp) continue
            val cStr = String(Character.toChars(cCp))
            val kStr = String(Character.toChars(kCp))
            if (cStr.lowercase(Locale.ROOT) == kStr.lowercase(Locale.ROOT) &&
                !(cStr == "I" && kStr == "l") && !(cStr == "l" && kStr == "I")
            ) continue
            details.add("${scriptName(cCp)} \u201c$cStr\u201d (${formatCodePoint(cCp)}) instead of ${scriptName(kCp)} \u201c$kStr\u201d (${formatCodePoint(kCp)})")
        }
        if (details.isNotEmpty()) return details.joinToString(", ")
        if (candRaw.lowercase(Locale.ROOT).contains("rn") && !knownRaw.lowercase(Locale.ROOT).contains("rn")) {
            return "uses \u201crn\u201d which can resemble \u201cm\u201d"
        }
        if (candRaw.lowercase(Locale.ROOT).contains("vv") && !knownRaw.lowercase(Locale.ROOT).contains("vv")) {
            return "uses \u201cvv\u201d which can resemble \u201cw\u201d"
        }
        return "\u201c$candRaw\u201d visually resembles \u201c$knownRaw\u201d"
    }

    private data class ParsedNip05(
        val local: NormalisedIdentityLabel,
        val domain: NormalisedIdentityLabel,
        val strippedFull: String,
        val hasInvisibleOrBidi: Boolean,
        val invisibleCodePoints: List<String>,
    )

    private fun parseNip05(raw: String?): ParsedNip05? {
        if (raw.isNullOrBlank()) return null
        val whole = normaliseLabel(raw)
        val at = whole.stripped.lastIndexOf('@')
        if (at <= 0 || at == whole.stripped.length - 1) return null
        val localRaw = whole.stripped.substring(0, at).trim()
        val domainRaw = whole.stripped.substring(at + 1).trim()
        if (localRaw.isEmpty() || domainRaw.isEmpty() || !domainRaw.contains('.')) return null
        return ParsedNip05(
            local = normaliseLabel(localRaw),
            domain = normaliseLabel(domainRaw),
            strippedFull = "$localRaw@$domainRaw",
            hasInvisibleOrBidi = whole.hasInvisibleOrBidi,
            invisibleCodePoints = whole.invisibleCodePoints,
        )
    }

    private class GroupedContact(
        val pubkey: String,
        var primaryName: String?,
        var primaryNip05: String?,
        var source: ContactSource,
        var checked: Boolean,
        var checkedAt: Long?,
        val names: MutableList<String>,
        val nip05s: MutableList<String>,
    )

    private fun groupAuthorisedContacts(contacts: List<KnownIdentityContact>): List<GroupedContact> {
        val byKey = LinkedHashMap<String, GroupedContact>()
        for (row in contacts) {
            val key = row.pubkey.lowercase(Locale.ROOT)
            if (!HEX64.matches(key)) continue
            val cleanName = row.name?.let { normaliseLabel(it).stripped }?.takeIf { it.isNotEmpty() }
            val cleanNip05 = row.nip05?.let { normaliseLabel(it).stripped }?.takeIf { it.isNotEmpty() }
            val existing = byKey[key]
            if (existing == null) {
                byKey[key] = GroupedContact(
                    pubkey = key,
                    primaryName = cleanName,
                    primaryNip05 = cleanNip05,
                    source = row.source,
                    checked = row.checked,
                    checkedAt = row.checkedAt,
                    names = if (cleanName != null) mutableListOf(cleanName) else mutableListOf(),
                    nip05s = if (cleanNip05 != null) mutableListOf(cleanNip05) else mutableListOf(),
                )
                continue
            }
            val betterSource = row.source.rank > existing.source.rank ||
                (row.source.rank == existing.source.rank && (row.checkedAt ?: -1L) > (existing.checkedAt ?: -1L))
            if (betterSource) {
                existing.source = row.source
                if (cleanName != null) existing.primaryName = cleanName
                if (cleanNip05 != null) existing.primaryNip05 = cleanNip05
            } else {
                if (existing.primaryName == null && cleanName != null) existing.primaryName = cleanName
                if (existing.primaryNip05 == null && cleanNip05 != null) existing.primaryNip05 = cleanNip05
            }
            if (row.checked) {
                existing.checked = true
                if (row.checkedAt != null && (existing.checkedAt == null || row.checkedAt > existing.checkedAt!!)) {
                    existing.checkedAt = row.checkedAt
                }
            }
            if (cleanName != null && cleanName !in existing.names) existing.names.add(cleanName)
            if (cleanNip05 != null && cleanNip05 !in existing.nip05s) existing.nip05s.add(cleanNip05)
        }
        return byKey.values.toList()
    }

    private fun keySuffix(hasProvedKey: Boolean): String =
        if (hasProvedKey) "with a different key" else "with no verified account key"

    private fun compareNamePair(
        cand: NormalisedIdentityLabel,
        knownRaw: String,
        hasProvedKey: Boolean,
    ): Pair<LookalikeReason, String>? {
        val known = normaliseLabel(knownRaw)
        if (cand.stripped.isEmpty() || known.stripped.isEmpty()) return null

        if (cand.folded == known.folded) {
            if (cand.hasInvisibleOrBidi) {
                return LookalikeReason.INVISIBLE_MARKS to
                    "Contains hidden or direction-control characters (${cand.invisibleCodePoints.joinToString(", ")}); visible text reads \u201c${cand.stripped}\u201d, matching \u201c${known.stripped}\u201d ${keySuffix(hasProvedKey)}."
            }
            if (cand.stripped.lowercase(Locale.ROOT) != known.stripped.lowercase(Locale.ROOT)) {
                return LookalikeReason.CONFUSABLE_CHARACTERS to
                    "Uses lookalike characters (${describeConfusableDifference(cand.stripped, known.stripped)}) resembling \u201c${known.stripped}\u201d ${keySuffix(hasProvedKey)}."
            }
            return LookalikeReason.EXACT_NAME to
                "Uses the same name as \u201c${known.stripped}\u201d ${keySuffix(hasProvedKey)}."
        }

        val skeletonEqual = cand.skeleton == known.skeleton ||
            (cand.compactSkeleton.length >= 4 && cand.compactSkeleton == known.compactSkeleton) ||
            leadingLowerLVsCapitalI(cand.stripped, known.stripped)

        if (skeletonEqual) {
            if (cand.hasInvisibleOrBidi) {
                return LookalikeReason.INVISIBLE_MARKS to
                    "Contains hidden or direction-control characters (${cand.invisibleCodePoints.joinToString(", ")}) and resembles \u201c${known.stripped}\u201d ${keySuffix(hasProvedKey)}."
            }
            return LookalikeReason.CONFUSABLE_CHARACTERS to
                "Uses lookalike characters (${describeConfusableDifference(cand.stripped, known.stripped)}) resembling \u201c${known.stripped}\u201d ${keySuffix(hasProvedKey)}."
        }

        if (isSmallSpellingDifference(cand.skeleton, known.skeleton)) {
            if (cand.hasInvisibleOrBidi) {
                return LookalikeReason.INVISIBLE_MARKS to
                    "Contains hidden or direction-control characters (${cand.invisibleCodePoints.joinToString(", ")}) and is spelled similarly to \u201c${known.stripped}\u201d ${keySuffix(hasProvedKey)}."
            }
            return LookalikeReason.SIMILAR_SPELLING to
                "Spelled similarly to \u201c${known.stripped}\u201d (\u201c${cand.stripped}\u201d vs \u201c${known.stripped}\u201d) ${keySuffix(hasProvedKey)}."
        }

        return null
    }

    private fun compareNip05Pair(
        cand: ParsedNip05,
        knownRaw: String,
        hasProvedKey: Boolean,
    ): Pair<LookalikeReason, String>? {
        val known = parseNip05(knownRaw) ?: return null

        if (cand.local.folded == known.local.folded && cand.domain.folded == known.domain.folded) {
            if (cand.hasInvisibleOrBidi) {
                return LookalikeReason.INVISIBLE_MARKS to
                    "Nostr address contains hidden or direction-control characters (${cand.invisibleCodePoints.joinToString(", ")}) and matches ${known.strippedFull} ${keySuffix(hasProvedKey)}."
            }
            if (cand.strippedFull.lowercase(Locale.ROOT) != known.strippedFull.lowercase(Locale.ROOT)) {
                return LookalikeReason.CONFUSABLE_NIP05 to
                    "Nostr address \u201c${cand.strippedFull}\u201d uses lookalike characters (${describeConfusableDifference(cand.strippedFull, known.strippedFull)}) resembling ${known.strippedFull} ${keySuffix(hasProvedKey)}."
            }
            return LookalikeReason.EXACT_NIP05 to
                "Uses the same Nostr address (${known.strippedFull}) ${keySuffix(hasProvedKey)}."
        }

        val localSkelMatch = cand.local.skeleton == known.local.skeleton ||
            leadingLowerLVsCapitalI(cand.local.stripped, known.local.stripped)
        val domainSkelMatch = cand.domain.skeleton == known.domain.skeleton ||
            leadingLowerLVsCapitalI(cand.domain.stripped, known.domain.stripped)

        if (localSkelMatch && domainSkelMatch) {
            if (cand.hasInvisibleOrBidi) {
                return LookalikeReason.INVISIBLE_MARKS to
                    "Nostr address contains hidden or direction-control characters (${cand.invisibleCodePoints.joinToString(", ")}) and resembles ${known.strippedFull} ${keySuffix(hasProvedKey)}."
            }
            return LookalikeReason.CONFUSABLE_NIP05 to
                "Nostr address \u201c${cand.strippedFull}\u201d uses lookalike characters (${describeConfusableDifference(cand.strippedFull, known.strippedFull)}) resembling ${known.strippedFull} ${keySuffix(hasProvedKey)}."
        }

        if (domainSkelMatch && isSmallSpellingDifference(cand.local.skeleton, known.local.skeleton)) {
            return (if (cand.hasInvisibleOrBidi) LookalikeReason.INVISIBLE_MARKS else LookalikeReason.SIMILAR_NIP05) to
                "Nostr address \u201c${cand.strippedFull}\u201d is spelled similarly to ${known.strippedFull} ${keySuffix(hasProvedKey)}."
        }

        if (localSkelMatch) {
            val minDom = minOf(cand.domain.skeleton.length, known.domain.skeleton.length)
            val distDom = damerauLevenshtein(cand.domain.skeleton, known.domain.skeleton)
            if ((minDom >= 4 && distDom == 1) || (minDom >= 10 && distDom <= 2)) {
                return (if (cand.hasInvisibleOrBidi) LookalikeReason.INVISIBLE_MARKS else LookalikeReason.SIMILAR_NIP05) to
                    "Nostr address domain in \u201c${cand.strippedFull}\u201d is spelled similarly to ${known.strippedFull} ${keySuffix(hasProvedKey)}."
            }
        }

        return null
    }

    private fun sortMatches(matches: List<LookalikeMatch>): List<LookalikeMatch> =
        matches.sortedWith(
            compareByDescending<LookalikeMatch> { it.changedCheckedKey }
                .thenByDescending { it.reason.rank }
                .thenByDescending { it.contactSource.rank }
                .thenByDescending { it.contactCheckedAt ?: -1L }
                .thenBy { it.contactPubkey }
                .thenBy { it.field.wire },
        )

    private fun findMatchesAgainst(
        others: List<GroupedContact>,
        candName: NormalisedIdentityLabel?,
        candNip05: ParsedNip05?,
        hasProvedKey: Boolean,
    ): List<LookalikeMatch> {
        val bestByKeyField = LinkedHashMap<String, LookalikeMatch>()
        fun consider(match: LookalikeMatch) {
            val k = "${match.contactPubkey}:${match.field.wire}"
            val prev = bestByKeyField[k]
            if (prev == null || match.reason.rank > prev.reason.rank) {
                bestByKeyField[k] = match
            }
        }

        for (contact in others) {
            if (candName != null && candName.stripped.isNotEmpty()) {
                for (knownName in contact.names) {
                    val (reason, diff) = compareNamePair(candName, knownName, hasProvedKey) ?: continue
                    consider(
                        LookalikeMatch(
                            contactPubkey = contact.pubkey,
                            contactName = knownName,
                            contactNip05 = contact.primaryNip05,
                            contactSource = contact.source,
                            contactChecked = contact.checked,
                            contactCheckedAt = contact.checkedAt,
                            field = LookalikeField.NAME,
                            reason = reason,
                            changedCheckedKey = contact.checked,
                            difference = diff,
                        ),
                    )
                }
            }
            if (candNip05 != null) {
                for (knownNip05 in contact.nip05s) {
                    val (reason, diff) = compareNip05Pair(candNip05, knownNip05, hasProvedKey) ?: continue
                    consider(
                        LookalikeMatch(
                            contactPubkey = contact.pubkey,
                            contactName = contact.primaryName,
                            contactNip05 = knownNip05,
                            contactSource = contact.source,
                            contactChecked = contact.checked,
                            contactCheckedAt = contact.checkedAt,
                            field = LookalikeField.NIP05,
                            reason = reason,
                            changedCheckedKey = contact.checked,
                            difference = diff,
                        ),
                    )
                }
            }
        }

        return sortMatches(bestByKeyField.values.toList())
    }

    /**
     * Collect only authorised local contacts: locally verified keys, active Signet
     * contact grants (names only when stale; nothing when revoked/lapsed/unavailable),
     * saved contact cards and follows. Blocked keys and self are excluded everywhere.
     */
    fun authorisedContacts(
        selfPubkey: String? = null,
        blocked: Set<String> = emptySet(),
        verified: List<KnownIdentityContact> = emptyList(),
        signetStatus: String = "disconnected",
        signetContacts: List<KnownIdentityContact> = emptyList(),
        cards: List<KnownIdentityContact> = emptyList(),
        follows: List<KnownIdentityContact> = emptyList(),
    ): List<KnownIdentityContact> {
        val self = selfPubkey?.lowercase(Locale.ROOT)
        val blockedLower = blocked.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        fun allowed(key: String): String? {
            val lower = key.lowercase(Locale.ROOT)
            return if (!HEX64.matches(lower) || lower == self || lower in blockedLower) null else lower
        }

        val out = mutableListOf<KnownIdentityContact>()
        for (row in verified) {
            val key = allowed(row.pubkey) ?: continue
            out.add(row.copy(pubkey = key, source = ContactSource.VERIFIED, checked = true))
        }
        if (signetStatus == "ready" || signetStatus == "stale") {
            val fresh = signetStatus == "ready"
            for (row in signetContacts) {
                val key = allowed(row.pubkey) ?: continue
                val checked = fresh && row.checked
                out.add(
                    row.copy(
                        pubkey = key,
                        source = ContactSource.SIGNET,
                        checked = checked,
                        checkedAt = if (checked) row.checkedAt else null,
                    ),
                )
            }
        }
        for (row in cards) {
            val key = allowed(row.pubkey) ?: continue
            out.add(row.copy(pubkey = key, source = ContactSource.CARD, checked = false))
        }
        for (row in follows) {
            val key = allowed(row.pubkey) ?: continue
            out.add(row.copy(pubkey = key, source = ContactSource.FOLLOW, checked = false, checkedAt = null))
        }
        return out
    }

    fun assess(
        contacts: List<KnownIdentityContact>,
        candidate: LookalikeCandidate,
    ): LookalikeAssessment {
        val grouped = groupAuthorisedContacts(contacts)
        val candKey = candidate.pubkey?.lowercase(Locale.ROOT)?.takeIf { HEX64.matches(it) }
        val candName = candidate.name?.let { normaliseLabel(it) }
        val candNip05 = parseNip05(candidate.nip05)

        val own = candKey?.let { key -> grouped.firstOrNull { it.pubkey == key } }
        if (own != null) {
            val summaryContact = KnownContactSummary(
                pubkey = own.pubkey,
                name = own.primaryName,
                nip05 = own.primaryNip05,
                source = own.source,
                checked = own.checked,
                checkedAt = own.checkedAt,
            )
            val renamed = candName != null && candName.stripped.isNotEmpty() && own.names.isNotEmpty() &&
                own.names.none { normaliseLabel(it).folded == candName.folded }

            if (!renamed) {
                return LookalikeAssessment(status = LookalikeStatus.KNOWN, knownContact = summaryContact)
            }

            val others = grouped.filter { it.pubkey != own.pubkey }
            val otherMatches = findMatchesAgainst(others, candName, candNip05, hasProvedKey = true)
            val previousName = own.primaryName ?: own.names.firstOrNull()
            val summary = if (otherMatches.isNotEmpty()) {
                "Same key you know as \u201c$previousName\u201d, now using \u201c${candName!!.stripped}\u201d, which resembles ${otherMatches[0].contactName ?: "another contact"}."
            } else {
                "Same key you know as \u201c$previousName\u201d, now using the name \u201c${candName!!.stripped}\u201d."
            }
            return LookalikeAssessment(
                status = LookalikeStatus.KNOWN_RENAMED,
                knownContact = summaryContact,
                previousName = previousName,
                matches = otherMatches,
                summary = summary,
                verifyHint = if (otherMatches.isNotEmpty()) "Inspect the key details or confirm directly with them if you were expecting someone else." else null,
            )
        }

        val matches = findMatchesAgainst(grouped, candName, candNip05, hasProvedKey = candKey != null)
        if (matches.isEmpty()) return LookalikeAssessment(status = LookalikeStatus.NONE)

        val top = matches[0]
        val targetLabel = if (top.field == LookalikeField.NIP05) {
            top.contactNip05 ?: top.contactName ?: "a saved contact"
        } else {
            top.contactName ?: "a saved contact"
        }
        val distinctContacts = matches.map { it.contactPubkey }.toSet().size

        val summary = when {
            top.changedCheckedKey && candKey != null ->
                "Different key from a contact you previously checked ($targetLabel)."
            top.changedCheckedKey ->
                "Resembles a contact you previously checked ($targetLabel), with no verified account key."
            distinctContacts > 1 ->
                "Resembles $distinctContacts saved contacts using \u201c$targetLabel\u201d on different keys."
            candKey != null ->
                "New key resembling your contact \u201c$targetLabel\u201d."
            else ->
                "Name resembles your contact \u201c$targetLabel\u201d, with no verified account key."
        }

        val verifyHint = if (candKey != null) {
            "Inspect the full key and verify directly with the person (for example on a call or in person) before deciding. Two people can legitimately share a name."
        } else {
            "Ask them to sign in or verify directly with the person before deciding. A guest-supplied name is not checked."
        }

        return LookalikeAssessment(
            status = LookalikeStatus.WARNING,
            matches = matches,
            summary = summary,
            verifyHint = verifyHint,
        )
    }
}
