package dev.porthub.store

import dev.porthub.ports.RecipeRepository
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StoreLinksTest {
    private val recipes = RecipeRepository.parse(File("src/main/assets/recipes.json").readText())
    private val bundled = StoreLinks.parse(File("src/main/assets/store_links.json").readText())

    private fun recipe(id: String) = recipes.first { it.id == id }
    private fun steam(id: Int) = LibraryGame(Store.STEAM, "$id", "A game")
    private val gog = LibraryGame(Store.GOG, "1", "A game")

    @Test fun pagesComeFromWhatPortHubKnows() {
        val terraria = recipe("terraria-tmodloader")
        val links = StoreLinks(gog = mapOf(105600 to "terraria")).of(gog, listOf(terraria))
        assertEquals(
            listOf(
                StoreLink(Shop.STEAM, "https://store.steampowered.com/app/105600/"),
                StoreLink(Shop.GOG, "https://www.gog.com/en/game/terraria"),
                StoreLink(Shop.GOOGLE_PLAY, "https://play.google.com/store/apps/details?id=com.and.games505.TerrariaPaid"),
            ), links,
        )
    }

    @Test fun aGameNoShopSellsHasNoRow() {
        assertEquals(emptyList<StoreLink>(), StoreLinks().of(LibraryGame(Store.BACKUP, "x", "A console game"), emptyList()))
        assertEquals(emptyList<StoreLink>(), StoreLinks(gone = setOf(7)).of(steam(7), emptyList()))
    }

    @Test fun aGameWithoutAnInstallerStillLinksToItsOwnPage() {
        assertEquals(listOf(StoreLink(Shop.STEAM, "https://store.steampowered.com/app/7/")), StoreLinks().of(steam(7), emptyList()))
    }

    /** Neither owning the game nor a port that can't be set up changes where it's sold. */
    @Test fun ownershipDoesNotMatter() {
        val r = listOf(recipe("terraria-tmodloader"))
        val mine = steam(105600)
        assertEquals(bundled.of(mine, r), bundled.of(mine.copy(meta = mapOf("unowned" to "true")), r))
        assertEquals(bundled.of(mine, r), bundled.of(mine, r.map { it.copy(unavailable = "Not here") }))
    }

    @Test fun oneLinkForEachShop() {
        val r = recipe("terraria-tmodloader")
        val twice = r.copy(storeLinks = listOf(
            StoreLink(Shop.STEAM, "https://store.steampowered.com/app/1/"), StoreLink(Shop.SITE, "https://terraria.org/"), StoreLink(Shop.SITE, "https://www.terraria.org/"),
        ))
        val links = StoreLinks().of(gog, listOf(twice, r))
        assertEquals(links.map { it.store }.distinct(), links.map { it.store })
        assertEquals("https://store.steampowered.com/app/105600/", links.first().url)
    }

    @Test fun frontPagesAndOtherAddressesAreLeftOut() {
        fun ok(shop: Shop, url: String) = shop.isProduct(url.toHttpUrl())
        assertTrue(ok(Shop.STEAM, "https://store.steampowered.com/app/105600/Terraria/"))
        assertFalse(ok(Shop.STEAM, "https://store.steampowered.com/"))
        assertFalse(ok(Shop.STEAM, "https://store.steampowered.com.example.com/app/105600/"))
        assertTrue(ok(Shop.GOG, "https://www.gog.com/en/game/terraria"))
        assertFalse(ok(Shop.GOG, "https://www.gog.com/en/games"))
        assertFalse(ok(Shop.GOG, "http://www.gog.com/en/game/terraria"))
        assertFalse(ok(Shop.GOOGLE_PLAY, "https://play.google.com/store/apps"))
        assertTrue(ok(Shop.ITCH, "https://finji.itch.io/tunic"))
        assertFalse(ok(Shop.ITCH, "https://finji.itch.io/"))
        assertFalse(ok(Shop.ITCH, "https://itch.io/tunic"))
    }

    @Test fun everyBundledLinkIsAProductPage() {
        for (r in recipes) for (l in r.storeLinks) assertTrue("${r.id}: ${l.url}", l.store.isProduct(l.url.toHttpUrl()))
        for (slug in bundled.gog.values) assertTrue(slug, Shop.GOG.isProduct("https://www.gog.com/en/game/$slug".toHttpUrl()))
        for (url in bundled.itch.values) assertTrue(url, Shop.ITCH.isProduct(url.toHttpUrl()))
        val known = recipes.flatMap { it.steamAppIds }.toSet()
        assertEquals("ids without a recipe: run tools/store_links.py", emptySet<Int>(), bundled.gone + bundled.gog.keys + bundled.itch.keys - known)
    }

    @Test fun androidEditionsAreToldApart() {
        assertEquals("Android", Shop.GOOGLE_PLAY.label)
        assertEquals(setOf(Shop.GOOGLE_PLAY, Shop.AMAZON), Shop.entries.filter { it.android }.toSet())
    }
}
