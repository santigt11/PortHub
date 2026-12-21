package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EsdeExportTest {
    private fun app(id: String, title: String, pkg: String, activity: String? = null) = EsdeExport.App(id, title, pkg, activity)

    @Test fun writesPackageNameOnly() {
        val list = EsdeExport.shortcuts(listOf(
            app("hades-vulkan", "Hades", "dev.porthub.hades"),
            app("blasphemous", "Blasphemous", "dev.porthub.blasphemous"),
        ))
        assertEquals(listOf("Hades.app", "Blasphemous.app"), list.map { it.fileName })
        assertEquals(listOf("dev.porthub.hades", "dev.porthub.blasphemous"), list.map { it.contents })
        assertTrue(list.none { it.contents.contains('\n') })
    }

    @Test fun activityIsAppendedWithSlash() {
        val one = EsdeExport.shortcuts(listOf(app("xash3d", "Half-Life", "su.xash.engine", "su.xash.engine.XashActivity"))).single()
        assertEquals("su.xash.engine/su.xash.engine.XashActivity", one.contents)
        assertEquals("Half-Life.app", one.fileName)
    }

    @Test fun invalidFileCharactersBecomeSpaces() {
        val one = EsdeExport.shortcuts(listOf(app("a/b", "A/B: C?\n \"Game\"", "com.example.game"))).single()
        assertEquals("A B C Game.app", one.fileName)
    }

    @Test fun emptyTitleFallsBackToRecipeId() {
        val one = EsdeExport.shortcuts(listOf(app("my-port", "///", "com.example.game"))).single()
        assertEquals("my-port.app", one.fileName)
    }

    @Test fun duplicateTargetsAreExportedOnce() {
        val list = EsdeExport.shortcuts(listOf(
            app("celeste-android", "Celeste", "org.celesteandroid.celeste"),
            app("celeste-android-fork", "Celeste", "org.celesteandroid.celeste"),
        ))
        assertEquals(listOf("Celeste.app"), list.map { it.fileName })
        assertEquals(listOf("org.celesteandroid.celeste"), list.map { it.contents })
    }

    @Test fun sameGameTitleDifferentAppsGetStableSuffixes() {
        val list = EsdeExport.shortcuts(listOf(
            app("celeste-android", "Celeste", "org.celesteandroid.celeste"),
            app("celeste-other", "Celeste", "com.other.celeste"),
        ))
        assertEquals(listOf("Celeste.app", "Celeste (celeste-other).app"), list.map { it.fileName })
        assertEquals(listOf("org.celesteandroid.celeste", "com.other.celeste"), list.map { it.contents })
    }

    @Test fun skipsInvalidPackagesAndHandlesCaseInsensitiveNames() {
        val list = EsdeExport.shortcuts(listOf(
            app("bad", "No Package", " "),
            app("space", "Bad Package", "com.bad package"),
            app("one", "Game", "com.one.game"),
            app("two", "game", "com.two.game"),
        ))
        assertEquals(listOf("Game.app", "game (two).app"), list.map { it.fileName })
        assertEquals(listOf("com.one.game", "com.two.game"), list.map { it.contents })
    }
}
