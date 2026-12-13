package com.vyomyn.ai.feature.splash

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vyomyn.ai.core.designsystem.GhostHoodEmblem
import com.vyomyn.ai.core.designsystem.LocalObsidianInteraction
import com.vyomyn.ai.core.designsystem.ObsidianColors
import com.vyomyn.ai.core.designsystem.VyomynVEmblem
import kotlinx.coroutines.delay

/**
 * Approved Launch Visual Sequence matching 05_splash_icon_launch.png:
 * 1. Metallic V emblem -> 2. Orange eclipse arc + obsidian ridge ->
 * 3. VYOMYN AI identity -> 4. Powered by GHOST -> 5. Truthful readiness indicator.
 * Uses real startup readiness with zero artificial forced startup lockups and respects reduced motion.
 */
@Composable
fun SplashLaunchScreen(
    isAppReady: Boolean,
    onLaunchComplete: () -> Unit
) {
    val reducedMotion = LocalObsidianInteraction.current.reducedMotion
    var revealStage by remember { mutableIntStateOf(if (reducedMotion) 4 else 1) }
    val arcProgress = remember { Animatable(if (reducedMotion) 1f else 0f) }

    LaunchedEffect(reducedMotion) {
        if (reducedMotion) {
            revealStage = 4
            return@LaunchedEffect
        }
        arcProgress.animateTo(1f, tween(durationMillis = 550))
        revealStage = 2
        delay(240L)
        revealStage = 3
        delay(260L)
        revealStage = 4
    }

    LaunchedEffect(isAppReady, revealStage) {
        if (isAppReady && revealStage >= 4) {
            delay(if (reducedMotion) 120L else 380L)
            onLaunchComplete()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianColors.VoidBlack)
            .testTag("splash_screen")
            .clickable(enabled = isAppReady) { onLaunchComplete() }
    ) {
        // Obsidian volcanic ridge silhouette & glowing orange eclipse arc (matching 05_splash_icon_launch.png)
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            // Eclipse arc around upper V emblem
            val arcDiameter = w * 0.72f
            val arcTop = h * 0.12f
            val sweep = 250f * arcProgress.value
            if (sweep > 0f) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            Color.Transparent,
                            ObsidianColors.OrangeDeep.copy(alpha = 0.45f),
                            ObsidianColors.OrangeBright,
                            ObsidianColors.OrangeCore.copy(alpha = 0.45f),
                            Color.Transparent
                        )
                    ),
                    startAngle = 195f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset((w - arcDiameter) / 2f, arcTop),
                    size = Size(arcDiameter, arcDiameter),
                    style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // Subtle dark volcanic mountain ridge silhouette at bottom with ember rim
            val ridge = Path().apply {
                moveTo(0f, h)
                lineTo(0f, h * 0.90f)
                lineTo(w * 0.24f, h * 0.87f)
                lineTo(w * 0.48f, h * 0.83f)
                lineTo(w * 0.72f, h * 0.78f)
                lineTo(w, h * 0.74f)
                lineTo(w, h)
                close()
            }
            drawPath(
                path = ridge,
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF1D1B1A), Color(0xFF0A0909), ObsidianColors.VoidBlack),
                    startY = h * 0.74f,
                    endY = h
                )
            )
            // Warm ember rim highlight along ridge crest
            val ridgeCrest = Path().apply {
                moveTo(0f, h * 0.90f)
                lineTo(w * 0.24f, h * 0.87f)
                lineTo(w * 0.48f, h * 0.83f)
                lineTo(w * 0.72f, h * 0.78f)
                lineTo(w, h * 0.74f)
            }
            drawPath(
                path = ridgeCrest,
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        ObsidianColors.OrangeBright.copy(alpha = 0.85f * arcProgress.value),
                        ObsidianColors.OrangeCore.copy(alpha = 0.4f * arcProgress.value),
                        ObsidianColors.OrangeBright.copy(alpha = 0.75f * arcProgress.value)
                    )
                ),
                style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
            )
        }

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            VyomynVEmblem(
                size = 96.dp,
                glowIntensity = 0.5f + 0.5f * arcProgress.value,
                modifier = Modifier.graphicsLayer {
                    val s = 0.88f + 0.12f * arcProgress.value
                    scaleX = s
                    scaleY = s
                }
            )

            Spacer(modifier = Modifier.height(18.dp))

            AnimatedVisibility(
                visible = revealStage >= 2,
                enter = fadeIn(tween(260))
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "VYOMYN ",
                            style = MaterialTheme.typography.displaySmall.copy(
                                fontSize = 28.sp,
                                letterSpacing = 3.sp,
                                fontWeight = FontWeight.Bold,
                                color = ObsidianColors.MetallicWhite
                            )
                        )
                        Text(
                            text = "AI",
                            style = MaterialTheme.typography.displaySmall.copy(
                                fontSize = 28.sp,
                                letterSpacing = 2.sp,
                                fontWeight = FontWeight.Bold,
                                color = ObsidianColors.OrangeCore
                            )
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "ON-DEVICE AI VIDEO STUDIO",
                        style = MaterialTheme.typography.labelSmall.copy(
                            letterSpacing = 2.4.sp,
                            color = ObsidianColors.TextSecondary
                        )
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Box(
                        modifier = Modifier
                            .width(34.dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(50))
                            .background(ObsidianColors.OrangeCore)
                    )
                }
            }

            Spacer(modifier = Modifier.height(32.dp))

            AnimatedVisibility(
                visible = revealStage >= 3,
                enter = fadeIn(tween(260))
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "POWERED BY",
                        style = MaterialTheme.typography.labelSmall.copy(
                            letterSpacing = 2.2.sp,
                            color = ObsidianColors.TextSecondary
                        )
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    GhostHoodEmblem(size = 76.dp, withLayeredPlate = false)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row {
                        Text(
                            text = "GH",
                            style = MaterialTheme.typography.headlineSmall.copy(
                                letterSpacing = 4.sp,
                                fontWeight = FontWeight.Bold,
                                color = ObsidianColors.MetallicWhite
                            )
                        )
                        Text(
                            text = "O",
                            style = MaterialTheme.typography.headlineSmall.copy(
                                letterSpacing = 4.sp,
                                fontWeight = FontWeight.Bold,
                                color = ObsidianColors.OrangeCore
                            )
                        )
                        Text(
                            text = "ST",
                            style = MaterialTheme.typography.headlineSmall.copy(
                                letterSpacing = 4.sp,
                                fontWeight = FontWeight.Bold,
                                color = ObsidianColors.MetallicWhite
                            )
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "VYOMYN INTELLIGENCE ENGINE",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            letterSpacing = 2.sp,
                            color = ObsidianColors.TextMuted
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(28.dp))

            // Truthful readiness indicator (only shows checkmark once AppContainer reports ready)
            AnimatedVisibility(
                visible = revealStage >= 4 && isAppReady,
                enter = fadeIn(tween(220))
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1A120C))
                        .border(1.6.dp, ObsidianColors.OrangeCore, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Check,
                        contentDescription = "Application ready",
                        tint = ObsidianColors.OrangeBright,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}
