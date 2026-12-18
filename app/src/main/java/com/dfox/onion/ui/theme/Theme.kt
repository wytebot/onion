package com.dfox.onion.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Palette carried over from the web build's CSS variables. */
object OnionColors {
    val Bg = Color(0xFF000000)
    val Surface = Color(0xFF0E0E10)
    val Surface2 = Color(0xFF151518)
    val Surface3 = Color(0xFF202024)
    val Border = Color(0xFF29292E)
    val BorderStrong = Color(0xFF3A3A42)
    val Text = Color(0xFFF2EEF2)
    val Text2 = Color(0xFFA0A7B6)
    val Text3 = Color(0xFF6B7280)
    val Accent = Color(0xFFCD59D5)
    val AccentInk = Color(0xFFBD4CC2)
    val AccentSoft = Color(0x29CD59D5)
    val Danger = Color(0xFFFF3B30)
    val Rec = Color(0xFFFF1A00)
    val Ok = Color(0xFF3ECF8E)
    val TrackColors = listOf(
        Color(0xFFE595C3), Color(0xFFAF60D7), Color(0xFFF5A742),
        Color(0xFF3ECF8E), Color(0xFFF2709C), Color(0xFFA9B4C7),
    )
}

private val scheme = darkColorScheme(
    primary = OnionColors.AccentInk,
    onPrimary = Color.White,
    secondary = OnionColors.Accent,
    background = OnionColors.Bg,
    onBackground = OnionColors.Text,
    surface = OnionColors.Surface,
    onSurface = OnionColors.Text,
    surfaceVariant = OnionColors.Surface2,
    onSurfaceVariant = OnionColors.Text2,
    outline = OnionColors.Border,
    error = OnionColors.Danger,
)

val OnionShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
)

private val base = Typography()
val OnionTypography = Typography(
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold, fontSize = 26.sp),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    bodyMedium = base.bodyMedium.copy(color = OnionColors.Text),
    labelSmall = TextStyle(fontSize = 11.sp, color = OnionColors.Text2),
)

@Composable
fun OnionTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, shapes = OnionShapes, typography = OnionTypography, content = content)
}
