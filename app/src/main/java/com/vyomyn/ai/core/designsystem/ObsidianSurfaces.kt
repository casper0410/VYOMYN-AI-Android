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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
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
 * Full-screen matte obsidian background with subtle architectural charcoal panel seams
 * matching 01_home_authoritative.png (zero brown tint, zero heavy blur).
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
                // Layered matte obsidian ambient lighting: soft cool charcoal top, deep obsidian base
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color(0xFF141518),
                        0.28f to Color(0xFF0C0D10),
                        0.68f to Color(0xFF07080A),
                        1.0f to ObsidianColors.VoidBlack
                    )
                )
                // Soft overhead directional studio sheen centered behind wordmark
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF212328),
                            Color(0x66121317),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.42f, size.height * 0.09f),
                        radius = size.width * 0.88f
                    )
                )
                // Architectural curved obsidian panel seam on left/mid-upper canvas matching reference
                val leftSeam = Path().apply {
                    moveTo(0f, size.height * 0.255f)
                    quadraticTo(
                        size.width * 0.08f, size.height * 0.185f,
                        size.width * 0.28f, size.height * 0.185f
                    )
                    lineTo(size.width * 0.72f, size.height * 0.185f)
                }
                drawPath(
                    path = leftSeam,
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color(0x20FFFFFF),
                            Color(0x10FFFFFF),
                            Color.Transparent
                        )
                    ),
                    style = Stroke(width = 1.dp.toPx())
                )
                // Subtle diagonal obsidian bevel facet in upper-right corner
                val rightFacet = Path().apply {
                    moveTo(size.width * 0.78f, 0f)
                    lineTo(size.width, size.height * 0.16f)
                    lineTo(size.width, 0f)
                    close()
                }
                drawPath(
                    path = rightFacet,
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0x10FFFFFF), Color.Transparent),
                        start = Offset(size.width * 0.85f, 0f),
                        end = Offset(size.width, size.height * 0.16f)
                    )
                )
                drawLine(
                    brush = Brush.linearGradient(
                        colors = listOf(Color.Transparent, Color(0x18FFFFFF), Color.Transparent),
                        start = Offset(size.width * 0.82f, 0f),
                        end = Offset(size.width, size.height * 0.14f)
                    ),
                    start = Offset(size.width * 0.82f, 0f),
                    end = Offset(size.width, size.height * 0.14f),
                    strokeWidth = 0.9.dp.toPx()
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
 * Core Obsidian 3D Raised Matte-Black Beveled Plate matching 01_home_authoritative.png & 04_settings_ghost.png:
 * - Pure matte obsidian charcoal interior (ZERO brown wash across the body)
 * - Raised 3D stacked lower plate step + cast shadow
 * - Crisp metallic silver-grey top/outer rim
 * - When accentGlow = true: localized warm amber rim glint STRICTLY along edge bevels (top-right & bottom-right),
 *   never washing out the dark card surface.
 * - When warmHighlight = true (e.g. GHOST Engine hero card on Settings): crisp golden-orange outer frame + localized rim accent.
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
    val surfaceBrush = remember(warmHighlight, accentGlow) {
        if (warmHighlight) {
            // Settings GHOST hero card: matte obsidian dark core with restrained warm edge luminance
            Brush.verticalGradient(
                0.0f to Color(0xFF211B16),
                0.38f to Color(0xFF131316),
                1.0f to Color(0xFF0A0B0D)
            )
        } else if (accentGlow) {
            // Home Auto/Pro Studio raised 3D matte obsidian slab — strictly cool charcoal, zero brown tint!
            Brush.verticalGradient(
                0.0f to Color(0xFF212328),
                0.36f to Color(0xFF141519),
                0.82f to Color(0xFF0D0E11),
                1.0f to Color(0xFF0A0B0E)
            )
        } else {
            // Standard obsidian card (Recent Projects, Settings rows, list panels)
            Brush.verticalGradient(
                0.0f to Color(0xFF1B1D22),
                0.45f to Color(0xFF111216),
                1.0f to Color(0xFF0B0C0F)
            )
        }
    }

    val outerBorderBrush = remember(accentGlow, warmHighlight) {
        when {
            warmHighlight -> Brush.linearGradient(
                colors = listOf(
                    ObsidianColors.OrangeBright.copy(alpha = 0.90f),
                    ObsidianColors.OrangeCore.copy(alpha = 0.52f),
                    ObsidianColors.OrangeBright.copy(alpha = 0.78f)
                )
            )
            accentGlow -> Brush.verticalGradient(
                0.0f to Color(0xFF565A64),
                0.45f to Color(0xFF2C2F36),
                0.85f to Color(0xFF3A3028),
                1.0f to Color(0xFF5A4331)
            )
            else -> Brush.verticalGradient(
                0.0f to Color(0xFF3A3D45),
                0.5f to Color(0xFF22242A),
                1.0f to Color(0xFF181A1F)
            )
        }
    }

    val clickModifier = if (onClick != null) {
        Modifier.obsidianPressable(onClick = onClick)
    } else {
        Modifier
    }

    // Outer 3D elevation wrapper provides the stacked lower obsidian lip + soft drop shadow matching the reference
    Box(
        modifier = modifier
            .drawBehind {
                val radiusPx = cornerRadius.toPx()
                val stepPx = if (accentGlow || warmHighlight) 4.dp.toPx() else 2.dp.toPx()

                // 1. Soft dark drop shadow beneath the raised 3D slab
                drawRoundRect(
                    color = Color(0xB8000000),
                    topLeft = Offset(0f, stepPx + 2.dp.toPx()),
                    size = Size(size.width, size.height),
                    cornerRadius = CornerRadius(radiusPx, radiusPx)
                )

                // 2. Sculpted 3D lower bevel base plate visible beneath bottom edge
                if (accentGlow || warmHighlight) {
                    drawRoundRect(
                        color = Color(0xFF090A0C),
                        topLeft = Offset(1.dp.toPx(), stepPx),
                        size = Size(size.width - 2.dp.toPx(), size.height),
                        cornerRadius = CornerRadius(radiusPx, radiusPx)
                    )
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            0.0f to Color(0x28FFFFFF),
                            0.45f to Color(0x36FFFFFF),
                            0.74f to ObsidianColors.OrangeCore.copy(alpha = 0.58f),
                            1.0f to Color(0x24FFFFFF)
                        ),
                        topLeft = Offset(1.dp.toPx(), stepPx),
                        size = Size(size.width - 2.dp.toPx(), size.height),
                        cornerRadius = CornerRadius(radiusPx, radiusPx),
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(surfaceBrush, shape)
                .drawWithContent {
                    drawContent()
                    val r = cornerRadius.toPx()
                    val strokeW = 1.dp.toPx()

                    // Inner subtle dark chamfer groove just inside top bevel for true 3D thickness
                    drawRoundRect(
                        color = Color(0x16FFFFFF),
                        topLeft = Offset(strokeW * 1.5f, strokeW * 1.5f),
                        size = Size(size.width - strokeW * 3f, size.height - strokeW * 3f),
                        cornerRadius = CornerRadius((r - strokeW).coerceAtLeast(0f)),
                        style = Stroke(width = 0.6.dp.toPx())
                    )

                    if (accentGlow || warmHighlight) {
                        // Top-right crisp specular metallic glint on upper rim (matches 01_home_authoritative.png)
                        drawLine(
                            brush = Brush.horizontalGradient(
                                0.0f to Color.Transparent,
                                0.58f to Color(0x38FFFFFF),
                                0.78f to ObsidianColors.OrangeSpecGlint.copy(alpha = if (warmHighlight) 0.92f else 0.78f),
                                0.94f to Color(0x45FFFFFF),
                                1.0f to Color.Transparent
                            ),
                            start = Offset(size.width * 0.12f, 0.7.dp.toPx()),
                            end = Offset(size.width * 0.94f, 0.7.dp.toPx()),
                            strokeWidth = 1.3.dp.toPx()
                        )

                        // Bottom-right tight localized warm orange rim reflection ONLY on the bottom edge (<= 6dp bleed)
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    ObsidianColors.OrangeCore.copy(alpha = if (warmHighlight) 0.24f else 0.14f)
                                ),
                                startY = size.height - 8.dp.toPx(),
                                endY = size.height
                            ),
                            topLeft = Offset(size.width * 0.45f, size.height - 8.dp.toPx()),
                            size = Size(size.width * 0.46f, 8.dp.toPx())
                        )
                        drawLine(
                            brush = Brush.horizontalGradient(
                                0.0f to Color.Transparent,
                                0.42f to Color.Transparent,
                                0.72f to ObsidianColors.OrangeBright.copy(alpha = if (warmHighlight) 0.95f else 0.85f),
                                0.88f to ObsidianColors.OrangeCore.copy(alpha = 0.72f),
                                1.0f to Color.Transparent
                            ),
                            start = Offset(size.width * 0.08f, size.height - 0.8.dp.toPx()),
                            end = Offset(size.width * 0.94f, size.height - 0.8.dp.toPx()),
                            strokeWidth = 1.6.dp.toPx()
                        )
                    } else {
                        // Subtle silver top specular sheen on standard cards
                        drawLine(
                            brush = Brush.horizontalGradient(
                                colors = listOf(Color.Transparent, Color(0x30FFFFFF), Color.Transparent)
                            ),
                            start = Offset(size.width * 0.08f, 0.7.dp.toPx()),
                            end = Offset(size.width * 0.92f, 0.7.dp.toPx()),
                            strokeWidth = 0.9.dp.toPx()
                        )
                    }
                }
                .border(width = 1.dp, brush = outerBorderBrush, shape = shape)
                .then(clickModifier)
                .padding(contentPadding),
            content = content
        )
    }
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
                    Color(0xFF0D0E12)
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
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                ObsidianColors.OrangeCore.copy(alpha = 0.18f)
                            ),
                            startY = size.height - 12.dp.toPx(),
                            endY = size.height
                        )
                    )
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                ObsidianColors.OrangeBright.copy(alpha = 0.88f),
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
                modifier = Modifier.weight(1f, fill = false),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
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
        destructive -> ObsidianColors.StatusError.copy(alpha = 0.55f)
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
                modifier = Modifier.weight(1f, fill = false),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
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
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(shape)
            .background(
                if (selected) {
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFF231D18), Color(0xFF131110))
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
            .padding(horizontal = 16.dp, vertical = 10.dp),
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
    size: Dp = 36.dp
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF191B20), Color(0xFF0C0D10))
                )
            )
            .border(1.4.dp, ObsidianColors.OrangeCore, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(12.dp)) {
            val w = this.size.width
            val h = this.size.height
            val p = Path().apply {
                moveTo(w * 0.30f, h * 0.16f)
                lineTo(w * 0.72f, h * 0.50f)
                lineTo(w * 0.30f, h * 0.84f)
            }
            drawPath(
                path = p,
                color = ObsidianColors.OrangeBright,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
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
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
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
