package dev.porthub.store

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadHomeTest {
    @Test fun aNewDownloadFollowsTheSwitch() {
        assertTrue(GameFiles.usesCard(null, preferCard = true) { false })
        assertFalse(GameFiles.usesCard(null, preferCard = false) { false })
    }

    @Test fun anOlderDownloadInInternalStorageStaysThere() = assertFalse(GameFiles.usesCard(null, preferCard = true) { true })

    @Test fun aPlacedDownloadIgnoresTheSwitch() {
        assertTrue(GameFiles.usesCard("card", preferCard = false) { false })
        assertFalse(GameFiles.usesCard("internal", preferCard = true) { false })
    }

    @Test fun aGameOfManyFilesGoesToInternalStorageWhenThereIsRoom() {
        val room = GameFiles.MANY_FILES_ROOM
        assertTrue(GameFiles.avoidsCard(manyFiles = true, downloaded = false, internalFree = room))
        assertFalse(GameFiles.avoidsCard(manyFiles = true, downloaded = false, internalFree = room - 1))
        assertFalse(GameFiles.avoidsCard(manyFiles = true, downloaded = true, internalFree = room))
        assertFalse(GameFiles.avoidsCard(manyFiles = false, downloaded = false, internalFree = room))
    }
}
