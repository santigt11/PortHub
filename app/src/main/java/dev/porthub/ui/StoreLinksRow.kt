package dev.porthub.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.porthub.R
import dev.porthub.store.Shop
import dev.porthub.store.StoreLink

/** How many shops are in view before the rest fold behind "+2 more". */
private const val IN_VIEW = 3

private val LinkCorner = RoundedCornerShape(8.dp)

/**
 * "Stores: Steam GOG Android": where the game is sold, in one quiet line under its name. Nothing when no page is known.
 * The links are lower than a finger; Compose takes a touch up to 48dp around them.
 */
@Composable
internal fun StoreLinksRow(links: List<StoreLink>) {
    if (links.isEmpty()) return
    val ctx = LocalContext.current
    var all by rememberSaveable(links) { mutableStateOf(false) }
    // "+2 more" makes room for the links it stood for: the first of them takes over the controller's focus.
    val next = remember { FocusRequester() }
    LaunchedEffect(all) { if (all) runCatching { next.requestFocus() } }
    val shown = if (all) links else links.take(IN_VIEW)
    FlowRow(Modifier.padding(start = 4.dp), Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Word("Stores:", PanelColors.subtle, Modifier.padding(end = 4.dp))
        shown.forEachIndexed { i, link ->
            Row(
                (if (all && i == IN_VIEW) Modifier.focusRequester(next) else Modifier).focusRing(LinkCorner)
                    .clickable(role = Role.Button) {
                        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url))) }
                        catch (e: ActivityNotFoundException) { Toast.makeText(ctx, "No browser on this device can open the page.", Toast.LENGTH_LONG).show() }
                    }
                    .clearAndSetSemantics { contentDescription = spoken(link.store) }
                    .heightIn(min = 28.dp).padding(horizontal = 6.dp),
                Arrangement.spacedBy(5.dp), Alignment.CenterVertically,
            ) {
                ShopIcon(link.store)
                Word(link.store.label, Color.White.copy(alpha = 0.86f))
            }
        }
        if (shown.size < links.size) Word(
            "+${links.size - shown.size} more", MaterialTheme.colorScheme.primary,
            Modifier.focusRing(LinkCorner).clickable(role = Role.Button) { all = true }.padding(horizontal = 6.dp, vertical = 5.dp),
        )
        Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.padding(start = 2.dp).size(13.dp), tint = PanelColors.subtle)
    }
}

/** What a screen reader says: which edition it is, and that it leaves PortHub. */
private fun spoken(shop: Shop) = when (shop) {
    Shop.GOOGLE_PLAY -> "Official Android version on Google Play"
    Shop.AMAZON -> "Official Android version on Amazon"
    Shop.SITE -> "The game's official site"
    else -> "PC version on ${shop.label}"
} + ", opens a web page"

@Composable
private fun Word(text: String, color: Color, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = color, maxLines = 1)

@Composable
private fun ShopIcon(shop: Shop) {
    val size = Modifier.size(15.dp)
    val tint = Color.White.copy(alpha = 0.86f)
    when (shop) {
        Shop.STEAM -> Icon(painterResource(R.drawable.logo_steam), null, size, tint)
        Shop.GOG -> Icon(painterResource(R.drawable.logo_gog), null, size, tint)
        Shop.GOOGLE_PLAY -> Icon(painterResource(R.drawable.logo_android), null, size, tint)
        Shop.ITCH, Shop.AMAZON -> Icon(Icons.Outlined.Storefront, null, size, tint)
        Shop.SITE -> Icon(Icons.Outlined.Language, null, size, tint)
    }
}
