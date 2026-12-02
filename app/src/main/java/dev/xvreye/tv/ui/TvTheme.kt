package dev.xvreye.tv.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.tv.material3.Border
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

/** TV screens are dark: high contrast survives badly calibrated panels and a dark room. */
val Ink = Color(0xFF0E1116)
val Accent = Color(0xFF8AB4F8)

/** Keep content out of the overscan area: 48 dp at the sides, 27 dp top and bottom (Android TV design guidance for 1080p). */
val ScreenPadding = PaddingValues(horizontal = 48.dp, vertical = 27.dp)

/** The same ring on every focusable card, so the focused item is obvious from the sofa. */
val FocusRing = Border(BorderStroke(4.dp, Color.White))

@Composable
fun TvTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Ink, surface = Color(0xFF1B2028), onSurface = Color(0xFFE8EAED), onSurfaceVariant = Color(0xFFB8BEC8))) {
        CompositionLocalProvider(LocalContentColor provides Color(0xFFE8EAED)) { Box(Modifier.fillMaxSize().background(Ink)) { content() } }
    }
}

/** Channels learned at the last login, per recorder id. */
object ChannelCounts { val byDevice = mutableMapOf<String, Int>() }

/** Which channels keep a sub-stream recording (empty = unknown, assume yes). */
object SubInfo { val byDevice = mutableMapOf<String, BooleanArray>() }
