package dev.porthub.ui

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.darkColorScheme
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.Typography

private val Colors = darkColorScheme(
    primary = Color(0xFFBD91FF),
    onPrimary = Color(0xFF1B092D),
    secondary = Color(0xFFA4D007),
    background = Color(0xFF0C0C10),
    surface = Color(0xFF17171E),
    surfaceVariant = Color(0xFF26252F),
    onSurfaceVariant = Color(0xFFC0BDCF),
    // Warnings are amber and failures red; blue ([PanelColors.notice]) only informs.
    tertiary = Color(0xFFEFBD65),
    error = Color(0xFFEF929F),
)

/**
 * No focus highlight from Material: it's painted over the thing itself, so it washes out artwork and text. What the D-pad is on is shown
 * by [focusRing], or [focusTint] in menus, and everything that can be pressed needs one of them.
 */
@OptIn(ExperimentalMaterial3Api::class)
private val HandheldRipple = RippleConfiguration(
    color = Color(0xFFD3B5FF),
    rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0f, hoveredAlpha = 0.08f, pressedAlpha = 0.16f),
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PortHubTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Colors, typography = Type) {
    val room = with(LocalDensity.current) { RingRoom.toPx() }
    CompositionLocalProvider(
        LocalRippleConfiguration provides HandheldRipple, LocalBringIntoViewSpec provides remember(room) { RingScroll(room) }, content = content,
    )
}

/**
 * The app's text sizes: 24 for a page's title, 20 for what a page or panel is about, 18 for a section ([SectionStyle]), 16 for cards and
 * text to read, 14 for the lines under them, and 12 for small print. Nothing is smaller, and lines are about 1.5 times the size apart.
 */
private val Type = Typography().run {
    fun TextStyle.of(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = copy(fontSize = size.sp, lineHeight = line.sp, letterSpacing = 0.sp, fontWeight = weight)
    copy(
        headlineMedium = headlineMedium.of(24, 32, FontWeight.SemiBold), headlineSmall = headlineSmall.of(24, 32, FontWeight.SemiBold),
        titleLarge = titleLarge.of(20, 28, FontWeight.SemiBold), titleMedium = titleMedium.of(16, 24, FontWeight.SemiBold), titleSmall = titleSmall.of(14, 20, FontWeight.Medium),
        bodyLarge = bodyLarge.of(16, 24), bodyMedium = bodyMedium.of(14, 21), bodySmall = bodySmall.of(12, 18),
        labelLarge = labelLarge.of(14, 20, FontWeight.Medium), labelMedium = labelMedium.of(12, 16, FontWeight.Medium), labelSmall = labelSmall.of(12, 16, FontWeight.Medium),
    )
}

/** A heading over part of a page. */
internal val SectionStyle: TextStyle @Composable get() = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp, lineHeight = 26.sp)

/** Distances and sizes the screens share (V4 design, page 2). Text wraps or scrolls; controls never get smaller than [touch]. */
internal object Dim {
    val gap = 12.dp
    val gutter = 24.dp
    val portrait = 20.dp
    val touch = 48.dp
    val primary = 56.dp
    val row = 60.dp
    /** The widest a column of text or settings gets. */
    val column = 840.dp
}

/** Buttons, art and panels all have the same corners. */
internal val Corner = RoundedCornerShape(12.dp)
