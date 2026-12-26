package dev.porthub.steam

import dev.porthub.ports.SaveSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SteamCloudPathTest {
    @Test fun withoutAMappingTheRootTokenBecomesAFolder() {

        assertEquals("GameInstall/Saves/0.celeste", SteamCloudSaves.localPath("%GameInstall%Saves/0.celeste", null))
        assertEquals("WinAppDataLocal/Game/a.sav", SteamCloudSaves.localPath("%WinAppDataLocal%Game\\a.sav", null))
    }

    @Test fun aMappingKeepsOnlyFilesUnderItsPrefix() {
        val nwjs = SaveSpec(cloud = "%WinAppDataLocal%", target = "PortHub/Alabaster Dawn/Saves", exclude = listOf("Alabaster Dawn/"))
        assertEquals("Default/Save_ID_0000.save", SteamCloudSaves.localPath("%WinAppDataLocal%Default/Save_ID_0000.save", nwjs))
        assertEquals("Backups2/System.save", SteamCloudSaves.localPath("%WinAppDataLocal%Backups2/System.save", nwjs))
        assertEquals(null, SteamCloudSaves.localPath("%WinAppDataLocal%Alabaster Dawn/User Data/Default/History", nwjs))
        val spec = SaveSpec(cloud = "%GameInstall%Saves/", target = "PortHub/Celeste/Saves")
        assertEquals("0.celeste", SteamCloudSaves.localPath("%GameInstall%Saves/0.celeste", spec))
        assertEquals("sub/1.celeste", SteamCloudSaves.localPath("%GameInstall%saves/sub/1.celeste", spec))
        assertNull(SteamCloudSaves.localPath("%GameInstall%Other/x", spec))
        assertNull(SteamCloudSaves.localPath("%GameInstall%Saves/../../evil", spec))
    }

    @Test fun stripFoldersLeavesOutTheSteamAccountFolder() {
        val spec = SaveSpec(
            cloud = "%WinAppDataLocalLow%TheGameKitchen/Blasphemous/Savegames/",
            target = "PortHub/Blasphemous/Saves/Savegames",
            stripFolders = 1,
        )
        assertEquals(
            "savegame_0.save",
            SteamCloudSaves.localPath("%WinAppDataLocalLow%TheGameKitchen/Blasphemous/Savegames/76561198319093960/savegame_0.save", spec),
        )
        assertEquals(
            "DLC/save.dat",
            SteamCloudSaves.localPath("%WinAppDataLocalLow%TheGameKitchen/Blasphemous/Savegames/76561198319093960/DLC/save.dat", spec),
        )
        assertNull(SteamCloudSaves.localPath("%WinAppDataLocalLow%TheGameKitchen/Blasphemous/Savegames/76561198319093960", spec))
    }

    @Test fun cloudAccountFolderMapsTheSteamIdFolderToThePortsFixedProfile() {
        // Silksong saves on PC under <SteamID>/user1.dat, while the Android build without Steam uses default/user1.dat.
        val spec = SaveSpec(
            cloud = "%WinAppDataLocalLow%Team Cherry/Hollow Knight Silksong/",
            target = "PortHub/Hollow Knight Silksong/Saves",
            cloudAccountFolder = "default",
        )
        assertEquals(
            "default/user1.dat",
            SteamCloudSaves.localPath("%WinAppDataLocalLow%Team Cherry/Hollow Knight Silksong/358828232/user1.dat", spec),
        )
        assertEquals(
            "default/Restore_Points1/NODELrestoreData1.dat",
            SteamCloudSaves.localPath("%WinAppDataLocalLow%Team Cherry/Hollow Knight Silksong/358828232/Restore_Points1/NODELrestoreData1.dat", spec),
        )
        assertEquals(
            "default/shared.dat",
            SteamCloudSaves.localPath("%WinAppDataLocalLow%Team Cherry/Hollow Knight Silksong/shared.dat", spec),
        )
        assertNull(SteamCloudSaves.localPath("%WinAppDataLocalLow%Team Cherry/Other/user1.dat", spec))
    }

    @Test fun cloudAliasesMatchTheOtherPlatformRoot() {
        val spec = SaveSpec(
            cloud = "%LinuxXdgDataHome%IntoTheBreach/",
            target = "PortHub/Into the Breach/Saves/IntoTheBreach",
            cloudAliases = listOf("%WinMyDocuments%My Games/Into the Breach/"),
        )
        assertEquals(
            "profile_Alpha/profile.lua",
            SteamCloudSaves.localPath("%LinuxXdgDataHome%IntoTheBreach/profile_Alpha/profile.lua", spec),
        )
        assertEquals(
            "profile_Alpha/profile.lua",
            SteamCloudSaves.localPath("%WinMyDocuments%My Games/Into the Breach/profile_Alpha/profile.lua", spec),
        )
        assertNull(SteamCloudSaves.localPath("%WinAppDataLocal%IntoTheBreach/profile.lua", spec))
    }

    @Test fun newPathsFollowAccountFoldersAndAliases() {
        val steam64 = 76561198319093960L
        val blasphemous = SaveSpec(
            cloud = "%WinAppDataLocalLow%TheGameKitchen/Blasphemous/Savegames/",
            target = "PortHub/Blasphemous/Saves/Savegames",
            stripFolders = 1, cloudAccount = "{64BitSteamID}",
        )
        assertEquals(
            "%WinAppDataLocalLow%TheGameKitchen/Blasphemous/Savegames/76561198319093960/savegame_1.save",
            SteamCloudSaves.newPath(blasphemous, "savegame_1.save", steam64),
        )
        val silksong = SaveSpec(
            cloud = "%WinAppDataLocalLow%Team Cherry/Hollow Knight Silksong/",
            target = "PortHub/Hollow Knight Silksong/Saves",
            cloudAccountFolder = "default", cloudAccount = "{Steam3AccountID}",
        )
        assertEquals(
            "%WinAppDataLocalLow%Team Cherry/Hollow Knight Silksong/358828232/user2.dat",
            SteamCloudSaves.newPath(silksong, "default/user2.dat", steam64),
        )
        val itb = SaveSpec(
            cloud = "%LinuxXdgDataHome%IntoTheBreach/",
            target = "PortHub/Into the Breach/Saves/IntoTheBreach",
            cloudAliases = listOf("%WinMyDocuments%My Games/Into the Breach/"),
        )
        assertEquals(
            "%LinuxXdgDataHome%IntoTheBreach/profile_B/saveData.lua",
            SteamCloudSaves.newPath(itb, "profile_B/saveData.lua", steam64),
        )
        assertEquals(
            "%WinMyDocuments%My Games/Into the Breach/profile_B/saveData.lua",
            SteamCloudSaves.newPath(
                itb, "profile_B/saveData.lua", steam64,
                listOf(SteamCloudSaves.CloudFile("%WinMyDocuments%My Games/Into the Breach/profile_A/saveData.lua", "saveData.lua", 1, 1, ByteArray(0))),
            ),
        )
    }

    @Test fun newSavePatternsMatchLikeSteamUfs() {
        val silksong = SaveSpec("%WinAppDataLocalLow%Team Cherry/Hollow Knight Silksong/", "x", new = listOf("**/*.dat"))
        assertTrue(silksong.mayBeNew("default/user2.dat"))
        assertTrue(silksong.mayBeNew("default/Restore_Points1/NODELrestoreData1.dat"))
        assertFalse(silksong.mayBeNew("default/user1.dat.bak"))
        val itb = SaveSpec("%LinuxXdgDataHome%IntoTheBreach/", "x", new = listOf("**/profile.lua", "**/saveData.lua"))
        assertTrue(itb.mayBeNew("profile_Alpha/profile.lua"))
        assertTrue(itb.mayBeNew("profile_Alpha/saveData.lua"))
        assertFalse(itb.mayBeNew("profile_Alpha/other.lua"))
        val keep = SaveSpec("%WinAppDataLocal%KeepDriving/", "x", new = listOf("*", "savedata/**"))
        assertTrue(keep.mayBeNew("config.json"))
        assertTrue(keep.mayBeNew("savedata/slot1.dat"))
        assertTrue(keep.mayBeNew("savedata/a/b.dat"))
        assertFalse(keep.mayBeNew("other/b.dat"))
        val blasphemous = SaveSpec("%WinAppDataLocalLow%TheGameKitchen/Blasphemous/Savegames/", "x", new = listOf("**/*.*"))
        assertTrue(blasphemous.mayBeNew("savegame_1.save"))
        assertTrue(blasphemous.mayBeNew("DLC/save.dat"))
        assertFalse(blasphemous.mayBeNew("DLC/README"))
    }

    @Test fun anEmptyPrefixTakesFilesWrittenThroughTheCloudApi() {
        // Games that save with SteamRemoteStorage (Bomb Rush Cyberfunk) have bare cloud file names, no root token.
        val spec = SaveSpec(cloud = "", target = "PortHub/Bomb Rush Cyberfunk/Saves/SaveData")
        assertEquals("GameProgress0.brp", SteamCloudSaves.localPath("GameProgress0.brp", spec))
        assertNull(SteamCloudSaves.localPath("../evil", spec))
    }
}
