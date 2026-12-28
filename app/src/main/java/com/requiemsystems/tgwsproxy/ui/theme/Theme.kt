package com.requiemsystems.tgwsproxy.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * Material 3 Expressive Typography:
 * - Clear hierarchy from size and contrast (weights 400 / 500 / 600)
 * - Crisp legibility on deepened light and dark surfaces
 */
val ExpressiveTypography = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium, fontSize = 44.sp, lineHeight = 48.sp, letterSpacing = (-0.5).sp),
    displayMedium = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium, fontSize = 36.sp, lineHeight = 40.sp, letterSpacing = (-0.25).sp),
    displaySmall = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 32.sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.1.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 16.sp, letterSpacing = 0.15.sp)
)

/**
 * Nested Material 3 Expressive shape scale (4dp multiples: 8 -> 12 -> 16 -> 24 -> 28).
 */
val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

// ─── Palette 1: Graphite Signal (Cobalt Blue) ───
private val GraphiteLight = lightColorScheme(
    primary = Color(0xFF1A5ED8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD0E2FF),
    onPrimaryContainer = Color(0xFF061E4F),
    secondary = Color(0xFF474A57),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDADDE6),
    onSecondaryContainer = Color(0xFF14161D),
    tertiary = Color(0xFF0C6882),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFC8E9F7),
    onTertiaryContainer = Color(0xFF052736),
    background = Color(0xFFE5E8EE),
    onBackground = Color(0xFF101217),
    surface = Color(0xFFE5E8EE),
    onSurface = Color(0xFF101217),
    surfaceVariant = Color(0xFFD1D5DF),
    onSurfaceVariant = Color(0xFF343844),
    surfaceContainerLowest = Color(0xFFECEEF3),
    surfaceContainerLow = Color(0xFFE3E6ED),
    surfaceContainer = Color(0xFFDAE0E9),
    surfaceContainerHigh = Color(0xFFD0D6E2),
    surfaceContainerHighest = Color(0xFFC5CCD9),
    outline = Color(0xFF565B6A),
    outlineVariant = Color(0xFFB5BCCB)
)

private val GraphiteDark = darkColorScheme(
    primary = Color(0xFF82BFFF),
    onPrimary = Color(0xFF081A33),
    primaryContainer = Color(0xFF1E375C),
    onPrimaryContainer = Color(0xFFE4EFFF),
    secondary = Color(0xFFB3B6C2),
    onSecondary = Color(0xFF16181D),
    secondaryContainer = Color(0xFF282A31),
    onSecondaryContainer = Color(0xFFF2F3F7),
    tertiary = Color(0xFF66EED9),
    onTertiary = Color(0xFF032928),
    tertiaryContainer = Color(0xFF19393A),
    onTertiaryContainer = Color(0xFFD4FDF4),
    background = Color(0xFF111215),
    onBackground = Color(0xFFF2F3F7),
    surface = Color(0xFF111215),
    onSurface = Color(0xFFF2F3F7),
    surfaceVariant = Color(0xFF282A30),
    onSurfaceVariant = Color(0xFFB6B9C4),
    surfaceContainerLowest = Color(0xFF0C0D10),
    surfaceContainerLow = Color(0xFF17181C),
    surfaceContainer = Color(0xFF1D1F25),
    surfaceContainerHigh = Color(0xFF25282F),
    surfaceContainerHighest = Color(0xFF2E323B),
    outline = Color(0xFF828794),
    outlineVariant = Color(0xFF393D47)
)

// ─── Palette 2: Ocean (Deep Sky Blue) ───
private val OceanLight = lightColorScheme(
    primary = Color(0xFF026099),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC6E7FC),
    onPrimaryContainer = Color(0xFF042238),
    secondary = Color(0xFF3E4E63),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD1DCE8),
    onSecondaryContainer = Color(0xFF0D1724),
    tertiary = Color(0xFF0C6B63),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFBCEFE6),
    onTertiaryContainer = Color(0xFF032624),
    background = Color(0xFFE1E8F0),
    onBackground = Color(0xFF0D1420),
    surface = Color(0xFFE1E8F0),
    onSurface = Color(0xFF0D1420),
    surfaceVariant = Color(0xFFCCD7E4),
    onSurfaceVariant = Color(0xFF2F3B4D),
    surfaceContainerLowest = Color(0xFFE9EFF5),
    surfaceContainerLow = Color(0xFFDFE7F0),
    surfaceContainer = Color(0xFFD5DFEA),
    surfaceContainerHigh = Color(0xFFCAD6E4),
    surfaceContainerHighest = Color(0xFFBFCDDD),
    outline = Color(0xFF4F5D72),
    outlineVariant = Color(0xFFADBBD0)
)

private val OceanDark = darkColorScheme(
    primary = Color(0xFF84D7FF),
    onPrimary = Color(0xFF06273E),
    primaryContainer = Color(0xFF163D57),
    onPrimaryContainer = Color(0xFFE6F5FF),
    secondary = Color(0xFFAEC0D4),
    onSecondary = Color(0xFF121C29),
    secondaryContainer = Color(0xFF1E2B3D),
    onSecondaryContainer = Color(0xFFE9EFF7),
    tertiary = Color(0xFF66EED9),
    onTertiary = Color(0xFF032827),
    tertiaryContainer = Color(0xFF134E4A),
    onTertiaryContainer = Color(0xFFD4FDF4),
    background = Color(0xFF0B1016),
    onBackground = Color(0xFFF0F4FA),
    surface = Color(0xFF0B1016),
    onSurface = Color(0xFFF0F4FA),
    surfaceVariant = Color(0xFF1F2937),
    onSurfaceVariant = Color(0xFFB3BCCB),
    surfaceContainerLowest = Color(0xFF070B10),
    surfaceContainerLow = Color(0xFF111720),
    surfaceContainer = Color(0xFF17202C),
    surfaceContainerHigh = Color(0xFF1F2A39),
    surfaceContainerHighest = Color(0xFF283547),
    outline = Color(0xFF838FA6),
    outlineVariant = Color(0xFF364254)
)

// ─── Palette 3: Teal (Cyan-Teal) ───
private val TealLight = lightColorScheme(
    primary = Color(0xFF0A665E),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFBCEBE4),
    onPrimaryContainer = Color(0xFF022622),
    secondary = Color(0xFF3E5250),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCEE0DD),
    onSecondaryContainer = Color(0xFF0E1C1B),
    tertiary = Color(0xFF1D5C8C),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCBE4FA),
    onTertiaryContainer = Color(0xFF06223A),
    background = Color(0xFFE0E9E7),
    onBackground = Color(0xFF0D1716),
    surface = Color(0xFFE0E9E7),
    onSurface = Color(0xFF0D1716),
    surfaceVariant = Color(0xFFC9D9D6),
    onSurfaceVariant = Color(0xFF2D3E3C),
    surfaceContainerLowest = Color(0xFFE9F0EE),
    surfaceContainerLow = Color(0xFFDFE8E6),
    surfaceContainer = Color(0xFFD4E0DD),
    surfaceContainerHigh = Color(0xFFC8D7D4),
    surfaceContainerHighest = Color(0xFFBCCEC9),
    outline = Color(0xFF4B5F5C),
    outlineVariant = Color(0xFFAABEB9)
)

private val TealDark = darkColorScheme(
    primary = Color(0xFF5EEAD4),
    onPrimary = Color(0xFF032824),
    primaryContainer = Color(0xFF124641),
    onPrimaryContainer = Color(0xFFD5FBF3),
    secondary = Color(0xFFA6C0BC),
    onSecondary = Color(0xFF12211F),
    secondaryContainer = Color(0xFF1F312F),
    onSecondaryContainer = Color(0xFFE5F0EE),
    tertiary = Color(0xFF8CCBF9),
    onTertiary = Color(0xFF07253C),
    tertiaryContainer = Color(0xFF1A405E),
    onTertiaryContainer = Color(0xFFE2F1FD),
    background = Color(0xFF0C1312),
    onBackground = Color(0xFFEDF4F3),
    surface = Color(0xFF0C1312),
    onSurface = Color(0xFFEDF4F3),
    surfaceVariant = Color(0xFF1F2B2A),
    onSurfaceVariant = Color(0xFFAEC0BD),
    surfaceContainerLowest = Color(0xFF080E0D),
    surfaceContainerLow = Color(0xFF121B1A),
    surfaceContainer = Color(0xFF182322),
    surfaceContainerHigh = Color(0xFF202E2C),
    surfaceContainerHighest = Color(0xFF293A37),
    outline = Color(0xFF7D928E),
    outlineVariant = Color(0xFF334744)
)

// ─── Palette 4: Sage (Forest Green) ───
private val ForestLight = lightColorScheme(
    primary = Color(0xFF215E42),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC3EAD1),
    onPrimaryContainer = Color(0xFF051C12),
    secondary = Color(0xFF425247),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD1DFD5),
    onSecondaryContainer = Color(0xFF101B14),
    tertiary = Color(0xFF2C5B6E),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFC9E6F2),
    onTertiaryContainer = Color(0xFF07212B),
    background = Color(0xFFE2EAE4),
    onBackground = Color(0xFF101712),
    surface = Color(0xFFE2EAE4),
    onSurface = Color(0xFF101712),
    surfaceVariant = Color(0xFFCCD9D0),
    onSurfaceVariant = Color(0xFF313F35),
    surfaceContainerLowest = Color(0xFFEAF0EC),
    surfaceContainerLow = Color(0xFFE0E8E2),
    surfaceContainer = Color(0xFFD6E0D9),
    surfaceContainerHigh = Color(0xFFCAD7CE),
    surfaceContainerHighest = Color(0xFFBECEC3),
    outline = Color(0xFF4E6053),
    outlineVariant = Color(0xFFAEC1B4)
)

private val ForestDark = darkColorScheme(
    primary = Color(0xFF7AD1A5),
    onPrimary = Color(0xFF061B12),
    primaryContainer = Color(0xFF1B4734),
    onPrimaryContainer = Color(0xFFE0F8E5),
    secondary = Color(0xFFAFC2B4),
    onSecondary = Color(0xFF16221A),
    secondaryContainer = Color(0xFF243329),
    onSecondaryContainer = Color(0xFFEBF2ED),
    tertiary = Color(0xFF93D1ED),
    onTertiary = Color(0xFF092534),
    tertiaryContainer = Color(0xFF1F4557),
    onTertiaryContainer = Color(0xFFE0F3FA),
    background = Color(0xFF0F1410),
    onBackground = Color(0xFFEEF3EF),
    surface = Color(0xFF0F1410),
    onSurface = Color(0xFFEEF3EF),
    surfaceVariant = Color(0xFF232C26),
    onSurfaceVariant = Color(0xFFAEBCB2),
    surfaceContainerLowest = Color(0xFF0B0F0C),
    surfaceContainerLow = Color(0xFF161C18),
    surfaceContainer = Color(0xFF1D241F),
    surfaceContainerHigh = Color(0xFF252E27),
    surfaceContainerHighest = Color(0xFF2E3831),
    outline = Color(0xFF819186),
    outlineVariant = Color(0xFF38473C)
)

// ─── Palette 5: Violet (Material Deep Violet) ───
private val VioletLight = lightColorScheme(
    primary = Color(0xFF5B2BC4),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE2D7FD),
    onPrimaryContainer = Color(0xFF1C054F),
    secondary = Color(0xFF4E4761),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDDD8EA),
    onSecondaryContainer = Color(0xFF181424),
    tertiary = Color(0xFF8C2A6B),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF6D2E8),
    onTertiaryContainer = Color(0xFF350825),
    background = Color(0xFFE6E4EF),
    onBackground = Color(0xFF14121C),
    surface = Color(0xFFE6E4EF),
    onSurface = Color(0xFF14121C),
    surfaceVariant = Color(0xFFD5D1E4),
    onSurfaceVariant = Color(0xFF39344A),
    surfaceContainerLowest = Color(0xFFEEEEF5),
    surfaceContainerLow = Color(0xFFE5E2EE),
    surfaceContainer = Color(0xFFDBD7E7),
    surfaceContainerHigh = Color(0xFFD0CBDF),
    surfaceContainerHighest = Color(0xFFC4BED6),
    outline = Color(0xFF59536D),
    outlineVariant = Color(0xFFB7B0CB)
)

private val VioletDark = darkColorScheme(
    primary = Color(0xFFCBB8FF),
    onPrimary = Color(0xFF250966),
    primaryContainer = Color(0xFF3F2385),
    onPrimaryContainer = Color(0xFFF0E8FF),
    secondary = Color(0xFFBDB6D1),
    onSecondary = Color(0xFF201A30),
    secondaryContainer = Color(0xFF2E293E),
    onSecondaryContainer = Color(0xFFEFEBF9),
    tertiary = Color(0xFFF6B0DA),
    onTertiary = Color(0xFF440B2F),
    tertiaryContainer = Color(0xFF5E2046),
    onTertiaryContainer = Color(0xFFFDE6F3),
    background = Color(0xFF121018),
    onBackground = Color(0xFFF2EFFA),
    surface = Color(0xFF121018),
    onSurface = Color(0xFFF2EFFA),
    surfaceVariant = Color(0xFF282435),
    onSurfaceVariant = Color(0xFFBEB7D1),
    surfaceContainerLowest = Color(0xFF0D0B12),
    surfaceContainerLow = Color(0xFF181621),
    surfaceContainer = Color(0xFF1F1C2A),
    surfaceContainerHigh = Color(0xFF282435),
    surfaceContainerHighest = Color(0xFF322D41),
    outline = Color(0xFF8C84A3),
    outlineVariant = Color(0xFF3F3952)
)

// ─── Palette 6: Plum (Magenta Berry) ───
private val PlumLight = lightColorScheme(
    primary = Color(0xFF8E1B9B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF2CEFA),
    onPrimaryContainer = Color(0xFF33023B),
    secondary = Color(0xFF57445A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE5D7E8),
    onSecondaryContainer = Color(0xFF1F1321),
    tertiary = Color(0xFF9C354D),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFAD3DC),
    onTertiaryContainer = Color(0xFF3B0917),
    background = Color(0xFFEBE4EE),
    onBackground = Color(0xFF18111B),
    surface = Color(0xFFEBE4EE),
    onSurface = Color(0xFF18111B),
    surfaceVariant = Color(0xFFDCD1E0),
    onSurfaceVariant = Color(0xFF423246),
    surfaceContainerLowest = Color(0xFFF1ECF3),
    surfaceContainerLow = Color(0xFFE9E2EC),
    surfaceContainer = Color(0xFFE0D7E5),
    surfaceContainerHigh = Color(0xFFD5CADC),
    surfaceContainerHighest = Color(0xFFC9BCD2),
    outline = Color(0xFF645168),
    outlineVariant = Color(0xFFC2B2C8)
)

private val PlumDark = darkColorScheme(
    primary = Color(0xFFEEAFFF),
    onPrimary = Color(0xFF43044B),
    primaryContainer = Color(0xFF631A6D),
    onPrimaryContainer = Color(0xFFFCEBFF),
    secondary = Color(0xFFCFB8D3),
    onSecondary = Color(0xFF28192B),
    secondaryContainer = Color(0xFF37273A),
    onSecondaryContainer = Color(0xFFF5EBF7),
    tertiary = Color(0xFFFFB2C2),
    onTertiary = Color(0xFF4A0D1E),
    tertiaryContainer = Color(0xFF692033),
    onTertiaryContainer = Color(0xFFFFE8ED),
    background = Color(0xFF151017),
    onBackground = Color(0xFFF5EEF7),
    surface = Color(0xFF151017),
    onSurface = Color(0xFFF5EEF7),
    surfaceVariant = Color(0xFF2E2432),
    onSurfaceVariant = Color(0xFFCBB9CF),
    surfaceContainerLowest = Color(0xFF0F0B11),
    surfaceContainerLow = Color(0xFF1B151E),
    surfaceContainer = Color(0xFF231B26),
    surfaceContainerHigh = Color(0xFF2C2230),
    surfaceContainerHighest = Color(0xFF362B3C),
    outline = Color(0xFF98849D),
    outlineVariant = Color(0xFF48384D)
)

// ─── Palette 7: Crimson (Material Ruby Rose) ───
private val CrimsonLight = lightColorScheme(
    primary = Color(0xFFAC163B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFCD3DC),
    onPrimaryContainer = Color(0xFF3D0313),
    secondary = Color(0xFF5A454A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE8D8DC),
    onSecondaryContainer = Color(0xFF211317),
    tertiary = Color(0xFF8C4E19),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF8DFC8),
    onTertiaryContainer = Color(0xFF321802),
    background = Color(0xFFECE5E7),
    onBackground = Color(0xFF1B1114),
    surface = Color(0xFFECE5E7),
    onSurface = Color(0xFF1B1114),
    surfaceVariant = Color(0xFFDFD2D6),
    onSurfaceVariant = Color(0xFF453438),
    surfaceContainerLowest = Color(0xFFF2ECEE),
    surfaceContainerLow = Color(0xFFEAE2E5),
    surfaceContainer = Color(0xFFE1D8DB),
    surfaceContainerHigh = Color(0xFFD7CCD0),
    surfaceContainerHighest = Color(0xFFCCBEC3),
    outline = Color(0xFF685358),
    outlineVariant = Color(0xFFC4B3B8)
)

private val CrimsonDark = darkColorScheme(
    primary = Color(0xFFFFAFBE),
    onPrimary = Color(0xFF4D0619),
    primaryContainer = Color(0xFF701830),
    onPrimaryContainer = Color(0xFFFFE9EE),
    secondary = Color(0xFFD5BAC0),
    onSecondary = Color(0xFF2B191E),
    secondaryContainer = Color(0xFF3B282D),
    onSecondaryContainer = Color(0xFFF9ECEF),
    tertiary = Color(0xFFF5C18E),
    onTertiary = Color(0xFF3E1F05),
    tertiaryContainer = Color(0xFF5A3412),
    onTertiaryContainer = Color(0xFFFEEEDB),
    background = Color(0xFF161012),
    onBackground = Color(0xFFF7EFF1),
    surface = Color(0xFF161012),
    onSurface = Color(0xFFF7EFF1),
    surfaceVariant = Color(0xFF312428),
    onSurfaceVariant = Color(0xFFD0B9BF),
    surfaceContainerLowest = Color(0xFF100B0D),
    surfaceContainerLow = Color(0xFF1D1618),
    surfaceContainer = Color(0xFF251C1F),
    surfaceContainerHigh = Color(0xFF2F2427),
    surfaceContainerHighest = Color(0xFF3A2D31),
    outline = Color(0xFF9E858C),
    outlineVariant = Color(0xFF4D3A3F)
)

// ─── Palette 8: Warm Stone / Amber ───
private val WarmLight = lightColorScheme(
    primary = Color(0xFF9F4705),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFBE1B4),
    onPrimaryContainer = Color(0xFF361401),
    secondary = Color(0xFF544B40),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE3DBD0),
    onSecondaryContainer = Color(0xFF1C1712),
    tertiary = Color(0xFF3D6144),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCFE8D3),
    onTertiaryContainer = Color(0xFF0A220E),
    background = Color(0xFFEAE6DF),
    onBackground = Color(0xFF181410),
    surface = Color(0xFFEAE6DF),
    onSurface = Color(0xFF181410),
    surfaceVariant = Color(0xFFDDD5C9),
    onSurfaceVariant = Color(0xFF423A30),
    surfaceContainerLowest = Color(0xFFF1EDE7),
    surfaceContainerLow = Color(0xFFE8E3DB),
    surfaceContainer = Color(0xFFDFD9CF),
    surfaceContainerHigh = Color(0xFFD5CDC2),
    surfaceContainerHighest = Color(0xFFC9C0B3),
    outline = Color(0xFF635A4E),
    outlineVariant = Color(0xFFC0B6A7)
)

private val WarmDark = darkColorScheme(
    primary = Color(0xFFF8BE77),
    onPrimary = Color(0xFF381B03),
    primaryContainer = Color(0xFF543314),
    onPrimaryContainer = Color(0xFFFFF4D9),
    secondary = Color(0xFFB8B0A4),
    onSecondary = Color(0xFF221E18),
    secondaryContainer = Color(0xFF2E2A24),
    onSecondaryContainer = Color(0xFFF3EDE3),
    tertiary = Color(0xFF94CCA5),
    onTertiary = Color(0xFF0C2615),
    tertiaryContainer = Color(0xFF1F422B),
    onTertiaryContainer = Color(0xFFE4F4E7),
    background = Color(0xFF131210),
    onBackground = Color(0xFFF3EDE3),
    surface = Color(0xFF131210),
    onSurface = Color(0xFFF3EDE3),
    surfaceVariant = Color(0xFF2B2823),
    onSurfaceVariant = Color(0xFFB8B0A4),
    surfaceContainerLowest = Color(0xFF0E0D0B),
    surfaceContainerLow = Color(0xFF1A1815),
    surfaceContainer = Color(0xFF211F1B),
    surfaceContainerHigh = Color(0xFF292621),
    surfaceContainerHighest = Color(0xFF332F29),
    outline = Color(0xFF8F887D),
    outlineVariant = Color(0xFF423D36)
)

object PalettePreviewColors {
    val indigo = Color(0xFF1A5ED8)
    val ocean = Color(0xFF026099)
    val teal = Color(0xFF0A665E)
    val forest = Color(0xFF215E42)
    val violet = Color(0xFF5B2BC4)
    val plum = Color(0xFF8E1B9B)
    val crimson = Color(0xFFAC163B)
    val espresso = Color(0xFF9F4705)
}

/**
 * High-contrast semantic indicators tuned for deepened light and dark surfaces.
 */
object SemanticColors {
    val positiveDark = Color(0xFF57D497)
    val positiveLight = Color(0xFF127A3A)
    val warningDark = Color(0xFFF0B446)
    val warningLight = Color(0xFFAC5106)
    val negativeDark = Color(0xFFFF5E63)
    val negativeLight = Color(0xFFB91C1C)
}

private fun resolvePalette(palette: String, isDark: Boolean): ColorScheme = when (palette) {
    "ocean" -> if (isDark) OceanDark else OceanLight
    "teal" -> if (isDark) TealDark else TealLight
    "forest" -> if (isDark) ForestDark else ForestLight
    "violet" -> if (isDark) VioletDark else VioletLight
    "plum" -> if (isDark) PlumDark else PlumLight
    "crimson" -> if (isDark) CrimsonDark else CrimsonLight
    "espresso" -> if (isDark) WarmDark else WarmLight
    else -> if (isDark) GraphiteDark else GraphiteLight
}

/**
 * Applies eye-friendly light-mode dimming (eliminating blinding pure-white glare on OLED displays,
 * including Android 12+ dynamic Material You) and strengthens tonal container & accent contrast
 * across both light and dark schemes.
 */
private fun tuneColorScheme(base: ColorScheme, isDark: Boolean, isDynamic: Boolean): ColorScheme {
    if (isDark) {
        val darkCardLift = if (isDynamic) 0.05f else 0.02f
        val darkHighLift = if (isDynamic) 0.09f else 0.03f
        return base.copy(
            primary = lerp(base.primary, Color.White, if (isDynamic) 0.08f else 0.03f),
            primaryContainer = lerp(base.primaryContainer, base.primary, if (isDynamic) 0.14f else 0.05f),
            secondaryContainer = lerp(base.secondaryContainer, base.secondary, if (isDynamic) 0.12f else 0.04f),
            tertiaryContainer = lerp(base.tertiaryContainer, base.tertiary, if (isDynamic) 0.12f else 0.04f),
            surfaceContainer = lerp(base.surfaceContainer, base.onSurface, darkCardLift),
            surfaceContainerHigh = lerp(base.surfaceContainerHigh, base.onSurface, darkHighLift),
            surfaceContainerHighest = lerp(base.surfaceContainerHighest, base.onSurface, darkHighLift + 0.03f),
            onBackground = lerp(base.onBackground, Color.White, 0.24f),
            onSurface = lerp(base.onSurface, Color.White, 0.24f),
            onSurfaceVariant = lerp(base.onSurfaceVariant, Color.White, 0.20f),
            onPrimaryContainer = lerp(base.onPrimaryContainer, Color.White, 0.18f),
            onSecondaryContainer = lerp(base.onSecondaryContainer, Color.White, 0.18f),
            onTertiaryContainer = lerp(base.onTertiaryContainer, Color.White, 0.18f),
            outline = lerp(base.outline, Color.White, 0.18f),
            outlineVariant = lerp(base.outlineVariant, Color.White, 0.14f)
        )
    }

    // Light mode: comfortably dimmed matte canvas (no glaring pure white) paired with crisp tonal
    // elevation steps so cards, inner tiles, controls, and Material You accents separate cleanly.
    val shadeTarget = lerp(base.surfaceVariant, base.onSurface, if (isDynamic) 0.24f else 0.16f)
    val deepBackground = lerp(base.background, shadeTarget, if (isDynamic) 0.56f else 0.34f)
    // Cards sit as calm soft-matte elevated surfaces over the dimmed background (never pure white),
    // while inner tiles, fields, segmented tracks and floating nav bar step distinctly darker.
    val cardSurface = lerp(base.surfaceContainerLowest, shadeTarget, if (isDynamic) 0.36f else 0.14f)
    val lowSurface = lerp(base.surfaceContainerLow, shadeTarget, if (isDynamic) 0.42f else 0.20f)
    val highSurface = lerp(base.surfaceContainerHigh, shadeTarget, if (isDynamic) 0.66f else 0.44f)
    val highestSurface = lerp(base.surfaceContainerHighest, shadeTarget, if (isDynamic) 0.74f else 0.52f)

    return base.copy(
        primary = lerp(base.primary, Color.Black, if (isDynamic) 0.22f else 0.12f),
        onPrimary = Color.White,
        primaryContainer = lerp(base.primaryContainer, base.primary, if (isDynamic) 0.28f else 0.16f),
        onPrimaryContainer = lerp(base.onPrimaryContainer, Color.Black, 0.44f),
        secondary = lerp(base.secondary, Color.Black, if (isDynamic) 0.20f else 0.14f),
        secondaryContainer = lerp(base.secondaryContainer, base.secondary, if (isDynamic) 0.26f else 0.14f),
        onSecondaryContainer = lerp(base.onSecondaryContainer, Color.Black, 0.42f),
        tertiary = lerp(base.tertiary, Color.Black, if (isDynamic) 0.22f else 0.14f),
        tertiaryContainer = lerp(base.tertiaryContainer, base.tertiary, if (isDynamic) 0.26f else 0.16f),
        onTertiaryContainer = lerp(base.onTertiaryContainer, Color.Black, 0.42f),
        background = deepBackground,
        onBackground = lerp(base.onBackground, Color.Black, 0.56f),
        surface = deepBackground,
        onSurface = lerp(base.onSurface, Color.Black, 0.56f),
        surfaceVariant = lerp(base.surfaceVariant, shadeTarget, if (isDynamic) 0.58f else 0.36f),
        onSurfaceVariant = lerp(base.onSurfaceVariant, Color.Black, 0.46f),
        surfaceContainerLowest = lerp(base.surfaceContainerLowest, shadeTarget, if (isDynamic) 0.28f else 0.10f),
        surfaceContainerLow = lowSurface,
        surfaceContainer = cardSurface,
        surfaceContainerHigh = highSurface,
        surfaceContainerHighest = highestSurface,
        outline = lerp(base.outline, Color.Black, 0.32f),
        outlineVariant = lerp(base.outlineVariant, base.onSurface, if (isDynamic) 0.34f else 0.22f)
    )
}

@Composable
fun TgWsProxyTheme(
    themeMode: String = "system",
    dynamicColor: Boolean = true,
    themePalette: String = "indigo",
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }

    val context = LocalContext.current
    val colorScheme = remember(context, isDark, dynamicColor, themePalette) {
        val useDynamic = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val raw = if (useDynamic) {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else {
            resolvePalette(themePalette, isDark)
        }
        tuneColorScheme(raw, isDark = isDark, isDynamic = useDynamic)
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.Transparent.toArgb()
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.Transparent.toArgb()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                @Suppress("DEPRECATION")
                window.isNavigationBarContrastEnforced = false
                @Suppress("DEPRECATION")
                window.isStatusBarContrastEnforced = false
            }
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !isDark
                isAppearanceLightNavigationBars = !isDark
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = ExpressiveTypography,
        shapes = ExpressiveShapes,
        content = content
    )
}
