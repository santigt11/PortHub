package dev.porthub.store

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageUseTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun put(path: String, size: Int) = File(tmp.root, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(size)) }
    private fun folder(vararg saves: String) = Measure.folder(tmp.root, saves.map { if (it.isEmpty()) tmp.root else File(tmp.root, it) }) { it.length() }

    @Test fun savesBackupsAndModsAreNotGameFiles() {
        put("StreamingAssets/a/b", 100); put("last-run.log", 1)
        put("Saves/slot1", 10); put("Save backups/x/1", 20); put("Mods (off)/m.dll", 5)
        assertEquals(mapOf(StorageKind.FILES to 101L, StorageKind.SAVES to 35L), folder())
    }

    @Test fun aPortsOwnSaveFolderCounts() {
        put("port/save/Documents/s.ess", 7); put("Data/x.esm", 50)
        assertEquals(mapOf(StorageKind.FILES to 50L, StorageKind.SAVES to 7L), folder("port/save"))
    }

    @Test fun savesAmongTheGameFilesAreNotGuessed() {
        put("Game/x", 50); put("Saves/s", 5)
        assertEquals(mapOf(StorageKind.FILES to 50L, StorageKind.SAVES to 5L), folder(""))
    }

    @Test fun aMissingFolderTakesNothing() = assertEquals(0L, Measure.of(File(tmp.root, "none")) { it.length() })
}
