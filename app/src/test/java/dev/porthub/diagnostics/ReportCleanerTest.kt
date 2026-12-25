package dev.porthub.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportCleanerTest {
    private fun same(text: String) = assertEquals(text, ReportCleaner.clean(text))
    private fun cleaned(want: String, text: String) = assertEquals(want, ReportCleaner.clean(text))

    /** The report gateway cleans with rules of its own (tools/gateway/src/clean.js), tested with the same examples. */
    @Test fun theGatewaysExamplesHold() {
        val name = "src/test/java/dev/porthub/diagnostics/cleaner-cases.json"
        val file = java.io.File(name).takeIf { it.isFile } ?: java.io.File("app/$name")
        val cases = dev.porthub.ports.PortJson.decodeFromString<List<List<String>>>(file.readText())
        assertTrue(cases.size > 20)
        for ((text, want) in cases) cleaned(want, text)
    }

    @Test fun accountsAreLeftOut() {
        cleaned("user [Steam id], [email] 76561", "user 76561198000000001, a.b@c.example.com 76561")
        cleaned("[Steam id] and [Steam id]", "[U:1:12345678] and STEAM_0:1:6172839")
        ReportCleaner.hide("Some.Player")
        cleaned("signed in as [account], some.players stays", "signed in as some.player, some.players stays")
    }

    @Test fun signInsAreLeftOut() {
        val secrets = listOf(
            "Authorization: Bearer abcdef123456", "Cookie: a=hunter2; b=hunter2", "{\"access_token\":\"hunter2\",\"n\":1}",
            "refresh_token=hunter2&x=1", "password = hunter2", "'client_secret': 'hunter2 x'", "bearer hunter2hunter2",
            "https://me:hunter2@embed.gog.com/on_login_success?origin=client&code=hunter2#hunter2",
            "x eyJhbGciOiJhunter2.eyJzdWIiOhunter2.hunter2-_x y",
        )
        for (s in secrets) ReportCleaner.clean(s).let { assertFalse("$s -> $it", "hunter2" in it || "abcdef" in it) }
        cleaned("https://embed.gog.com/on_login_success?[removed]", secrets[7])
        cleaned("{\"access_token\":[removed],\"n\":1}", secrets[2])
    }

    @Test fun thePlayersOwnFilesAreLeftOut() {
        cleaned("couldn't read [storage]/[file]", "couldn't read /storage/emulated/0/My stuff/Jane's game (USA).z64".replace("'s", "s").replace("couldnt", "couldn't"))
        cleaned("java.io.FileNotFoundException: [card]/[file]: open failed: ENOENT", "java.io.FileNotFoundException: /storage/9C33-6BBD/ROMs/a.iso: open failed: ENOENT")
        cleaned("content://com.example.docs/[file]", "content://com.example.docs/document/primary%3AMine%2Fa.iso")
        cleaned("[data of dev.porthub]/files/imported/[file]", "/data/user/0/dev.porthub/files/imported/Jane.z64")
        cleaned("C:\\Users\\[user]\\AppData and /home/[user]/x", "C:\\Users\\Jane Doe\\AppData and /home/jane/x")
    }

    @Test fun portHubsOwnFoldersStayReadable() {
        cleaned("missing [storage]/PortHub/Hades/Content/a.pkg", "missing /storage/emulated/0/PortHub/Hades/Content/a.pkg")
        cleaned("[card]/Android/data/x.y/files/b", "/storage/9C33-6BBD/Android/data/x.y/files/b")
        cleaned("#01 pc 0012 [app dev.porthub]/lib/arm64/liba.so", "#01 pc 0012 /data/app/~~aB3_x==/dev.porthub-Zz9==/lib/arm64/liba.so")
    }

    @Test fun networkAddressesAreLeftOut() {
        cleaned("to [address]:27017", "to 162.254.197.38:27017")
        cleaned("[address] [address] [address]", "fe80::1c2:3ff 2001:db8:0:1:2:3:4:5 a4:5e:60:c1:02:ff")
    }

    @Test fun whatExplainsAFaultStays() {
        same("12-22 10:26:33 E Jobs (setup:etg-unity 01ab2f): Setting up: failed")
        same("java.lang.IllegalStateException: HTTP 404, exit code=1\n\tat dev.porthub.security.SecretCodec.open(SecretCodec.kt:31)\n\tat a.b.Token\$x.run(Unknown Source:12)")
        same("PortHub 0.4.2 on Retroid Pocket 5, Android 13 (SDK 33), driver v512.615.0.1 and v1.2.3.4, WebView 109.0.5414.123, 127.0.0.1")
        same("std::vector<abc::def> sha256 " + "0123456789abcdef".repeat(4))
    }

    @Test fun cleaningTwiceChangesNothing() {
        val text = "token=abc https://x.y/z?q=1 /storage/emulated/0/a/b.iso 10.0.0.1 a@b.cd Cookie: x /data/app/~~a==/b.c-d==/x"
        val once = ReportCleaner.clean(text)
        assertEquals(once, ReportCleaner.clean(once))
    }

    @Test(timeout = 20_000) fun aHugeLineIsQuick() {
        for (c in listOf("a", "a.", "a:", "/storage/emulated/0/", "token", "1.", "https://", "-", "eyJ", "/data/app/", "\"")) {
            assertTrue(ReportCleaner.clean(c.repeat(256 * 1024 / c.length)).isNotEmpty())
        }
    }
}
