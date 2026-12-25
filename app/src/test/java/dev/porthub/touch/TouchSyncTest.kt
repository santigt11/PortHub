package dev.porthub.touch

import dev.porthub.ports.GlobalTouchSync
import org.junit.Assert.assertEquals
import org.junit.Test

/** The global-layout sync decision, on plain strings: what each app holds is just JSON to it. */
class TouchSyncTest {
    @Test fun inSyncNeedsNothing() {
        assertEquals(GlobalTouchSync.Action.NONE, GlobalTouchSync.decide("g", "g", "g", "s", false))
        assertEquals(GlobalTouchSync.Action.NONE, GlobalTouchSync.decide("g", null, "g", "s", false))
    }

    @Test fun editedInTheGameIsKeptAsThatGamesLayout() {
        assertEquals(GlobalTouchSync.Action.KEEP_LOCAL, GlobalTouchSync.decide("edited", "g", "g", "s", false))
        assertEquals(GlobalTouchSync.Action.KEEP_LOCAL, GlobalTouchSync.decide("edited", "g", "new", "s", true))
    }

    @Test fun untouchedCopyGetsTheGlobalPushed() {
        assertEquals(GlobalTouchSync.Action.PUSH_GLOBAL, GlobalTouchSync.decide("old", "old", "g", "s", false))
        assertEquals(GlobalTouchSync.Action.PUSH_GLOBAL, GlobalTouchSync.decide("s", null, "g", "s", false))
    }

    @Test fun customLayoutSurvivesGlobalChanges() {
        assertEquals(GlobalTouchSync.Action.KEEP_LOCAL, GlobalTouchSync.decide("custom", "custom", "new", "s", true))
        assertEquals(GlobalTouchSync.Action.NONE, GlobalTouchSync.decide("new", "custom", "new", "s", true))
    }

    @Test fun existingNonStandardLayoutIsTreatedAsCustomOnFirstSync() {
        assertEquals(GlobalTouchSync.Action.KEEP_LOCAL, GlobalTouchSync.decide("custom", null, "g", "s", false))
        assertEquals(GlobalTouchSync.Action.PUSH_GLOBAL, GlobalTouchSync.decide("s", null, "g", "s", false))
    }
}
