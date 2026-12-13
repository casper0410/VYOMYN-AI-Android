package com.vyomyn.ai.core.designsystem

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.unit.dp

object ObsidianDimensions {
    val ScreenHorizontalPadding = 20.dp
    val SectionGap = 20.dp
    val CardGap = 12.dp
    val CardPadding = 16.dp
    val HeroCardCorner = 20.dp
    val CardCorner = 16.dp
    val ButtonCorner = 14.dp
    val ChipCorner = 12.dp
    val BottomDockCorner = 26.dp
    val MinTouchTarget = 48.dp
    val MaxContentWidth = 600.dp
}

object ObsidianMotion {
    const val PRESS_COMPRESSION_MS = 120
    const val RELEASE_RECOVERY_MS = 220
    const val NAV_INDICATOR_SLIDE_MS = 320
    const val SCREEN_TRANSITION_MS = 280
    const val PROCESSING_CORE_LOOP_MS = 1800

    const val PRESS_SCALE = 0.975f
    val StandardEasing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)
    val PressEasing = CubicBezierEasing(0.4f, 0.0f, 0.2f, 1.0f)
}
