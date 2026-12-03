package dev.forgesworn.kithmoot.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A node room marked itself open twice and was unmarked once, so after one
 * visit it stayed "open" for the life of the process: the background listener
 * never watched it again, and it never rang. Each test uses its own room id,
 * since the registry is the process's.
 */
class ActiveRoomRegistryTest {

    /** What `RoomViewModel` does for a node room: mark before the session
     *  starts, mark again when it goes live, and on close release the lease
     *  once its room was saved here. */
    private fun openAndCloseNodeRoom(marks: RoomOpenMarks, roomId: String) {
        marks.open(roomId)
        marks.open(roomId)
        assertTrue(ActiveRoomRegistry.isOpen(roomId))
        assertEquals(1, ActiveRoomRegistry.marks(roomId))
        val lease = marks.take()!!
        lease.release()
    }

    @Test fun `opening and closing a node room leaves it closed`() {
        val marks = RoomOpenMarks()
        openAndCloseNodeRoom(marks, "lease-node-1")
        assertEquals(0, ActiveRoomRegistry.marks("lease-node-1"))
        assertFalse(ActiveRoomRegistry.isOpen("lease-node-1"))
    }

    @Test fun `repeated opens and closes of a node room leave it closed`() {
        val marks = RoomOpenMarks()
        repeat(5) {
            openAndCloseNodeRoom(marks, "lease-node-2")
            assertEquals(0, ActiveRoomRegistry.marks("lease-node-2"))
        }
        assertFalse(ActiveRoomRegistry.isOpen("lease-node-2"))
    }

    @Test fun `an opening that failed before its room was saved is let go too`() {
        val marks = RoomOpenMarks()
        marks.open("lease-node-3")
        marks.take()!!.release()
        assertEquals(0, ActiveRoomRegistry.marks("lease-node-3"))
    }

    @Test fun `a close's late release never closes the reopening that followed it`() {
        val marks = RoomOpenMarks()
        marks.open("lease-node-4"); marks.open("lease-node-4")
        val closing = marks.take()!!
        // Reopened before the close's write-through finished.
        marks.open("lease-node-4"); marks.open("lease-node-4")
        closing.release()
        assertTrue(ActiveRoomRegistry.isOpen("lease-node-4"))
        assertEquals(1, ActiveRoomRegistry.marks("lease-node-4"))
        marks.take()!!.release()
        assertFalse(ActiveRoomRegistry.isOpen("lease-node-4"))
    }

    @Test fun `a lease released twice unmarks once and leaves another holder's mark`() {
        // The call room's model and a visited chat-only model of the same room.
        val call = RoomOpenMarks(); val visitor = RoomOpenMarks()
        call.open("lease-node-5"); visitor.open("lease-node-5")
        val lease = call.take()!!
        lease.release(); lease.release(); lease.mark()
        assertTrue(ActiveRoomRegistry.isOpen("lease-node-5"))
        visitor.take()!!.release()
        assertEquals(0, ActiveRoomRegistry.marks("lease-node-5"))
    }

    @Test fun `opening another room lets go of the first`() {
        val marks = RoomOpenMarks()
        marks.open("lease-node-6a")
        marks.open("lease-node-6b")
        assertFalse(ActiveRoomRegistry.isOpen("lease-node-6a"))
        marks.take()!!.release()
        assertFalse(ActiveRoomRegistry.isOpen("lease-node-6b"))
    }
}
