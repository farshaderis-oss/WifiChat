package com.wifichat.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BgDark = Color(0xFF0B0F17)
val SurfaceDark = Color(0xFF131A26)
val SurfaceElevatedDark = Color(0xFF1B2434)
val BorderDark = Color(0xFF2B364B)
val TextPrimaryDark = Color(0xFFF3F6FC)
val TextSecondaryDark = Color(0xFF9FB0CC)

val OutgoingBubbleDark = Color(0xFF0E3A2F)
val OutgoingBorderDark = Color(0xFF10B981)
val IncomingBubbleDark = Color(0xFF182235)
val IncomingBorderDark = Color(0xFF38BDF8)

val UploadCardDark = Color(0xFF0C352B)
val DownloadCardDark = Color(0xFF132C4A)

val AccentEmerald = Color(0xFF10B981)
val AccentBlue = Color(0xFF38BDF8)
val AccentDanger = Color(0xFFEF4444)
val AccentAmber = Color(0xFFF59E0B)

private val DarkColors = darkColorScheme(
    primary = AccentEmerald,
    onPrimary = Color(0xFF052E1E),
    secondary = AccentBlue,
    onSecondary = Color(0xFF062536),
    background = BgDark,
    onBackground = TextPrimaryDark,
    surface = SurfaceDark,
    onSurface = TextPrimaryDark,
    surfaceVariant = SurfaceElevatedDark,
    onSurfaceVariant = TextSecondaryDark,
    error = AccentDanger,
    onError = Color.White,
    outline = BorderDark
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF047857),
    onPrimary = Color.White,
    secondary = Color(0xFF0369A1),
    onSecondary = Color.White,
    background = Color(0xFFF1F5F9),
    onBackground = Color(0xFF0F172A),
    surface = Color.White,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF334155),
    error = Color(0xFFB91C1C),
    onError = Color.White,
    outline = Color(0xFFCBD5E1)
)

@Composable
fun WIFIChatTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
