package com.orbitdesk.core.design.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 8dp spacing grid aligned with the OrbitDesk design system.
 */
@Immutable
object OrbitSpacing {
    val xxs: Dp = 4.dp
    val xs: Dp = 8.dp
    val sm: Dp = 12.dp
    val md: Dp = 16.dp
    val lg: Dp = 24.dp
    val xl: Dp = 32.dp
}

/**
 * Geometry radii matching the OrbitDesk visual reference (8dp, 12dp, 16dp, 18–24dp).
 */
@Immutable
object OrbitRadius {
    val chip: Dp = 8.dp
    val control: Dp = 12.dp
    val medium: Dp = 16.dp
    val card: Dp = 20.dp
    val hero: Dp = 24.dp
    val pill: Dp = 999.dp
}

/**
 * Semantic crystal/liquid glass color tokens aligned with OrbitDesk:
 * Carbon Dark (default) and Creamy Blue Light.
 */
@Immutable
data class OrbitSemanticColors(
    val isDark: Boolean,
    val canvasDeep: Color,
    val canvasAmbientTop: Color,
    val canvasAmbientBottom: Color,
    val glassSurface: Color,
    val glassSurfaceElevated: Color,
    val glassSurfaceSecondary: Color,
    val glassBorder: Color,
    val glassBorderStrong: Color,
    val accentCobalt: Color,
    val accentViolet: Color,
    val highlightCyan: Color,
    val statusMint: Color,
    val statusAmber: Color,
    val statusCoral: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val navBarSurface: Color,
    val shimmerBase: Color,
    val shimmerHighlight: Color,
) {
    val primaryActionBrush: Brush
        get() = Brush.horizontalGradient(listOf(accentCobalt, accentViolet))

    val backdropBrush: Brush
        get() = Brush.verticalGradient(listOf(canvasAmbientTop, canvasDeep, canvasAmbientBottom))

    val heroGlassBrush: Brush
        get() = Brush.linearGradient(
            listOf(
                glassSurfaceElevated,
                glassSurfaceSecondary,
            ),
        )
}

val CarbonDarkSemanticColors = OrbitSemanticColors(
    isDark = true,
    canvasDeep = Color(0xFF060A15),
    canvasAmbientTop = Color(0xFF0E1B3A),
    canvasAmbientBottom = Color(0xFF080D1C),
    glassSurface = Color(0xCC101A32),
    glassSurfaceElevated = Color(0xE0162444),
    glassSurfaceSecondary = Color(0xB314203C),
    glassBorder = Color(0x337EA8FF),
    glassBorderStrong = Color(0x668BB8FF),
    accentCobalt = Color(0xFF3B82F6),
    accentViolet = Color(0xFF7C5CFF),
    highlightCyan = Color(0xFF38E8FF),
    statusMint = Color(0xFF22D38B),
    statusAmber = Color(0xFFF5B14C),
    statusCoral = Color(0xFFEF6B73),
    textPrimary = Color(0xFFF3F7FF),
    textSecondary = Color(0xFFA6B4D0),
    textMuted = Color(0xFF6F7FA1),
    navBarSurface = Color(0xEB0B1326),
    shimmerBase = Color(0xFF16223D),
    shimmerHighlight = Color(0xFF24365E),
)

val CreamyBlueLightSemanticColors = OrbitSemanticColors(
    isDark = false,
    canvasDeep = Color(0xFFF2F7FE),
    canvasAmbientTop = Color(0xFFE3EEFF),
    canvasAmbientBottom = Color(0xFFF7FAFF),
    glassSurface = Color(0xEBFFFFFF),
    glassSurfaceElevated = Color(0xF5FFFFFF),
    glassSurfaceSecondary = Color(0xE0E8F1FD),
    glassBorder = Color(0x383B66B8),
    glassBorderStrong = Color(0x662563EB),
    accentCobalt = Color(0xFF2563EB),
    accentViolet = Color(0xFF6344F5),
    highlightCyan = Color(0xFF0891B2),
    statusMint = Color(0xFF0F9D68),
    statusAmber = Color(0xFFD97706),
    statusCoral = Color(0xFFDC2626),
    textPrimary = Color(0xFF0F172A),
    textSecondary = Color(0xFF475569),
    textMuted = Color(0xFF64748B),
    navBarSurface = Color(0xF2FFFFFF),
    shimmerBase = Color(0xFFDDE8FA),
    shimmerHighlight = Color(0xFFEEF5FF),
)

/**
 * Extended typography helpers including Numeric/Diagnostic monospace style.
 */
@Immutable
data class OrbitExtendedTypography(
    val displayHero: TextStyle,
    val screenTitle: TextStyle,
    val sectionTitle: TextStyle,
    val body: TextStyle,
    val secondary: TextStyle,
    val label: TextStyle,
    val numericDiagnostic: TextStyle,
)

val DefaultOrbitExtendedTypography = OrbitExtendedTypography(
    displayHero = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.4).sp,
    ),
    screenTitle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp,
    ),
    sectionTitle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    body = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    secondary = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
    ),
    label = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
    ),
    numericDiagnostic = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 18.sp,
    ),
)

val LocalOrbitColors = staticCompositionLocalOf { CarbonDarkSemanticColors }
val LocalOrbitTypography = staticCompositionLocalOf { DefaultOrbitExtendedTypography }
val LocalReducedMotion = staticCompositionLocalOf { false }

private val OrbitDarkColorScheme = darkColorScheme(
    primary = CarbonDarkSemanticColors.accentCobalt,
    onPrimary = Color.White,
    secondary = CarbonDarkSemanticColors.accentViolet,
    onSecondary = Color.White,
    tertiary = CarbonDarkSemanticColors.highlightCyan,
    onTertiary = Color(0xFF04131D),
    background = CarbonDarkSemanticColors.canvasDeep,
    onBackground = CarbonDarkSemanticColors.textPrimary,
    surface = CarbonDarkSemanticColors.glassSurface,
    onSurface = CarbonDarkSemanticColors.textPrimary,
    surfaceVariant = CarbonDarkSemanticColors.glassSurfaceSecondary,
    onSurfaceVariant = CarbonDarkSemanticColors.textSecondary,
    outline = CarbonDarkSemanticColors.glassBorder,
    error = CarbonDarkSemanticColors.statusCoral,
    onError = Color.White,
)

private val OrbitLightColorScheme = lightColorScheme(
    primary = CreamyBlueLightSemanticColors.accentCobalt,
    onPrimary = Color.White,
    secondary = CreamyBlueLightSemanticColors.accentViolet,
    onSecondary = Color.White,
    tertiary = CreamyBlueLightSemanticColors.highlightCyan,
    onTertiary = Color.White,
    background = CreamyBlueLightSemanticColors.canvasDeep,
    onBackground = CreamyBlueLightSemanticColors.textPrimary,
    surface = CreamyBlueLightSemanticColors.glassSurface,
    onSurface = CreamyBlueLightSemanticColors.textPrimary,
    surfaceVariant = CreamyBlueLightSemanticColors.glassSurfaceSecondary,
    onSurfaceVariant = CreamyBlueLightSemanticColors.textSecondary,
    outline = CreamyBlueLightSemanticColors.glassBorder,
    error = CreamyBlueLightSemanticColors.statusCoral,
    onError = Color.White,
)

private val OrbitMaterialTypography = Typography(
    displaySmall = DefaultOrbitExtendedTypography.displayHero,
    headlineMedium = DefaultOrbitExtendedTypography.displayHero,
    titleLarge = DefaultOrbitExtendedTypography.screenTitle,
    titleMedium = DefaultOrbitExtendedTypography.sectionTitle,
    bodyLarge = DefaultOrbitExtendedTypography.body,
    bodyMedium = DefaultOrbitExtendedTypography.secondary,
    labelMedium = DefaultOrbitExtendedTypography.label,
    labelSmall = DefaultOrbitExtendedTypography.numericDiagnostic,
)

@Composable
fun OrbitDeskTheme(
    darkTheme: Boolean = true,
    useSystemTheme: Boolean = false,
    reducedMotion: Boolean = false,
    content: @Composable () -> Unit,
) {
    val resolvedDark = if (useSystemTheme) isSystemInDarkTheme() else darkTheme
    val semanticColors = if (resolvedDark) CarbonDarkSemanticColors else CreamyBlueLightSemanticColors
    val colorScheme = if (resolvedDark) OrbitDarkColorScheme else OrbitLightColorScheme

    CompositionLocalProvider(
        LocalOrbitColors provides semanticColors,
        LocalOrbitTypography provides DefaultOrbitExtendedTypography,
        LocalReducedMotion provides reducedMotion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = OrbitMaterialTypography,
            content = content,
        )
    }
}
