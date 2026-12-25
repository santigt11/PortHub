package dev.porthub.touch

import dev.porthub.ports.GlobalTouchSync
import org.junit.Assert.assertEquals
import org.junit.Test

/** The global-layout sync decision, on plain strings: what each app holds is just JSON to it. */
class TouchSyncTest {
    @Test fun inSyncNeedsNothing() {
        assertEquals(GlobalTouchSync.Action.NONE, GlobalTouchSync.decide("g", "g", "g"))
        assertEquals(GlobalTouchSync.Action.NONE, GlobalTouchSync.decide("g", null, "g"))
    }

    @Test fun editedInTheGameIsAdopted() {
        assertEquals(GlobalTouchSync.Action.ADOPT_LOCAL, GlobalTouchSync.decide("edited", "g", "g"))
    }

    @Test fun staleCopyGetsTheGlobalPushed() {
        assertEquals(GlobalTouchSync.Action.PUSH_GLOBAL, GlobalTouchSync.decide("old", "old", "g"))
        assertEquals(GlobalTouchSync.Action.PUSH_GLOBAL, GlobalTouchSync.decide("old", null, "g"))
    }

    @Test fun globalEditedHereWinsOverAnUntouchedCopy() {
        assertEquals(GlobalTouchSync.Action.PUSH_GLOBAL, GlobalTouchSync.decide("old", "old", "newer"))
    }
}
