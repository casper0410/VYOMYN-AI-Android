package com.vyomyn.ai.core.designsystem

import android.content.Context
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext

data class ObsidianInteractionConfig(
    val hapticsEnabled: Boolean = true,
    val reducedMotion: Boolean = false
)

val LocalObsidianInteraction = staticCompositionLocalOf { ObsidianInteractionConfig() }

private val ObsidianDarkColorScheme = darkColorScheme(
    primary = ObsidianColors.OrangeCore,
    onPrimary = ObsidianColors.TextPrimary,
    primaryContainer = ObsidianColors.SurfaceElevated,
    onPrimaryContainer = ObsidianColors.OrangeBright,
    secondary = ObsidianColors.MetallicSilver,
    onSecondary = ObsidianColors.VoidBlack,
    secondaryContainer = ObsidianColors.SurfaceCardMid,
    onSecondaryContainer = ObsidianColors.TextPrimary,
    background = ObsidianColors.Background,
    onBackground = ObsidianColors.TextPrimary,
    surface = ObsidianColors.SurfaceDark,
    onSurface = ObsidianColors.TextPrimary,
    surfaceVariant = ObsidianColors.SurfaceCardMid,
    onSurfaceVariant = ObsidianColors.TextSecondary,
    outline = ObsidianColors.BevelMid,
    outlineVariant = ObsidianColors.BevelSubtle,
    error = ObsidianColors.StatusError,
    onError = ObsidianColors.TextPrimary
)

private val ObsidianShapes = Shapes(
    small = RoundedCornerShape(ObsidianDimensions.ChipCorner),
    medium = RoundedCornerShape(ObsidianDimensions.CardCorner),
    large = RoundedCornerShape(ObsidianDimensions.HeroCardCorner)
)

fun Context.isSystemReducedMotionEnabled(): Boolean {
    return try {
        Settings.Global.getFloat(
            contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    } catch (_: Throwable) {
        false
    }
}

@Composable
fun ObsidianTheme(
    hapticsEnabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val reducedMotion = context.isSystemReducedMotionEnabled()

    CompositionLocalProvider(
        LocalObsidianInteraction provides ObsidianInteractionConfig(
            hapticsEnabled = hapticsEnabled,
            reducedMotion = reducedMotion
        )
    ) {
        MaterialTheme(
            colorScheme = ObsidianDarkColorScheme,
            typography = ObsidianTypography,
            shapes = ObsidianShapes,
            content = content
        )
    }
}
