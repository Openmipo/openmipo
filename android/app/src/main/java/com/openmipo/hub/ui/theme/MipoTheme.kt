package com.openmipo.hub.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Mipo Home design tokens — the single source of truth for the warm patchwork-bear palette.
 *
 * Derived directly from the official Mipo patchwork bear (毛毛):
 * - Warm Oat Cream background (#FAF6F0)
 * - Sage Green primary protection accents (#5E8E5A / #3A6337)
 * - Oat Blush cozy cards (#F4EAE6)
 * - Dusty Sky Blue subtle tech & live-preview accents (#6C92AC / #E7F0F5)
 * - Warm Honey welcoming warmth (#D9A76A / #FBF1E3)
 * - Orange Flower friendly highlights (#E07A3F / #FCECE2)
 *
 * The web-admin CSS custom properties in `openmipo/web-admin/index.html` mirror these exact
 * values (same hex for the same role). When a colour changes here, update that `:root` block too.
 */
object MipoPalette {
    // Canvas & ink
    val OatBackground = Color(0xFFFAF6F0)
    val OatDeep = Color(0xFFF2EAE0)
    val CardWhite = Color(0xFFFFFFFF)
    val OatBlush = Color(0xFFF4EAE6)
    val OatBlushBorder = Color(0xFFE3CEC4)
    val OatBlushText = Color(0xFF6B473E)

    val InkPrimary = Color(0xFF2E2925)
    val InkMuted = Color(0xFF736A63)
    val CardBorder = Color(0xFFE8DFD3)

    // Sage — protection, primary actions
    val SagePrimary = Color(0xFF5E8E5A)
    val SageDark = Color(0xFF3A6337)
    val SageSoft = Color(0xFFE8F2E6)
    val SageBorder = Color(0xFFB8D2B5)

    /** Deeper sage used behind white CTA text so it stays readable (AA contrast). */
    val SageAction = Color(0xFF4A7647)

    // Dusty Sky Blue — tech, live preview, verification
    val DustyBlue = Color(0xFF6C92AC)
    val DustyBlueDark = Color(0xFF2B4D63)
    val DustyBlueSoft = Color(0xFFE7F0F5)
    val DustyBlueBorder = Color(0xFFB7CDDC)

    // Warm honey — welcoming warmth & highlights
    val HoneyGold = Color(0xFFD9A76A)
    val HoneySoft = Color(0xFFFBF1E3)
    val HoneyBorder = Color(0xFFE8D2AB)
    val HoneyText = Color(0xFF6E4B23)

    // Orange flower — streaks & friendly callouts
    val OrangeFlower = Color(0xFFE07A3F)
    val OrangeSoft = Color(0xFFFCECE2)
    val OrangeText = Color(0xFF9A4519)

    /** Deeper orange used behind white CTA text (AA contrast). */
    val OrangeAction = Color(0xFFB3531F)

    // Alerts
    val AlertRed = Color(0xFFC84444)
    val AlertRedSoft = Color(0xFFFDECEC)
    val AlertRedText = Color(0xFF8B1D1D)
}

/**
 * Warm, softly-lit page backdrop shared by the consumer screens.
 * (Compose cannot pass a Brush into Scaffold.containerColor, so screens paint this themselves.)
 */
val MipoBackdropBrush: Brush = Brush.verticalGradient(
    colorStops = arrayOf(
        0.0f to MipoPalette.OatBackground,
        0.55f to Color(0xFFF8F1E7),
        1.0f to MipoPalette.OatBackground,
    ),
)

/** Gentle cream → sage whisper gradient for the main "All Calm" care hero card. */
val MipoHeroBrush: Brush = Brush.linearGradient(
    colors = listOf(Color(0xFFFFFEFB), Color(0xFFFCF6EB), Color(0xFFF1F7EE)),
)

private val MipoLightColorScheme = lightColorScheme(
    primary = MipoPalette.SagePrimary,
    onPrimary = Color.White,
    primaryContainer = MipoPalette.SageSoft,
    onPrimaryContainer = MipoPalette.SageDark,
    secondary = MipoPalette.DustyBlue,
    onSecondary = Color.White,
    secondaryContainer = MipoPalette.DustyBlueSoft,
    onSecondaryContainer = MipoPalette.DustyBlueDark,
    tertiary = MipoPalette.OrangeFlower,
    onTertiary = Color.White,
    tertiaryContainer = MipoPalette.OrangeSoft,
    onTertiaryContainer = MipoPalette.OrangeText,
    background = MipoPalette.OatBackground,
    onBackground = MipoPalette.InkPrimary,
    surface = MipoPalette.CardWhite,
    onSurface = MipoPalette.InkPrimary,
    surfaceVariant = MipoPalette.OatBlush,
    onSurfaceVariant = MipoPalette.InkMuted,
    surfaceTint = MipoPalette.SagePrimary,
    surfaceBright = MipoPalette.CardWhite,
    surfaceDim = MipoPalette.OatDeep,
    surfaceContainerLowest = MipoPalette.CardWhite,
    surfaceContainerLow = MipoPalette.CardWhite,
    surfaceContainer = MipoPalette.OatBackground,
    surfaceContainerHigh = MipoPalette.OatBlush,
    surfaceContainerHighest = MipoPalette.OatDeep,
    inverseSurface = MipoPalette.InkPrimary,
    inverseOnSurface = MipoPalette.OatBackground,
    inversePrimary = Color(0xFFA9D3A4),
    outline = MipoPalette.CardBorder,
    outlineVariant = MipoPalette.OatBlushBorder,
    error = MipoPalette.AlertRed,
    onError = Color.White,
    errorContainer = MipoPalette.AlertRedSoft,
    onErrorContainer = Color(0xFF8B1D1D),
    scrim = Color(0xFF000000),
)

private val MipoShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private val MipoTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 27.sp,
        lineHeight = 33.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.3).sp,
        color = MipoPalette.InkPrimary,
    ),
    titleLarge = TextStyle(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp,
        color = MipoPalette.InkPrimary,
    ),
    titleMedium = TextStyle(
        fontSize = 19.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.1).sp,
        color = MipoPalette.InkPrimary,
    ),
    titleSmall = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        color = MipoPalette.InkPrimary,
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        color = MipoPalette.InkPrimary,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = MipoPalette.InkPrimary,
    ),
    bodySmall = TextStyle(
        fontSize = 13.sp,
        lineHeight = 19.sp,
        color = MipoPalette.InkMuted,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    labelSmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    ),
)

@Composable
fun MipoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MipoLightColorScheme,
        typography = MipoTypography,
        shapes = MipoShapes,
        content = content,
    )
}
