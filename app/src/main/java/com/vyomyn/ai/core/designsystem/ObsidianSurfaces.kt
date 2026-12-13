package com.vyomyn.ai.core.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Full-screen matte obsidian background with subtle diagonal carbon contour sheen
 * matching 01_home_authoritative.png without expensive blur or static raster mockups.
 */
@Composable
fun ObsidianScreenBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianColors.VoidBlack)
            .drawBehind {
                // Subtle top-left metallic obsidian lighting gradient
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF17191E),
                            Color(0xFF0A0B0E),
                            ObsidianColors.VoidBlack
                        ),
                        center = Offset(size.width * 0.22f, size.height * 0.08f),
                        radius = size.maxDimension * 0.72f
                    )
                )
                // Restrained subtle geometric obsidian contour arc
                drawCircle(
                    color = Color(0x09FFFFFF),
                    radius = size.width * 0.85f,
                    center = Offset(size.width * 0.12f, size.height * 0.42f),
                    style = Stroke(width = 1.dp.toPx())
                )
                // Warm obsidian ground reflection near dock
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0x16FF6E1A),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.98f),
                        radius = size.width * 0.75f
                    )
                )
            },
        content = content
    )
}

/**
 * Physical 3D press compression (120 ms press, 220 ms release recovery) with gentle platform haptics.
 */
fun Modifier.obsidianPressable(
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClick: () -> Unit
): Modifier = composed {
    val interactionConfig = LocalObsidianInteraction.current
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled && !interactionConfig.reducedMotion) {
            ObsidianMotion.PRESS_SCALE
        } else {
            1f
        },
        animationSpec = tween(
            durationMillis = if (isPressed) ObsidianMotion.PRESS_COMPRESSION_MS else ObsidianMotion.RELEASE_RECOVERY_MS,
            easing = if (isPressed) ObsidianMotion.PressEasing else ObsidianMotion.StandardEasing
        ),
        label = "obsidian_press_scale"
    )

    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interactionSource,
            indication = ripple(color = ObsidianColors.OrangeGlowSoft),
            enabled = enabled,
            role = role,
            onClick = {
                if (interactionConfig.hapticsEnabled) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            }
        )
}

/**
 * Core Obsidian 3D beveled matte card with metallic top rim and restrained orange edge accent.
 */
@Composable
fun ObsidianCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = ObsidianDimensions.CardCorner,
    accentGlow: Boolean = false,
    warmHighlight: Boolean = false,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(ObsidianDimensions.CardPadding),
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val surfaceBrush = remember(warmHighlight) {
        if (warmHighlight) {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF281A10),
                    Color(0xFF17120E),
                    Color(0xFF0E0D0D)
                )
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    ObsidianColors.SurfaceCardTop,
                    ObsidianColors.SurfaceCardMid,
                    ObsidianColors.SurfaceCardBottom
                )
            )
        }
    }

    val borderBrush = remember(accentGlow, warmHighlight) {
        when {
            warmHighlight -> Brush.linearGradient(
                colors = listOf(
                    ObsidianColors.OrangeBright.copy(alpha = 0.85f),
                    ObsidianColors.OrangeCore.copy(alpha = 0.55f),
                    ObsidianColors.OrangeDeep.copy(alpha = 0.78f)
                )
            )
            accentGlow -> Brush.linearGradient(
                colors = listOf(
                    ObsidianColors.BevelLight,
                    ObsidianColors.BevelSubtle,
                    ObsidianColors.OrangeBorderSoft,
                    ObsidianColors.OrangeCore.copy(alpha = 0.65f)
                ),
                start = Offset(0f, 0f),
                end = Offset(700f, 320f)
            )
            else -> Brush.verticalGradient(
                colors = listOf(
                    ObsidianColors.BevelLight,
                    ObsidianColors.BevelSubtle,
                    Color(0x10FFFFFF)
                )
            )
        }
    }

    val clickModifier = if (onClick != null) {
        Modifier.obsidianPressable(onClick = onClick)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(surfaceBrush, shape)
            .drawBehind {
                if (accentGlow || warmHighlight) {
                    val glowAlpha = if (warmHighlight) 0.24f else 0.16f
                    drawRoundRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                ObsidianColors.OrangeCore.copy(alpha = glowAlpha),
                                Color.Transparent
                            ),
                            center = Offset(size.width * 0.78f, size.height * 0.92f),
                            radius = size.width * 0.65f
                        ),
                        cornerRadius = CornerRadius(cornerRadius.toPx(), cornerRadius.toPx())
                    )
                    // Subtle lower-right orange metallic edge line
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                ObsidianColors.OrangeCore.copy(alpha = if (warmHighlight) 0.8f else 0.55f),
                                Color.Transparent
                            )
                        ),
                        start = Offset(size.width * 0.22f, size.height - 1.dp.toPx()),
                        end = Offset(size.width * 0.92f, size.height - 1.dp.toPx()),
                        strokeWidth = 1.5.dp.toPx()
                    )
                }
            }
            .border(width = 1.dp, brush = borderBrush, shape = shape)
            .then(clickModifier)
            .padding(contentPadding),
        content = content
    )
}

/**
 * Approved Obsidian 3D Primary Action Button:
 * Matte charcoal 3D bevel with glowing orange bottom edge highlight and crisp white label.
 * Strictly avoids solid orange fills per Master Specification Section 2.
 */
@Composable
fun ObsidianPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    testTag: String? = null,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
    leadingContent: (@Composable RowScope.() -> Unit)? = null
) {
    val shape = RoundedCornerShape(ObsidianDimensions.ButtonCorner)
    val bgBrush = remember(enabled) {
        if (enabled) {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF23252C),
                    Color(0xFF15171C),
                    Color(0xFF0E0F12)
                )
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF16171B),
                    Color(0xFF111216)
                )
            )
        }
    }
    val borderBrush = remember(enabled) {
        if (enabled) {
            Brush.verticalGradient(
                colors = listOf(
                    ObsidianColors.BevelLight,
                    ObsidianColors.BevelMid,
                    ObsidianColors.OrangeBorder
                )
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(ObsidianColors.BevelSubtle, ObsidianColors.BevelSubtle)
            )
        }
    }

    val tagMod = if (testTag != null) Modifier.testTag(testTag) else Modifier

    Box(
        modifier = modifier
            .then(tagMod)
            .defaultMinSize(minWidth = 48.dp, minHeight = 54.dp)
            .clip(shape)
            .background(bgBrush, shape)
            .drawBehind {
                if (enabled) {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                ObsidianColors.OrangeCore.copy(alpha = 0.28f),
                                Color.Transparent
                            ),
                            center = Offset(size.width * 0.5f, size.height * 1.05f),
                            radius = size.width * 0.52f
                        )
                    )
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                ObsidianColors.OrangeBright.copy(alpha = 0.85f),
                                Color.Transparent
                            )
                        ),
                        start = Offset(size.width * 0.14f, size.height - 1.dp.toPx()),
                        end = Offset(size.width * 0.86f, size.height - 1.dp.toPx()),
                        strokeWidth = 2.dp.toPx()
                    )
                }
            }
            .border(1.dp, borderBrush, shape)
            .obsidianPressable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (leadingContent != null) {
                leadingContent()
            }
            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) ObsidianColors.TextPrimary else ObsidianColors.TextMuted
                )
            )
            if (trailingContent != null) {
                trailingContent()
            }
        }
    }
}

@Composable
fun ObsidianSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    testTag: String? = null,
    leadingContent: (@Composable RowScope.() -> Unit)? = null
) {
    val shape = RoundedCornerShape(ObsidianDimensions.ButtonCorner)
    val borderColor = when {
        !enabled -> ObsidianColors.BevelSubtle
        destructive -> ObsidianColors.StatusError.copy(alpha = 0.5f)
        else -> ObsidianColors.BevelMid
    }
    val tagMod = if (testTag != null) Modifier.testTag(testTag) else Modifier

    Box(
        modifier = modifier
            .then(tagMod)
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(ObsidianColors.SurfaceCardTop, ObsidianColors.SurfaceCardBottom)
                ),
                shape
            )
            .border(1.dp, borderColor, shape)
            .obsidianPressable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (leadingContent != null) leadingContent()
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge.copy(
                    color = when {
                        !enabled -> ObsidianColors.TextMuted
                        destructive -> ObsidianColors.StatusError
                        else -> ObsidianColors.TextPrimary
                    }
                )
            )
        }
    }
}

@Composable
fun ObsidianFilterPill(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String? = null
) {
    val shape = RoundedCornerShape(ObsidianDimensions.ChipCorner)
    val tagMod = if (testTag != null) Modifier.testTag(testTag) else Modifier
    Box(
        modifier = modifier
            .then(tagMod)
            .defaultMinSize(minHeight = 40.dp)
            .clip(shape)
            .background(
                if (selected) {
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFF332012), Color(0xFF1A120C))
                    )
                } else {
                    Brush.verticalGradient(
                        colors = listOf(ObsidianColors.SurfaceCardTop, ObsidianColors.SurfaceCardBottom)
                    )
                },
                shape
            )
            .border(
                width = 1.dp,
                color = if (selected) ObsidianColors.OrangeBorder else ObsidianColors.BevelMid,
                shape = shape
            )
            .obsidianPressable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(
                color = if (selected) ObsidianColors.TextPrimary else ObsidianColors.TextSecondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            )
        )
    }
}

@Composable
fun ObsidianTopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {}
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("top_bar_back")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "Navigate back",
                    tint = ObsidianColors.IconPrimary
                )
            }
        } else {
            Box(modifier = Modifier.size(12.dp))
        }

        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = ObsidianColors.TextPrimary,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            content = actions
        )
    }
}

@Composable
fun ObsidianCircularChevron(
    modifier: Modifier = Modifier,
    size: Dp = 38.dp
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(Color(0xFF141210))
            .border(1.2.dp, ObsidianColors.OrangeBorder, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(12.dp)) {
            val w = this.size.width
            val h = this.size.height
            drawLine(
                color = ObsidianColors.OrangeCore,
                start = Offset(w * 0.30f, h * 0.18f),
                end = Offset(w * 0.72f, h * 0.50f),
                strokeWidth = 2.dp.toPx()
            )
            drawLine(
                color = ObsidianColors.OrangeCore,
                start = Offset(w * 0.72f, h * 0.50f),
                end = Offset(w * 0.30f, h * 0.82f),
                strokeWidth = 2.dp.toPx()
            )
        }
    }
}

@Composable
fun ObsidianSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)? = null,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    modifier: Modifier = Modifier
) {
    Slider(
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        valueRange = valueRange,
        modifier = modifier.height(36.dp),
        colors = SliderDefaults.colors(
            thumbColor = ObsidianColors.OrangeBright,
            activeTrackColor = ObsidianColors.OrangeCore,
            inactiveTrackColor = Color(0xFF282B33),
            activeTickColor = Color.Transparent,
            inactiveTickColor = Color.Transparent
        )
    )
}

@Composable
fun ObsidianSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = ObsidianColors.TextPrimary,
            checkedTrackColor = ObsidianColors.OrangeCore,
            uncheckedThumbColor = ObsidianColors.TextSecondary,
            uncheckedTrackColor = ObsidianColors.SurfaceElevated,
            uncheckedBorderColor = ObsidianColors.BevelMid
        )
    )
}
