package dev.forgesworn.kithmoot.account

import dev.forgesworn.kithmoot.protocol.KIND_DM_RELAYS
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.relay.RelayChoice
import dev.forgesworn.kithmoot.relay.StoredEvidence
import dev.forgesworn.kithmoot.ui.DEFAULT_RELAYS
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.*

class AccountListsTest {
    private val actor = LocalSigner(ByteArray(32) { 7 })
    private val stranger = LocalSigner(ByteArray(32) { 8 })
    private val now = 1_800_000_000L
    private val one = "wss://one.example"
    private val two = "wss://two.example"
    private val choices = listOf(RelayChoice("wss://mine.example"), RelayChoice("wss://reader.example", read = true, write = false))

    private fun evidence(events: List<NostrEvent> = emptyList(), answered: Set<String> = setOf(one, two),
        closed: Set<String> = emptySet(), failed: Set<String> = emptySet()) = StoredEvidence(events, answered, closed, failed)

    private suspend fun relayList(at: Long, vararg extra: List<String>) =
        actor.sign(10002, at, listOf(listOf("r", "wss://old.example")) + extra, "")

    // ---- the standard rule

    @Test fun foundIsAnyValidEventByTheAccountAndNewestWins() = runTest {
        val old = relayList(now - 100); val new = relayList(now - 10)
        val forged = old.copy(createdAt = now - 5)
        val foreign = stranger.sign(10002, now - 1, emptyList(), "")
        // Found even though every relay but one failed: a verified event is a verified event.
        val found = classifyList(10002, actor.pubkey, now, evidence(listOf(old, forged, foreign, new), answered = setOf(one), failed = setOf(two)))
        assertEquals(ListLookup.Found(new), found)
    }

    @Test fun absentNeedsTwoEmptyAnswersAndNoTimeoutOrError() {
        assertEquals(ListLookup.Absent, classifyList(10002, actor.pubkey, now, evidence()))
        assertIs<ListLookup.Unknown>(classifyList(10002, actor.pubkey, now, evidence(answered = setOf(one))))
        assertIs<ListLookup.Unknown>(classifyList(10002, actor.pubkey, now, evidence(failed = setOf("wss://three.example"))))
        assertIs<ListLookup.Unknown>(classifyList(10002, actor.pubkey, now, evidence(answered = emptySet(), failed = setOf(one, two))))
    }

    @Test fun closedCountsAsNeitherAnAnswerNorAFailure() {
        // Two answered, one CLOSED: still confirmed absent. One answered, one CLOSED: not enough.
        assertEquals(ListLookup.Absent, classifyList(0, actor.pubkey, now, evidence(closed = setOf("wss://three.example"))))
        assertIs<ListLookup.Unknown>(classifyList(0, actor.pubkey, now, evidence(answered = setOf(one), closed = setOf(two))))
    }

    @Test fun aSignedListThatCannotBeUsedIsNeverAbsent() = runTest {
        val future = relayList(now + 3_600)
        assertIs<ListLookup.Unknown>(classifyList(10002, actor.pubkey, now, evidence(listOf(future))))
        val badSignature = relayList(now - 5).copy(sig = "00".repeat(64))
        // An invalid signature is not an event at all, so the account is absent only by the answers.
        assertEquals(ListLookup.Absent, classifyList(10002, actor.pubkey, now, evidence(listOf(badSignature))))
        assertEquals(ListLookup.Unknown("a"), ListLookup.Unknown("a"))
    }

    // ---- 1. relay list (kind 10002)

    private class Publishing(val lookup: ListLookup, val ok: Boolean = true) {
        var signed: Pair<List<List<String>>, Long>? = null
        var sent = 0
        var remembered: NostrEvent? = null
    }

    private suspend fun publish(p: Publishing, confirmed: PublishedRelayList?, pending: NostrEvent? = null): RelayListOutcome =
        publishRelayList(choices, confirmed, pending, { now }, { p.lookup },
            sign = { tags, at -> p.signed = tags to at; actor.sign(10002, at, tags, "") },
            remember = { p.remembered = it }, send = { p.sent++; p.ok })

    @Test fun unknownPublishesAndSignsNothing() = runTest {
        for (confirmed in listOf(null, publishedRelayList(relayList(now - 5)))) {
            val p = Publishing(ListLookup.Unknown("timed out"))
            assertEquals(RelayListOutcome.Unchecked, publish(p, confirmed))
            assertNull(p.signed); assertNull(p.remembered); assertEquals(0, p.sent)
        }
    }

    @Test fun foundKeepsEveryTagTheDeviceDoesNotModelAndReplacesOnlyTheRelayTags() = runTest {
        val published = relayList(now - 5, listOf("expiration", "1900000000"), listOf("client", "other"), listOf("alt", "relays"))
        val p = Publishing(ListLookup.Found(published))
        val outcome = assertIs<RelayListOutcome.Published>(publish(p, publishedRelayList(published)))
        val tags = outcome.event.tags
        assertEquals(listOf(listOf("r", "wss://mine.example"), listOf("r", "wss://reader.example", "read")), tags.filter { it[0] == "r" })
        assertEquals(published.tags.filter { it[0] != "r" }, tags.filter { it[0] != "r" })
        assertEquals(now, p.signed!!.second)
        assertEquals(1, p.sent)
    }

    @Test fun theMergeNeverAddsARelayThatIsOnlyInThePublishedListOrTheDefaults() = runTest {
        val forgeRelay = DEFAULT_RELAYS.first()
        val published = actor.sign(10002, now - 5, listOf(listOf("r", forgeRelay.removeSuffix("/")), listOf("p", "peer")), "")
        val tags = mergedRelayListTags(choices, publishedRelayList(published))
        assertEquals(setOf("wss://mine.example", "wss://reader.example"), tags.filter { it[0] == "r" }.map { it[1] }.toSet())
        assertTrue(tags.none { it.getOrNull(1)?.contains(forgeRelay.removeSuffix("/").substringAfter("wss://")) == true })
        assertTrue(listOf("p", "peer") in tags)
    }

    @Test fun confirmedAbsentPublishesAsBefore() = runTest {
        val p = Publishing(ListLookup.Absent)
        val outcome = assertIs<RelayListOutcome.Published>(publish(p, null))
        assertEquals(listOf(listOf("r", "wss://mine.example"), listOf("r", "wss://reader.example", "read")), outcome.event.tags)
        assertEquals(now, p.signed!!.second)
    }

    @Test fun aListThatChangedSinceTheDialogSignsNothing() = runTest {
        val shown = relayList(now - 50)
        val newer = relayList(now - 5)
        val changed = Publishing(ListLookup.Found(newer))
        assertEquals(RelayListOutcome.Changed, publish(changed, publishedRelayList(shown)))
        assertNull(changed.signed); assertEquals(0, changed.sent)
        val appeared = Publishing(ListLookup.Found(newer))
        assertEquals(RelayListOutcome.Changed, publish(appeared, null))
        val vanished = Publishing(ListLookup.Absent)
        assertEquals(RelayListOutcome.Changed, publish(vanished, publishedRelayList(shown)))
        assertNull(vanished.signed)
    }

    @Test fun anUnconfirmedEventIsSentAgainNotReSigned() = runTest {
        val first = Publishing(ListLookup.Absent, ok = false)
        assertEquals(RelayListOutcome.NotAccepted, publish(first, null))
        val pending = first.remembered!!
        val again = Publishing(ListLookup.Absent)
        val outcome = assertIs<RelayListOutcome.Published>(publish(again, null, pending))
        assertEquals(pending, outcome.event); assertNull(again.signed)
    }

    @Test fun theDialogCountsAndNamesWhatIsPublished() = runTest {
        val published = publishedRelayList(relayList(now - 5, listOf("expiration", "1")))
        assertEquals(listOf("wss://old.example"), published.relays)
        assertEquals(listOf(listOf("expiration", "1")), published.otherTags)
    }

    // ---- 2. inbox relays (kind 10050)

    @Test fun aFailedInboxLookupIsAFailureNotAnEmptyList() = runTest {
        assertEquals(DmRelayLoad.Failed, dmRelayLoad(ListLookup.Unknown("timed out")))
        val absent = assertIs<DmRelayLoad.Loaded>(dmRelayLoad(ListLookup.Absent))
        assertEquals(emptyList(), absent.relays)
        val found = actor.sign(KIND_DM_RELAYS, now - 5, listOf(listOf("relay", "wss://inbox.example"), listOf("client", "x")), "")
        val loaded = assertIs<DmRelayLoad.Loaded>(dmRelayLoad(ListLookup.Found(found)))
        assertEquals(listOf("wss://inbox.example/"), loaded.relays)
        assertEquals(listOf(listOf("client", "x")), loaded.otherTags)
        assertEquals(listOf(listOf("relay", "wss://new.example/"), listOf("client", "x")), mergedDmRelayTags(listOf("wss://new.example"), loaded.otherTags))
    }

    @Test fun saveIsOffOnlyUntilTheListIsKnown() {
        assertFalse(dmRelaysCanSave(null, busy = false))       // lookup failed or not done: no Save
        assertTrue(dmRelaysCanSave(emptyList(), busy = false)) // confirmed none: Save the defaults
        assertTrue(dmRelaysCanSave(listOf("wss://a.example/"), busy = false))
        assertFalse(dmRelaysCanSave(listOf("wss://a.example/"), busy = true))
    }

    // ---- 3. profile (kind 0)

    @Test fun anEmptyProfileBaseNeedsConfirmedAbsentAfterALongerLook() = runTest {
        val asked = mutableListOf<Boolean>()
        val patientAbsent = resolveProfileBase(null) { patient -> asked += patient; if (patient) ListLookup.Absent else ListLookup.Unknown("slow") }
        val ready = assertIs<ProfileBaseResult.Ready>(patientAbsent)
        assertEquals(listOf(false, true), asked)
        assertNull(ready.base.eventId); assertEquals(emptyMap(), ready.base.metadata)

        val never = resolveProfileBase(null) { ListLookup.Unknown("slow") }
        assertEquals(ProfileBaseResult.Refused(PROFILE_NOT_CONFIRMED), never)

        val quick = mutableListOf<Boolean>()
        assertIs<ProfileBaseResult.Ready>(resolveProfileBase(null) { patient -> quick += patient; ListLookup.Absent })
        assertEquals(listOf(false), quick)
    }

    @Test fun aKnownProfileIsNeverReplacedByAnEmptyOrOlderAnswer() = runTest {
        val shown = actor.sign(0, now - 5, emptyList(), """{"name":"A"}""")
        val known = shown.createdAt to shown.id
        assertIs<ProfileBaseResult.Refused>(resolveProfileBase(known) { ListLookup.Absent })
        val older = actor.sign(0, now - 50, emptyList(), """{"name":"Old"}""")
        assertIs<ProfileBaseResult.Refused>(resolveProfileBase(known) { ListLookup.Found(older) })
        assertIs<ProfileBaseResult.Ready>(resolveProfileBase(known) { ListLookup.Found(shown) })
    }

    @Test fun theBaseCarriesThePreviousTagsAndRefusesWhatItCannotRead() = runTest {
        val tagged = actor.sign(0, now - 5, listOf(listOf("alt", "profile"), listOf("expiration", "1900000000")), """{"name":"A","custom":{"x":1}}""")
        val ready = assertIs<ProfileBaseResult.Ready>(resolveProfileBase(null) { ListLookup.Found(tagged) })
        assertEquals(tagged.tags, ready.base.tags)
        assertEquals(tagged.id, ready.base.eventId)
        assertEquals(JsonPrimitive("A"), ready.base.metadata["name"])
        val garbled = actor.sign(0, now - 5, emptyList(), "not json")
        assertEquals(ProfileBaseResult.Refused(PROFILE_UNREADABLE), resolveProfileBase(null) { ListLookup.Found(garbled) })
    }

    @Test fun profileSigningNeedsTheListToBeStillTheOneEdited() = runTest {
        val base = actor.sign(0, now - 5, emptyList(), """{"name":"A"}""")
        val other = actor.sign(0, now - 1, emptyList(), """{"name":"B"}""")
        assertNotNull(profilePublishRefusal(ListLookup.Unknown("x"), base.id, null))
        assertNotNull(profilePublishRefusal(ListLookup.Unknown("x"), null, null))
        assertNull(profilePublishRefusal(ListLookup.Found(base), base.id, null))
        assertNotNull(profilePublishRefusal(ListLookup.Found(other), base.id, null))
        assertNull(profilePublishRefusal(ListLookup.Found(other), base.id, other.id))
        assertNull(profilePublishRefusal(ListLookup.Absent, null, null))
        assertNotNull(profilePublishRefusal(ListLookup.Absent, base.id, null))
    }
}
