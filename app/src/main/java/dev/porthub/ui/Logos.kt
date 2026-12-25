package dev.porthub.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.porthub.R
import dev.porthub.builds.Platform
import dev.porthub.ports.Recipe
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import dev.porthub.store.Systems

/** A logo standing in for a word; [name] is what a screen reader says. Artwork: Simple Icons (CC0). */
internal class Logo(@DrawableRes val art: Int, val name: String)

internal fun logoOf(store: Store): Logo? = when (store) {
    Store.STEAM -> Logo(R.drawable.logo_steam, "Steam")
    Store.GOG -> Logo(R.drawable.logo_gog, "GOG")
    Store.EPIC -> Logo(R.drawable.logo_epic, "Epic Games")
    Store.BACKUP -> null
}

internal fun logoOf(platform: Platform): Logo = when (platform) {
    Platform.WINDOWS -> Logo(R.drawable.logo_windows, "Windows version")
    Platform.LINUX -> Logo(R.drawable.logo_linux, "Linux version")
    Platform.MACOS -> Logo(R.drawable.logo_apple, "Mac version")
}

/** What runs the game. PortHub's Hades runner has no logo of its own, and Godot's isn't in the app yet. */
internal fun runnerLogo(recipe: Recipe): Logo? = when {
    recipe.macos != null -> Logo(R.drawable.logo_apple, runsOn(recipe))
    recipe.unity != null -> Logo(R.drawable.logo_unity, runsOn(recipe))
    recipe.hadesAudio != null || recipe.keepDriving != null || recipe.itb != null || recipe.godot != null -> null
    else -> Logo(R.drawable.logo_android, runsOn(recipe))
}

/** Only consoles whose logo names that very console: Xbox 360 and the first PlayStation would look like their relatives. */
private fun consoleArt(code: String?): Int? = when (code) {
    "xbox" -> R.drawable.logo_xbox
    "ps2" -> R.drawable.logo_ps2
    "ps4" -> R.drawable.logo_ps4
    "vita" -> R.drawable.logo_vita
    "switch" -> R.drawable.logo_switch
    "gc" -> R.drawable.logo_gamecube
    "wii" -> R.drawable.logo_wii
    "wiiu" -> R.drawable.logo_wiiu
    "3ds" -> R.drawable.logo_n3ds
    else -> null
}

@Composable
internal fun LogoMark(logo: Logo, modifier: Modifier = Modifier, size: Dp = 18.dp, tint: Color = Color.White) =
    Icon(painterResource(logo.art), logo.name, modifier.size(size), tint = tint)

/** A console, by its logo or its short name. */
@Composable
internal fun ConsoleMark(code: String?, tint: Color = Color.White) {
    val art = consoleArt(code)
    if (art != null) LogoMark(Logo(art, Systems.label(code)), size = 20.dp, tint = tint)
    else Text(Systems.label(code), style = MaterialTheme.typography.bodyMedium, color = tint)
}

@Composable
internal fun RunnerMark(recipe: Recipe, tint: Color = Color.White) {
    val logo = runnerLogo(recipe)
    if (logo != null) LogoMark(logo, tint = tint) else Text(runsOn(recipe), style = MaterialTheme.typography.bodyMedium, color = tint)
}

/** Where the game comes from, and which version of it the port uses. */
@Composable
internal fun SourceMarks(game: LibraryGame, recipe: Recipe?, tint: Color = Color.White) =
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val store = logoOf(game.store)
        if (store == null) ConsoleMark(game.meta["system"], tint)
        else {
            LogoMark(store, tint = tint)
            recipe?.let { LogoMark(logoOf(it.platform), tint = tint) }
        }
    }
