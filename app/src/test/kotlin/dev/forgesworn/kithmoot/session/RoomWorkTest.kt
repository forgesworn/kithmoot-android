package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.signAdmins
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RoomTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class RoomWorkTest {
    @Test fun `invitation room close sends an admin request only to a live keeper in the active epoch`() = runTest {
        val room = "a".repeat(64)
        val key = ByteArray(32) { 9 }
        val authority = ByteArray(32) { 3 }
        val person = PrimaryIdentity.create(room, 1000, 100, ByteArray(32) { 1 }, ByteArray(32) { 4 })
        val keeper = PrimaryIdentity.create(room, 1000, 100, ByteArray(32) { 2 }, ByteArray(32) { 5 })
        val incoming = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 32)
        val sent = mutableListOf<NostrEvent>()
        val transport = object : RoomTransport {
            override fun publish(event: NostrEvent) = error("Unconfirmed send")
            override fun subscribe(filters: List<Filter>) = incoming
            override suspend fun queryStored(filters: List<Filter>, timeoutMs: Long) = emptyList<NostrEvent>()
            override suspend fun publishConfirmed(event: NostrEvent, timeoutMs: Long) = sent.add(event)
            override suspend fun publishConfirmedGuarded(
                event: NostrEvent, generation: Long, stillAllowed: () -> Boolean, timeoutMs: Long,
            ) = stillAllowed() && sent.add(event)
        }
        val storage = object : AssignmentStorage {
            var value: String? = null
            override suspend fun load() = value
            override suspend fun save(encrypted: String) { value = encrypted }
        }
        val work = RoomWork(room, key, person, transport, storage, backgroundScope, now = { 202 },
            authority = Schnorr.publicKeyHex(authority), legacyInvitationRoom = true)
        work.open()
        sent.clear()

        suspend fun announce(at: Long, admins: List<String>, signingKey: ByteArray = authority, epoch: Int = 0) {
            val body = buildJsonObject {
                put("op", "admins")
                put("host", keeper.participant)
                put("epoch", epoch)
                put("admins", JsonArray(admins.map(::JsonPrimitive)))
                put("sig", signAdmins(room, epoch, admins, signingKey))
            }
            incoming.emit(encodeChatEvent(body.toString(), keeper.participant, keeper.credential, room, key,
                keeper.deviceSecretKey, at, channel = CONTROL_CHANNEL))
            runCurrent()
        }

        announce(200, listOf(person.participant), keeper.deviceSecretKey)
        announce(200, listOf(person.participant), epoch = 1)
        assertNull(work.invitationCloseKeeper.value)
        assertFailsWith<IllegalStateException> { work.requestInvitationRoomClose(keeper.participant, 0) { true } }
        announce(200, listOf(person.participant))
        assertEquals(keeper.participant, work.invitationCloseKeeper.value)
        assertFailsWith<IllegalStateException> { work.requestInvitationRoomClose(keeper.participant, 0) { false } }
        assertFailsWith<IllegalStateException> { work.requestInvitationRoomClose(keeper.participant, 1) { true } }
        assertTrue(sent.isEmpty())

        work.requestInvitationRoomClose(keeper.participant, 0) { true }
        val request = assertNotNull(decodeChatEvent(sent.single(), room, key, 202, channel = CONTROL_CHANNEL))
        assertEquals(person.participant, request.participant)
        assertEquals("{\"op\":\"close\"}", request.body)
        announce(201, emptyList())
        announce(200, listOf(person.participant))
        assertNull(work.invitationCloseKeeper.value)
        announce(202, listOf(person.participant))
        work.rekey("b".repeat(64), ByteArray(32) { 8 }, 1)
        assertNull(work.invitationCloseKeeper.value)
        work.close()
    }

    @Test fun verified_room_discovery_updates_actions_without_creating_work()=runTest {
        val room="a".repeat(64);val key=ByteArray(32){9}
        val person=PrimaryIdentity.create(room,1000,100,ByteArray(32){1},ByteArray(32){4})
        val agent=PrimaryIdentity.create(room,1000,100,ByteArray(32){2},ByteArray(32){5})
        val incoming=MutableSharedFlow<NostrEvent>(extraBufferCapacity=32);val sent=mutableListOf<NostrEvent>()
        val transport=object:RoomTransport {
            override fun publish(event:NostrEvent){error("Unconfirmed send")}
            override fun subscribe(filters:List<Filter>)=incoming
            override suspend fun queryStored(filters:List<Filter>,timeoutMs:Long)=emptyList<NostrEvent>()
            override suspend fun publishConfirmed(event:NostrEvent,timeoutMs:Long):Boolean{sent.add(event);return true}
            override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long, stillAllowed: () -> Boolean, timeoutMs: Long): Boolean =
                stillAllowed() && sent.add(event)
        }
        val storage=object:AssignmentStorage{var value:String?=null;override suspend fun load()=value;override suspend fun save(encrypted:String){value=encrypted}}
        val work=RoomWork(room,key,person,transport,storage,backgroundScope,now={200});work.open()
        assertEquals("{\"op\":\"catalogue?\"}",decodeChatEvent(sent.single(),room,key,200,channel="control")!!.body)
        val action=buildJsonObject{put("id","brief");put("label","Prepare a brief");put("description","Use the supplied objective");put("inputs",JsonArray(emptyList()))}
        suspend fun announce(host:String=agent.participant,actions:JsonArray=JsonArray(listOf(action)),running:Boolean=true) {
            val control=buildJsonObject {
                put("op","catalogue"); put("host",host); put("name","Rowan")
                put("agents",buildJsonArray {
                    add(buildJsonObject { put("id","oathrun"); put("name","Rowan"); put("actions",actions) })
                    add(buildJsonObject { put("id","helper"); put("name","Helper") })
                })
                put("running",buildJsonArray {
                    if (running) add(buildJsonObject { put("id","oathrun"); put("participant",agent.participant) })
                })
            }
            incoming.emit(encodeChatEvent(control.toString(),agent.participant,agent.credential,room,key,agent.deviceSecretKey,200,channel="control"));runCurrent()
        }
        announce();assertEquals("brief",work.actions.value.single().id);assertEquals(agent.participant,work.actions.value.single().owner)
        val (active, idle) = work.agentOffers.value
        assertTrue(active.running)
        assertFalse(idle.running)
        assertFailsWith<IllegalStateException> { work.requestAgent(idle) { false } }
        announce(host=person.participant,actions=JsonArray(emptyList()));assertEquals(1,work.actions.value.size,"Another host cannot withdraw this agent's catalogue")
        announce(actions=JsonArray(emptyList()));assertTrue(work.actions.value.isEmpty())
        assertTrue(work.journal.state.value.assignments.isEmpty());assertEquals(1,sent.size,"Discovery never publishes an assignment")
        work.requestAgent(idle) { true }
        work.requestAgent(active) { true }
        val requests = sent.drop(1).map { event ->
            Json.parseToJsonElement(decodeChatEvent(event,room,key,200,channel="control")!!.body).jsonObject
        }
        assertEquals(listOf("invite", "dismiss"), requests.map { it.assignmentText("op") })
        assertEquals(listOf("helper", "oathrun"), requests.map { it.assignmentText("agent") })
        assertTrue(requests.all { it.assignmentText("host") == agent.participant })
        announce(running = false)
        assertFailsWith<IllegalStateException> { work.requestAgent(active) { true } }
        work.close();announce();assertTrue(work.actions.value.isEmpty())
        assertTrue(work.agentOffers.value.isEmpty())
        assertFailsWith<IllegalStateException>{work.refreshActions()}
    }
    @Test fun `node destination is delivered as authenticated encrypted room control with no room key in the descriptor`():Unit=runTest {
        val room="a".repeat(64);val key=ByteArray(32){9}
        val person=PrimaryIdentity.create(room,1000,100,ByteArray(32){1},ByteArray(32){4})
        val root=ByteArray(32){3};val authority=dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(root)
        val service=dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(ByteArray(32){5})
        val node=requireNotNull(dev.forgesworn.kithmoot.protocol.NodeRooms.read(
            dev.forgesworn.kithmoot.protocol.NodeRooms.sign(root,room,"https://node.example",service,200,
                existing=dev.forgesworn.kithmoot.protocol.NodeExistingRoomPolicy(false)).toJson(),200))
        val incoming=MutableSharedFlow<NostrEvent>(extraBufferCapacity=32);val sent=mutableListOf<NostrEvent>()
        val transport=object:RoomTransport {
            override fun publish(event:NostrEvent){error("Unconfirmed send")}
            override fun subscribe(filters:List<Filter>)=incoming
            override suspend fun queryStored(filters:List<Filter>,timeoutMs:Long)=emptyList<NostrEvent>()
            override suspend fun publishConfirmed(event:NostrEvent,timeoutMs:Long):Boolean{sent+=event;return true}
            override suspend fun publishConfirmedGuarded(event:NostrEvent,generation:Long,stillAllowed:()->Boolean,timeoutMs:Long):Boolean {
                if(!stillAllowed())return false
                sent+=event
                return true
            }
        }
        val storage=object:AssignmentStorage{var value:String?=null;override suspend fun load()=value;override suspend fun save(encrypted:String){value=encrypted}}
        val destinations=mutableListOf<JsonObject>()
        val work=RoomWork(room,key,person,transport,storage,backgroundScope,now={200},authority=authority,onNodeDestination={destinations+=it})
        work.open();sent.clear()
        work.announceNodeDestination(node){true}
        val event=sent.single();assertFalse(event.content.contains("node.example"))
        val decoded=requireNotNull(decodeChatEvent(event,room,key,200,channel="control"))
        val body=Json.parseToJsonElement(decoded.body).jsonObject
        assertEquals(setOf("op","event"),body.keys)
        assertEquals(node.event.id,dev.forgesworn.kithmoot.protocol.NodeRooms.read(body["event"],200,authority)?.event?.id)
        incoming.emit(event);runCurrent()
        assertEquals(node.wire,destinations.single())
        work.close()
        assertFailsWith<IllegalStateException>{work.announceNodeDestination(node){true}}
    }

}
