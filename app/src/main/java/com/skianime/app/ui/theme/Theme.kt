package com.skianime.app.ui.theme

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Process
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.skianime.app.data.ThemeMode
import com.skianime.app.data.UiStyle
import com.skianime.app.isTelevision

/**
 * The dark scheme is the real design: near-black plum surfaces so artwork carries the
 * colour, one loud rose accent, and a muted mint for "good" signals like high scores.
 */
private val DarkColors = darkColorScheme(
    primary = Color(0xFFFF6E9C),
    onPrimary = Color(0xFF3B0018),
    primaryContainer = Color(0xFF5C1230),
    onPrimaryContainer = Color(0xFFFFD9E4),
    secondary = Color(0xFFD9B9C6),
    onSecondary = Color(0xFF3B2530),
    secondaryContainer = Color(0xFF4A3039),
    onSecondaryContainer = Color(0xFFF6DCE5),
    tertiary = Color(0xFF9AD8C8),
    onTertiary = Color(0xFF00382D),
    tertiaryContainer = Color(0xFF1E4D42),
    onTertiaryContainer = Color(0xFFB8F0E0),
    background = Color(0xFF0A0709),
    onBackground = Color(0xFFF3E6EA),
    surface = Color(0xFF0A0709),
    onSurface = Color(0xFFF3E6EA),
    surfaceVariant = Color(0xFF3A2C33),
    onSurfaceVariant = Color(0xFFB9A5AE),
    surfaceContainerLowest = Color(0xFF070405),
    surfaceContainerLow = Color(0xFF120D10),
    surfaceContainer = Color(0xFF181115),
    surfaceContainerHigh = Color(0xFF221920),
    surfaceContainerHighest = Color(0xFF2C2229),
    outline = Color(0xFF7A666F),
    outlineVariant = Color(0xFF33272D),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005)
)

private val LightColors = lightColorScheme(
    primary = Color(0xFFB01C4C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFD9E3),
    onPrimaryContainer = Color(0xFF3E001A),
    secondary = Color(0xFF74565F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFD9E3),
    onSecondaryContainer = Color(0xFF2B151C),
    tertiary = Color(0xFF22695C),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFA8EFE0),
    onTertiaryContainer = Color(0xFF00201A),
    background = Color(0xFFFFF7F9),
    onBackground = Color(0xFF23191C),
    surface = Color(0xFFFFF7F9),
    onSurface = Color(0xFF23191C),
    surfaceVariant = Color(0xFFF3DDE2),
    onSurfaceVariant = Color(0xFF534347),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFF0F3),
    surfaceContainer = Color(0xFFFCEAEE),
    surfaceContainerHigh = Color(0xFFF6E3E8),
    surfaceContainerHighest = Color(0xFFF0DDE2),
    outline = Color(0xFF857378),
    outlineVariant = Color(0xFFE7D6DA),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF)
)

private val GlassDarkColors = darkColorScheme(
    primary = Color(0xFFFF6E9C),
    onPrimary = Color(0xFF3B0018),
    primaryContainer = Color(0xCC5C1230),
    onPrimaryContainer = Color(0xFFFFD9E4),
    secondary = Color(0xFFD9B9C6),
    onSecondary = Color(0xFF3B2530),
    secondaryContainer = Color(0xBF4A3039),
    onSecondaryContainer = Color(0xFFF6DCE5),
    tertiary = Color(0xFF9AD8C8),
    onTertiary = Color(0xFF00382D),
    tertiaryContainer = Color(0xBF1E4D42),
    onTertiaryContainer = Color(0xFFB8F0E0),
    background = Color(0xFF0A0709),
    onBackground = Color(0xFFF3E6EA),
    surface = Color(0xFF0A0709),
    onSurface = Color(0xFFF3E6EA),
    surfaceVariant = Color(0xBF3A2C33),
    onSurfaceVariant = Color(0xFFB9A5AE),
    surfaceContainerLowest = Color(0xD9171117),
    surfaceContainerLow = Color(0xCC241A21),
    surfaceContainer = Color(0xBF2B2028),
    surfaceContainerHigh = Color(0xBF352832),
    surfaceContainerHighest = Color(0xCC40313B),
    outline = Color(0xFF7A666F),
    outlineVariant = Color(0x8C7A666F),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005)
)

private val GlassLightColors = lightColorScheme(
    primary = Color(0xFFB01C4C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xCCFFD9E3),
    onPrimaryContainer = Color(0xFF3E001A),
    secondary = Color(0xFF74565F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xCCF6E3E8),
    onSecondaryContainer = Color(0xFF23191C),
    tertiary = Color(0xFF22695C),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xCCB8F0E0),
    onTertiaryContainer = Color(0xFF1F4D42),
    background = Color(0xFFFFF7F9),
    onBackground = Color(0xFF23191C),
    surface = Color(0xFFFFF7F9),
    onSurface = Color(0xFF23191C),
    surfaceVariant = Color(0xBFF3DDE2),
    onSurfaceVariant = Color(0xFF625056),
    surfaceContainerLowest = Color(0xD9FFFFFF),
    surfaceContainerLow = Color(0xE6FFF0F3),
    surfaceContainer = Color(0xD9FCEAEE),
    surfaceContainerHigh = Color(0xCCF6E3E8),
    surfaceContainerHighest = Color(0xBFF3DDE2),
    outline = Color(0xFF857378),
    outlineVariant = Color(0x8C857378),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF)
)

val LocalUiStyle = compositionLocalOf { UiStyle.SOLID }

internal fun appColorScheme(darkTheme: Boolean, glass: Boolean): ColorScheme = when {
    darkTheme -> if (glass) GlassDarkColors else DarkColors
    else -> if (glass) GlassLightColors else LightColors
}

object AppMotion {
    const val FastMs = 160
    const val ScreenEnterMs = 220
    const val ScreenExitMs = 160
    const val PanelMs = 200
}

// Softer corner language than stock Material, closer to a streaming app.
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

private val AppTypography = Typography().let { base ->
    base.copy(
        headlineSmall = base.headlineSmall.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.5).sp
        ),
        titleLarge = base.titleLarge.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.2).sp
        ),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        bodyMedium = base.bodyMedium.copy(lineHeight = 20.sp),
        labelLarge = base.labelLarge.copy(
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.4.sp
        ),
        labelMedium = base.labelMedium.copy(letterSpacing = 0.5.sp),
        labelSmall = base.labelSmall.copy(
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.6.sp
        )
    )
}

@Composable
fun SkianimeTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    // Off by default: the brand palette is the point, wallpaper colours washed it out.
    dynamicColor: Boolean = false,
    uiStyle: UiStyle = UiStyle.SOLID,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val constrained = rememberConstrainedDevice(context)
    val useGlassScheme = uiStyle == UiStyle.GLASS && !constrained

    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val palette = if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            if (!useGlassScheme) palette else palette.copy(
                surfaceVariant = palette.surfaceVariant.copy(alpha = 0.75f),
                surfaceContainerLowest = palette.surfaceContainerLowest.copy(alpha = 0.85f),
                surfaceContainerLow = palette.surfaceContainerLow.copy(alpha = 0.82f),
                surfaceContainer = palette.surfaceContainer.copy(alpha = 0.78f),
                surfaceContainerHigh = palette.surfaceContainerHigh.copy(alpha = 0.79f),
                surfaceContainerHighest = palette.surfaceContainerHighest.copy(alpha = 0.82f),
                outlineVariant = palette.outline.copy(alpha = 0.55f)
            )
        }

        else -> appColorScheme(darkTheme, useGlassScheme)
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context.findActivity() ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(activity.window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    CompositionLocalProvider(LocalUiStyle provides if (useGlassScheme) UiStyle.GLASS else UiStyle.SOLID) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = AppShapes,
            typography = AppTypography,
            content = content
        )
    }
}

@Composable
private fun rememberConstrainedDevice(context: Context): Boolean = androidx.compose.runtime.remember(context) {
    val activityManager = context.getSystemService(ActivityManager::class.java)
    context.isTelevision() || !Process.is64Bit() || activityManager?.isLowRamDevice == true
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
