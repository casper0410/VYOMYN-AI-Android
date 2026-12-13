package com.vyomyn.ai.core.designsystem

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Authoritative VYOMYN AI Obsidian Header matching 01_home_authoritative.png and 04_settings_ghost.png:
 * —— OBSIDIAN ——
 * VYOMYN  ΛI (custom geometric wordmark with metallic silver + fiery orange chevron AI)
 * On-Device AI Video Studio
 * [glowing orange pill dash]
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
            modifier = Modifier.fillMaxWidth(0.76f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            HorizontalDivider(
                modifier = Modifier.weight(1f),
                thickness = 0.8.dp,
                color = Color(0x40FFFFFF)
            )
            Text(
                text = "OBSIDIAN",
                style = MaterialTheme.typography.labelSmall.copy(
                    letterSpacing = 4.sp,
                    fontSize = 11.sp,
                    color = ObsidianColors.TextSecondary
                ),
                modifier = Modifier.padding(horizontal = 14.dp)
            )
            HorizontalDivider(
                modifier = Modifier.weight(1f),
                thickness = 0.8.dp,
                color = Color(0x40FFFFFF)
            )
        }

        Spacer(modifier = Modifier.height(if (compact) 10.dp else 14.dp))

        // VYOMYN + stylized orange ΛI wordmark
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                text = "VYOMYN",
                style = MaterialTheme.typography.displaySmall.copy(
                    fontSize = if (compact) 26.sp else 31.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 3.2.sp,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            ObsidianColors.MetallicWhite,
                            Color(0xFFD8DEE8),
                            Color(0xFFA9B1BD)
                        )
                    )
                )
            )
            Spacer(modifier = Modifier.width(10.dp))
            // Custom stylized ΛI vector mark matching 01_home_authoritative.png
            Canvas(
                modifier = Modifier
                    .width(if (compact) 34.dp else 40.dp)
                    .height(if (compact) 22.dp else 26.dp)
            ) {
                val w = size.width
                val h = size.height
                val orangeBrush = Brush.verticalGradient(
                    colors = listOf(ObsidianColors.OrangeBright, ObsidianColors.OrangeCore, ObsidianColors.OrangeDeep)
                )
                val strokeW = w * 0.115f
                // Stylized chevron Λ
                val lambdaPath = Path().apply {
                    moveTo(w * 0.05f, h * 0.94f)
                    lineTo(w * 0.37f, h * 0.08f)
                    lineTo(w * 0.69f, h * 0.94f)
                }
                drawPath(
                    path = lambdaPath,
                    brush = orangeBrush,
                    style = Stroke(width = strokeW, cap = StrokeCap.Butt, join = StrokeJoin.Miter)
                )
                // Clean vertical I bar
                drawLine(
                    brush = orangeBrush,
                    start = Offset(w * 0.87f, h * 0.06f),
                    end = Offset(w * 0.87f, h * 0.96f),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Butt
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "On-Device AI Video Studio",
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = if (compact) 13.sp else 14.5.sp,
                color = ObsidianColors.TextSecondary,
                letterSpacing = 0.3.sp
            )
        )

        Spacer(modifier = Modifier.height(if (compact) 10.dp else 14.dp))

        // Centered glowing orange pill dash
        Box(
            modifier = Modifier
                .width(34.dp)
                .height(4.dp)
                .drawBehind {
                    drawRoundRect(
                        color = ObsidianColors.OrangeCore.copy(alpha = 0.45f),
                        topLeft = Offset(-6.dp.toPx(), -4.dp.toPx()),
                        size = Size(size.width + 12.dp.toPx(), size.height + 8.dp.toPx()),
                        cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx())
                    )
                }
                .clip(RoundedCornerShape(50))
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(ObsidianColors.OrangeDeep, ObsidianColors.OrangeBright, ObsidianColors.OrangeCore)
                    )
                )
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

        // Warm fiery apex underglow
        if (glowIntensity > 0f) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        ObsidianColors.OrangeBright.copy(alpha = 0.55f * glowIntensity),
                        ObsidianColors.OrangeDeep.copy(alpha = 0.22f * glowIntensity),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.5f, h * 0.80f),
                    radius = w * 0.44f
                ),
                radius = w * 0.44f,
                center = Offset(w * 0.5f, h * 0.80f)
            )
        }

        // Outer orange beveled edge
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

        // Obsidian inner matte core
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

        // Left silver metallic bevel wing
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

        // Right silver metallic bevel wing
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
            // Glowing orange under-plate aura
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        ObsidianColors.OrangeCore.copy(alpha = 0.42f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.5f, h * 0.68f),
                    radius = w * 0.48f
                ),
                radius = w * 0.48f,
                center = Offset(w * 0.5f, h * 0.68f)
            )

            // Bottom obsidian isometric diamond plate with orange rim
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

            // Top obsidian glass isometric plate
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

        // Metallic GHOST hood arch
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

        // Glowing amber-orange GHOST eyes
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

        // Warm bottom-right orange glow
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(ObsidianColors.OrangeCore.copy(alpha = 0.34f), Color.Transparent),
                center = Offset(w * 0.62f, h * 0.80f),
                radius = w * 0.45f
            ),
            radius = w * 0.45f,
            center = Offset(w * 0.62f, h * 0.80f)
        )

        // Clapper top hinged bar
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
        // Diagonal clapper stripes
        for (i in 0..2) {
            val sx = w * (0.28f + i * 0.18f)
            drawLine(
                color = ObsidianColors.MetallicSilver.copy(alpha = 0.65f),
                start = Offset(sx, h * (0.23f - i * 0.03f)),
                end = Offset(sx + w * 0.06f, h * (0.35f - i * 0.03f)),
                strokeWidth = 4.dp.toPx()
            )
        }

        // Main obsidian slate body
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
            // Auto Studio play triangle
            val play = Path().apply {
                moveTo(w * 0.44f, h * 0.49f)
                lineTo(w * 0.64f, h * 0.60f)
                lineTo(w * 0.44f, h * 0.71f)
                close()
            }
            drawPath(path = play, color = ObsidianColors.MetallicWhite)
        } else {
            // Pro Studio precision sliders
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
 * Authoritative Obsidian Sculpted Bottom Navigation Bar matching 01_home_authoritative.png.
 * Includes sliding 320ms orange indicator, top-edge glow spotlight, custom monochrome outline icons
 * (Studio chevron Λ, Projects folder, Settings hexagon-dot), and navigationBarsPadding().
 */
@Composable
fun ObsidianBottomNavBar(
    selectedTab: ObsidianNavTab,
    onSelectTab: (ObsidianNavTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionConfig = LocalObsidianInteraction.current
    val shape = RoundedCornerShape(
        topStart = ObsidianDimensions.BottomDockCorner,
        topEnd = ObsidianDimensions.BottomDockCorner
    )
    val tabs = ObsidianNavTab.entries
    val selectedIndex = tabs.indexOf(selectedTab).coerceAtLeast(0)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF16171C), Color(0xFF0C0D10), ObsidianColors.VoidBlack)
                ),
                shape
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    colors = listOf(ObsidianColors.BevelLight, Color.Transparent)
                ),
                shape = shape
            )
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

        // Sliding top orange bevel spotlight over active tab
        Box(
            modifier = Modifier
                .offset(x = indicatorOffset)
                .width(tabWidth)
                .height(3.dp)
                .drawBehind {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                ObsidianColors.OrangeCore.copy(alpha = 0.42f),
                                Color.Transparent
                            ),
                            center = Offset(size.width * 0.5f, 0f),
                            radius = size.width * 0.52f
                        ),
                        size = Size(size.width, 36.dp.toPx())
                    )
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                ObsidianColors.OrangeBright,
                                Color.Transparent
                            )
                        ),
                        start = Offset(size.width * 0.16f, 0.8.dp.toPx()),
                        end = Offset(size.width * 0.84f, 0.8.dp.toPx()),
                        strokeWidth = 2.dp.toPx()
                    )
                }
        )

        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEach { tab ->
                    val isSelected = tab == selectedTab
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 52.dp)
                            .testTag(tab.tag)
                            .semantics { selected = isSelected }
                            .obsidianPressable(role = Role.Tab, onClick = { onSelectTab(tab) })
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        ObsidianNavIcon(tab = tab, selected = isSelected)
                        Spacer(modifier = Modifier.height(5.dp))
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isSelected) ObsidianColors.OrangeCore else ObsidianColors.TextSecondary
                            )
                        )
                    }
                }
            }

            // Sliding glowing orange bottom pill bar under active tab label
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .padding(bottom = 2.dp)
            ) {
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset + (tabWidth - 46.dp) / 2)
                        .width(46.dp)
                        .height(3.dp)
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
    val tint = if (selected) ObsidianColors.OrangeCore else ObsidianColors.IconMuted
    Canvas(modifier = Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.9.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (tab) {
            ObsidianNavTab.STUDIO -> {
                // Signature Λ chevron icon matching 01_home_authoritative.png
                val p = Path().apply {
                    moveTo(w * 0.16f, h * 0.84f)
                    lineTo(w * 0.50f, h * 0.16f)
                    lineTo(w * 0.84f, h * 0.84f)
                }
                drawPath(p, color = tint, style = stroke)
            }
            ObsidianNavTab.PROJECTS -> {
                // Clean outline folder matching 01_home_authoritative.png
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
                // Clean outline hexagon + center dot matching 01_home_authoritative.png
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
