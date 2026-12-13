package com.vyomyn.ai.core.designsystem

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Authoritative VYOMYN AI Obsidian Header matching 01_home_authoritative.png and 04_settings_ghost.png:
 * —— OBSIDIAN ——
 * VYOMYN  ΛI (custom wide geometric vector wordmark with metallic silver vertical sheen + fiery orange ΛI)
 * On-Device AI Video Studio
 * [crisp 34dp × 3.5dp orange pill accent — zero muddy blur halo]
 */
@Composable
fun ObsidianBrandHeader(
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // —— OBSIDIAN ——
        Row(
            modifier = Modifier.fillMaxWidth(0.74f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            HorizontalDivider(
                modifier = Modifier.weight(1f),
                thickness = 0.8.dp,
                color = Color(0x47FFFFFF)
            )
            Text(
                text = "OBSIDIAN",
                style = MaterialTheme.typography.labelSmall.copy(
                    letterSpacing = 3.8.sp,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFFB5BAC4)
                ),
                modifier = Modifier.padding(horizontal = 14.dp)
            )
            HorizontalDivider(
                modifier = Modifier.weight(1f),
                thickness = 0.8.dp,
                color = Color(0x47FFFFFF)
            )
        }

        Spacer(modifier = Modifier.height(if (compact) 12.dp else 16.dp))

        // Exact wide geometric vector wordmark: VYOMYN (metallic silver) + ΛI (fiery orange)
        VyomynWordmarkLogo(
            height = if (compact) 22.dp else 27.dp,
            modifier = Modifier.testTag("vyomyn_wordmark_logo")
        )

        Spacer(modifier = Modifier.height(if (compact) 8.dp else 10.dp))

        Text(
            text = "On-Device AI Video Studio",
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = if (compact) 13.5.sp else 15.sp,
                fontWeight = FontWeight.Normal,
                color = Color(0xFFA6ABB5),
                letterSpacing = 0.25.sp
            )
        )

        Spacer(modifier = Modifier.height(if (compact) 11.dp else 14.dp))

        // Crisp, clean centered orange pill accent matching 01_home_authoritative.png (no murky rectangle halo)
        Box(
            modifier = Modifier
                .width(34.dp)
                .height(3.5.dp)
                .clip(RoundedCornerShape(50))
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            ObsidianColors.OrangeDeep,
                            ObsidianColors.OrangeBright,
                            ObsidianColors.OrangeCore
                        )
                    )
                )
        )
    }
}

/**
 * Custom wide geometric vector wordmark matching 01_home_authoritative.png:
 * Bold, wide-stanced metallic silver `V Y O M Y N` paired with matching-height orange `Λ I`.
 */
@Composable
fun VyomynWordmarkLogo(
    modifier: Modifier = Modifier,
    height: Dp = 27.dp
) {
    // Aspect ratio 9.8 : 1 matches the exact wide geometric letter proportions in 01_home_authoritative.png
    val width = height * 9.8f
    Canvas(
        modifier = modifier
            .width(width)
            .height(height)
            .semantics { contentDescription = "VYOMYN AI" }
    ) {
        val h = size.height
        val s = h / 27f // logical unit scale (264.6 x 27 logical grid)
        val strokeW = 3.55f * s
        val metallicBrush = Brush.verticalGradient(
            0.0f to ObsidianColors.MetallicWhite,
            0.52f to ObsidianColors.MetallicSilverMid,
            1.0f to ObsidianColors.MetallicSilver
        )
        val orangeBrush = Brush.verticalGradient(
            0.0f to ObsidianColors.OrangeBright,
            0.55f to ObsidianColors.OrangeCore,
            1.0f to ObsidianColors.OrangeDeep
        )

        fun DrawScope.strokeGlyph(path: Path, brush: Brush) {
            drawPath(
                path = path,
                brush = brush,
                style = Stroke(
                    width = strokeW,
                    cap = StrokeCap.Square,
                    join = StrokeJoin.Miter
                )
            )
        }

        val top = 2.6f * s
        val bot = 24.4f * s
        val midY = 13.6f * s

        // 1. V (x: 3..27)
        strokeGlyph(
            Path().apply {
                moveTo(3.5f * s, top)
                lineTo(15.2f * s, bot)
                lineTo(27.0f * s, top)
            },
            metallicBrush
        )

        // 2. Y (x: 34..58)
        strokeGlyph(
            Path().apply {
                moveTo(34.5f * s, top)
                lineTo(46.0f * s, midY + 1.0f * s)
                lineTo(57.5f * s, top)
                moveTo(46.0f * s, midY + 1.0f * s)
                lineTo(46.0f * s, bot)
            },
            metallicBrush
        )

        // 3. O — wide rounded geometric stadium/squircle (x: 65..95)
        drawRoundRect(
            brush = metallicBrush,
            topLeft = Offset(66.5f * s, top),
            size = Size(28.5f * s, bot - top),
            cornerRadius = CornerRadius(10.8f * s, 10.8f * s),
            style = Stroke(width = strokeW)
        )

        // 4. M — wide geometric M with full-height verticals and sharp center V (x: 104..136)
        strokeGlyph(
            Path().apply {
                moveTo(105.0f * s, bot)
                lineTo(105.0f * s, top)
                lineTo(120.5f * s, 16.5f * s)
                lineTo(136.0f * s, top)
                lineTo(136.0f * s, bot)
            },
            metallicBrush
        )

        // 5. Y (x: 145..169)
        strokeGlyph(
            Path().apply {
                moveTo(145.5f * s, top)
                lineTo(157.0f * s, midY + 1.0f * s)
                lineTo(168.5f * s, top)
                moveTo(157.0f * s, midY + 1.0f * s)
                lineTo(157.0f * s, bot)
            },
            metallicBrush
        )

        // 6. N — wide bold geometric N (x: 177..204)
        strokeGlyph(
            Path().apply {
                moveTo(178.0f * s, bot)
                lineTo(178.0f * s, top)
                lineTo(203.0f * s, bot)
                lineTo(203.0f * s, top)
            },
            metallicBrush
        )

        // 7. Λ — signature fiery orange AI chevron (x: 219..245)
        strokeGlyph(
            Path().apply {
                moveTo(220.0f * s, bot)
                lineTo(232.8f * s, top)
                lineTo(245.5f * s, bot)
            },
            orangeBrush
        )

        // 8. I — crisp vertical orange bar (x: 256)
        drawLine(
            brush = orangeBrush,
            start = Offset(256.5f * s, top - 0.8f * s),
            end = Offset(256.5f * s, bot + 0.8f * s),
            strokeWidth = strokeW,
            cap = StrokeCap.Butt
        )
    }
}

/**
 * Precision 3D Obsidian V Emblem matching 05_splash_icon_launch.png.
 */
@Composable
fun VyomynVEmblem(
    modifier: Modifier = Modifier,
    size: Dp = 112.dp,
    glowIntensity: Float = 1f
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        if (glowIntensity > 0f) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        ObsidianColors.OrangeBright.copy(alpha = 0.50f * glowIntensity),
                        ObsidianColors.OrangeDeep.copy(alpha = 0.20f * glowIntensity),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.5f, h * 0.80f),
                    radius = w * 0.44f
                ),
                radius = w * 0.44f,
                center = Offset(w * 0.5f, h * 0.80f)
            )
        }

        val outerV = Path().apply {
            moveTo(w * 0.14f, h * 0.16f)
            lineTo(w * 0.32f, h * 0.16f)
            lineTo(w * 0.50f, h * 0.62f)
            lineTo(w * 0.68f, h * 0.16f)
            lineTo(w * 0.86f, h * 0.16f)
            lineTo(w * 0.50f, h * 0.90f)
            close()
        }
        drawPath(
            path = outerV,
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF5A3920),
                    ObsidianColors.OrangeCore,
                    ObsidianColors.OrangeBright
                )
            )
        )

        val coreV = Path().apply {
            moveTo(w * 0.19f, h * 0.18f)
            lineTo(w * 0.33f, h * 0.18f)
            lineTo(w * 0.50f, h * 0.65f)
            lineTo(w * 0.67f, h * 0.18f)
            lineTo(w * 0.81f, h * 0.18f)
            lineTo(w * 0.50f, h * 0.82f)
            close()
        }
        drawPath(path = coreV, color = Color(0xFF14151A))

        val leftWing = Path().apply {
            moveTo(w * 0.14f, h * 0.16f)
            lineTo(w * 0.34f, h * 0.16f)
            lineTo(w * 0.50f, h * 0.58f)
            lineTo(w * 0.50f, h * 0.72f)
            lineTo(w * 0.22f, h * 0.22f)
            close()
        }
        drawPath(
            path = leftWing,
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFFF6F8FC), Color(0xFFB4BCC9), Color(0xFF545A66)),
                start = Offset(w * 0.14f, h * 0.16f),
                end = Offset(w * 0.50f, h * 0.72f)
            )
        )

        val rightWing = Path().apply {
            moveTo(w * 0.86f, h * 0.16f)
            lineTo(w * 0.66f, h * 0.16f)
            lineTo(w * 0.50f, h * 0.58f)
            lineTo(w * 0.50f, h * 0.72f)
            lineTo(w * 0.78f, h * 0.22f)
            close()
        }
        drawPath(
            path = rightWing,
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFFE7ECF4), Color(0xFF9AA3B0), Color(0xFF474C57)),
                start = Offset(w * 0.86f, h * 0.16f),
                end = Offset(w * 0.50f, h * 0.72f)
            )
        )
    }
}

/**
 * Precision 3D Obsidian GHOST Intelligence Engine emblem matching 04_settings_ghost.png and 05_splash_icon_launch.png.
 */
@Composable
fun GhostHoodEmblem(
    modifier: Modifier = Modifier,
    size: Dp = 120.dp,
    withLayeredPlate: Boolean = true
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        if (withLayeredPlate) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        ObsidianColors.OrangeCore.copy(alpha = 0.36f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.5f, h * 0.68f),
                    radius = w * 0.46f
                ),
                radius = w * 0.46f,
                center = Offset(w * 0.5f, h * 0.68f)
            )

            val bottomPlate = Path().apply {
                moveTo(w * 0.50f, h * 0.42f)
                lineTo(w * 0.90f, h * 0.65f)
                lineTo(w * 0.50f, h * 0.90f)
                lineTo(w * 0.10f, h * 0.65f)
                close()
            }
            drawPath(
                path = bottomPlate,
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF1D1E24), Color(0xFF0E0F12))
                )
            )
            drawPath(
                path = bottomPlate,
                brush = Brush.verticalGradient(
                    colors = listOf(ObsidianColors.BevelMid, ObsidianColors.OrangeBright)
                ),
                style = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Round)
            )

            val topPlate = Path().apply {
                moveTo(w * 0.50f, h * 0.10f)
                lineTo(w * 0.90f, h * 0.36f)
                lineTo(w * 0.50f, h * 0.64f)
                lineTo(w * 0.10f, h * 0.36f)
                close()
            }
            drawPath(
                path = topPlate,
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFF282B33), Color(0xFF14151A), Color(0xFF0C0D10))
                )
            )
            drawPath(
                path = topPlate,
                brush = Brush.verticalGradient(
                    colors = listOf(ObsidianColors.BevelLight, ObsidianColors.OrangeCore.copy(alpha = 0.7f))
                ),
                style = Stroke(width = 1.4.dp.toPx(), join = StrokeJoin.Round)
            )
        }

        val cy = if (withLayeredPlate) h * 0.37f else h * 0.50f
        val scale = if (withLayeredPlate) 0.52f else 0.76f
        val hoodOuter = Path().apply {
            moveTo(w * (0.5f - 0.36f * scale), cy + h * 0.24f * scale)
            cubicTo(
                w * (0.5f - 0.32f * scale), cy - h * 0.34f * scale,
                w * (0.5f + 0.32f * scale), cy - h * 0.34f * scale,
                w * (0.5f + 0.36f * scale), cy + h * 0.24f * scale
            )
            lineTo(w * (0.5f + 0.22f * scale), cy + h * 0.20f * scale)
            cubicTo(
                w * (0.5f + 0.18f * scale), cy - h * 0.14f * scale,
                w * (0.5f - 0.18f * scale), cy - h * 0.14f * scale,
                w * (0.5f - 0.22f * scale), cy + h * 0.20f * scale
            )
            close()
        }
        drawPath(
            path = hoodOuter,
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFFF3F6FA), Color(0xFF9EA6B3), Color(0xFF4B515C))
            )
        )

        val leftEye = Path().apply {
            moveTo(w * (0.5f - 0.15f * scale), cy + h * 0.04f * scale)
            lineTo(w * (0.5f - 0.03f * scale), cy + h * 0.10f * scale)
            lineTo(w * (0.5f - 0.12f * scale), cy + h * 0.13f * scale)
            close()
        }
        val rightEye = Path().apply {
            moveTo(w * (0.5f + 0.15f * scale), cy + h * 0.04f * scale)
            lineTo(w * (0.5f + 0.03f * scale), cy + h * 0.10f * scale)
            lineTo(w * (0.5f + 0.12f * scale), cy + h * 0.13f * scale)
            close()
        }
        drawPath(path = leftEye, color = ObsidianColors.OrangeBright)
        drawPath(path = rightEye, color = ObsidianColors.OrangeBright)
    }
}

/**
 * 3D Obsidian Clapperboard Hero Emblem matching Auto Studio & Pro Studio landings in 02_auto_and_pro_studios.png.
 */
@Composable
fun ObsidianClapperboardArt(
    isProMode: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 110.dp
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(ObsidianColors.OrangeCore.copy(alpha = 0.28f), Color.Transparent),
                center = Offset(w * 0.62f, h * 0.80f),
                radius = w * 0.42f
            ),
            radius = w * 0.42f,
            center = Offset(w * 0.62f, h * 0.80f)
        )

        val topBar = Path().apply {
            moveTo(w * 0.16f, h * 0.25f)
            lineTo(w * 0.82f, h * 0.12f)
            lineTo(w * 0.85f, h * 0.25f)
            lineTo(w * 0.19f, h * 0.38f)
            close()
        }
        drawPath(
            path = topBar,
            brush = Brush.linearGradient(colors = listOf(Color(0xFF3A3E47), Color(0xFF1A1C22)))
        )
        drawPath(
            path = topBar,
            color = ObsidianColors.BevelLight,
            style = Stroke(width = 1.2.dp.toPx(), join = StrokeJoin.Round)
        )
        for (i in 0..2) {
            val sx = w * (0.28f + i * 0.18f)
            drawLine(
                color = ObsidianColors.MetallicSilver.copy(alpha = 0.65f),
                start = Offset(sx, h * (0.23f - i * 0.03f)),
                end = Offset(sx + w * 0.06f, h * (0.35f - i * 0.03f)),
                strokeWidth = 4.dp.toPx()
            )
        }

        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF282B33), Color(0xFF14161B), Color(0xFF0C0D11))
            ),
            topLeft = Offset(w * 0.16f, h * 0.36f),
            size = Size(w * 0.68f, h * 0.48f),
            cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx())
        )
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(ObsidianColors.BevelLight, ObsidianColors.OrangeBorder),
                start = Offset(w * 0.16f, h * 0.36f),
                end = Offset(w * 0.84f, h * 0.84f)
            ),
            topLeft = Offset(w * 0.16f, h * 0.36f),
            size = Size(w * 0.68f, h * 0.48f),
            cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
            style = Stroke(width = 1.5.dp.toPx())
        )

        if (!isProMode) {
            val play = Path().apply {
                moveTo(w * 0.44f, h * 0.49f)
                lineTo(w * 0.64f, h * 0.60f)
                lineTo(w * 0.44f, h * 0.71f)
                close()
            }
            drawPath(path = play, color = ObsidianColors.MetallicWhite)
        } else {
            val y1 = h * 0.54f
            val y2 = h * 0.67f
            drawLine(ObsidianColors.BevelLight, Offset(w * 0.28f, y1), Offset(w * 0.72f, y1), 2.5.dp.toPx(), StrokeCap.Round)
            drawLine(ObsidianColors.OrangeCore, Offset(w * 0.28f, y1), Offset(w * 0.44f, y1), 2.5.dp.toPx(), StrokeCap.Round)
            drawCircle(ObsidianColors.OrangeBright, 5.dp.toPx(), Offset(w * 0.44f, y1))

            drawLine(ObsidianColors.BevelLight, Offset(w * 0.28f, y2), Offset(w * 0.72f, y2), 2.5.dp.toPx(), StrokeCap.Round)
            drawLine(ObsidianColors.OrangeCore, Offset(w * 0.28f, y2), Offset(w * 0.60f, y2), 2.5.dp.toPx(), StrokeCap.Round)
            drawCircle(ObsidianColors.OrangeBright, 5.dp.toPx(), Offset(w * 0.60f, y2))
        }
    }
}

enum class ObsidianNavTab(val label: String, val tag: String) {
    STUDIO("Studio", "nav_tab_studio"),
    PROJECTS("Projects", "nav_tab_projects"),
    SETTINGS("Settings", "nav_tab_settings")
}

/**
 * Authoritative Obsidian Sculpted Bottom Navigation Bar matching 01_home_authoritative.png:
 * - Sculpted matte charcoal curved dock with metallic outer bezel & inner bevel lip
 * - Restrained localized warm amber highlight strictly ON the upper bevel rim above the active tab
 *   (NO large bright orange spotlight wash flooding the tab body)
 * - Clean horizontal orange bottom indicator bar + custom crisp monochrome outline icons
 */
@Composable
fun ObsidianBottomNavBar(
    selectedTab: ObsidianNavTab,
    onSelectTab: (ObsidianNavTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionConfig = LocalObsidianInteraction.current
    val shape = RoundedCornerShape(
        topStart = 28.dp,
        topEnd = 28.dp
    )
    val tabs = ObsidianNavTab.entries
    val selectedIndex = tabs.indexOf(selectedTab).coerceAtLeast(0)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    0.0f to ObsidianColors.SurfaceDockedTop,
                    0.35f to ObsidianColors.SurfaceDocked,
                    1.0f to ObsidianColors.SurfaceDockedBottom
                ),
                shape
            )
            .drawBehind {
                val corner = 28.dp.toPx()
                // Crisp outer top metallic arc
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color(0xFF474A54),
                        0.28f to Color(0xFF23252C),
                        1.0f to Color.Transparent
                    ),
                    topLeft = Offset(0.5.dp.toPx(), 0.5.dp.toPx()),
                    size = Size(size.width - 1.dp.toPx(), size.height + corner),
                    cornerRadius = CornerRadius(corner, corner),
                    style = Stroke(width = 1.dp.toPx())
                )
                // Inner sculpted 3D bevel ridge matching 01_home_authoritative.png
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color(0x1EFFFFFF),
                        0.22f to Color.Transparent
                    ),
                    topLeft = Offset(4.dp.toPx(), 4.dp.toPx()),
                    size = Size(size.width - 8.dp.toPx(), size.height + corner),
                    cornerRadius = CornerRadius((corner - 4.dp.toPx()).coerceAtLeast(0f)),
                    style = Stroke(width = 0.8.dp.toPx())
                )
            }
            .navigationBarsPadding()
    ) {
        val tabWidth = maxWidth / tabs.size
        val indicatorOffset by animateDpAsState(
            targetValue = tabWidth * selectedIndex,
            animationSpec = tween(
                durationMillis = if (interactionConfig.reducedMotion) 0 else ObsidianMotion.NAV_INDICATOR_SLIDE_MS,
                easing = ObsidianMotion.StandardEasing
            ),
            label = "nav_indicator_offset"
        )

        // Restrained thin amber rim glint ONLY along the upper dock lip above the active tab
        Box(
            modifier = Modifier
                .offset(x = indicatorOffset)
                .width(tabWidth)
                .height(8.dp)
                .drawBehind {
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                ObsidianColors.OrangeCore.copy(alpha = 0.16f),
                                Color.Transparent
                            ),
                            startY = 0f,
                            endY = 7.dp.toPx()
                        ),
                        topLeft = Offset(size.width * 0.14f, 0f),
                        size = Size(size.width * 0.72f, 7.dp.toPx())
                    )
                    drawLine(
                        brush = Brush.horizontalGradient(
                            0.0f to Color.Transparent,
                            0.25f to ObsidianColors.OrangeCore.copy(alpha = 0.72f),
                            0.50f to ObsidianColors.OrangeSpecGlint.copy(alpha = 0.92f),
                            0.75f to ObsidianColors.OrangeCore.copy(alpha = 0.72f),
                            1.0f to Color.Transparent
                        ),
                        start = Offset(size.width * 0.10f, 0.9.dp.toPx()),
                        end = Offset(size.width * 0.90f, 0.9.dp.toPx()),
                        strokeWidth = 1.6.dp.toPx()
                    )
                }
        )

        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 5.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEach { tab ->
                    val isSelected = tab == selectedTab
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
                            .testTag(tab.tag)
                            .semantics { selected = isSelected }
                            .obsidianPressable(role = Role.Tab, onClick = { onSelectTab(tab) })
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        ObsidianNavIcon(tab = tab, selected = isSelected)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.5.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isSelected) ObsidianColors.OrangeCore else Color(0xFFB3B8C2)
                            )
                        )
                    }
                }
            }

            // Clean horizontal orange bottom bar under active tab label
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .padding(bottom = 2.dp)
            ) {
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset + (tabWidth - 48.dp) / 2)
                        .width(48.dp)
                        .height(2.6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    ObsidianColors.OrangeDeep,
                                    ObsidianColors.OrangeBright,
                                    ObsidianColors.OrangeDeep
                                )
                            )
                        )
                )
            }
        }
    }
}

@Composable
private fun ObsidianNavIcon(
    tab: ObsidianNavTab,
    selected: Boolean
) {
    val tint = if (selected) ObsidianColors.OrangeCore else Color(0xFFB3B8C2)
    Canvas(modifier = Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.9.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (tab) {
            ObsidianNavTab.STUDIO -> {
                val p = Path().apply {
                    moveTo(w * 0.16f, h * 0.84f)
                    lineTo(w * 0.50f, h * 0.16f)
                    lineTo(w * 0.84f, h * 0.84f)
                }
                drawPath(p, color = tint, style = stroke)
            }
            ObsidianNavTab.PROJECTS -> {
                val p = Path().apply {
                    moveTo(w * 0.10f, h * 0.24f)
                    lineTo(w * 0.38f, h * 0.24f)
                    lineTo(w * 0.48f, h * 0.35f)
                    lineTo(w * 0.90f, h * 0.35f)
                    lineTo(w * 0.90f, h * 0.82f)
                    lineTo(w * 0.10f, h * 0.82f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }
            ObsidianNavTab.SETTINGS -> {
                val p = Path().apply {
                    moveTo(w * 0.50f, h * 0.08f)
                    lineTo(w * 0.86f, h * 0.29f)
                    lineTo(w * 0.86f, h * 0.71f)
                    lineTo(w * 0.50f, h * 0.92f)
                    lineTo(w * 0.14f, h * 0.71f)
                    lineTo(w * 0.14f, h * 0.29f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
                drawCircle(color = tint, radius = w * 0.12f, center = Offset(w * 0.5f, h * 0.5f))
            }
        }
    }
}
