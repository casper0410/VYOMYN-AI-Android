package com.vyomyn.ai.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.MovieCreation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vyomyn.ai.core.common.FormatUtils
import com.vyomyn.ai.core.designsystem.ObsidianBottomNavBar
import com.vyomyn.ai.core.designsystem.ObsidianBrandHeader
import com.vyomyn.ai.core.designsystem.ObsidianCard
import com.vyomyn.ai.core.designsystem.ObsidianCircularChevron
import com.vyomyn.ai.core.designsystem.ObsidianColors
import com.vyomyn.ai.core.designsystem.ObsidianDimensions
import com.vyomyn.ai.core.designsystem.ObsidianNavTab
import com.vyomyn.ai.core.designsystem.ObsidianScreenBackground
import com.vyomyn.ai.core.designsystem.obsidianPressable
import com.vyomyn.ai.data.database.ProjectEntity

/**
 * AUTHORITATIVE Home Screen matching 01_home_authoritative.png:
 * - Obsidian VYOMYN ΛI custom geometric vector wordmark header
 * - Raised matte-black 3D beveled Auto Studio & Pro Studio cards (zero brown surface wash)
 * - Recent Projects header + See All link
 * - Individual matte obsidian project cards (real stored projects only; honest empty state)
 * - Sculpted Obsidian bottom navigation dock
 */
@Composable
fun HomeScreen(
    recentProjects: List<ProjectEntity>,
    reconciledInterruptedCount: Int,
    onOpenAutoStudio: () -> Unit,
    onOpenProStudio: () -> Unit,
    onOpenProject: (String) -> Unit,
    onSeeAllProjects: () -> Unit,
    onSelectNavTab: (ObsidianNavTab) -> Unit
) {
    ObsidianScreenBackground {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                ObsidianBottomNavBar(
                    selectedTab = ObsidianNavTab.STUDIO,
                    onSelectTab = onSelectNavTab
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.TopCenter
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = ObsidianDimensions.MaxContentWidth)
                        .statusBarsPadding()
                        .testTag("home_screen_list"),
                    contentPadding = PaddingValues(
                        start = 18.dp,
                        end = 18.dp,
                        top = 14.dp,
                        bottom = 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    item(key = "brand_header") {
                        ObsidianBrandHeader()
                        Spacer(modifier = Modifier.height(6.dp))
                    }

                    item(key = "auto_studio_card") {
                        StudioEntryCard(
                            title = "Auto Studio",
                            subtitle = "AI Edit • One-Tap • Ready to Export",
                            testTag = "home_auto_studio_card",
                            onClick = onOpenAutoStudio
                        )
                    }

                    item(key = "pro_studio_card") {
                        StudioEntryCard(
                            title = "Pro Studio",
                            subtitle = "Full Control • Advanced Tools • Precision",
                            testTag = "home_pro_studio_card",
                            onClick = onOpenProStudio
                        )
                    }

                    if (reconciledInterruptedCount > 0) {
                        item(key = "interrupted_notice") {
                            ObsidianCard(
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                                onClick = onSeeAllProjects
                            ) {
                                Text(
                                    text = "$reconciledInterruptedCount interrupted export job(s) recovered safely. Open Projects to inspect or restart.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ObsidianColors.StatusWarning
                                )
                            }
                        }
                    }

                    item(key = "recent_header") {
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Recent Projects",
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 21.sp,
                                    letterSpacing = (-0.2).sp
                                ),
                                color = ObsidianColors.TextPrimary
                            )
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("home_see_all_button")
                                    .obsidianPressable(onClick = onSeeAllProjects)
                                    .padding(horizontal = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "See All",
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = ObsidianColors.OrangeCore
                                    )
                                )
                            }
                        }
                    }

                    if (recentProjects.isEmpty()) {
                        item(key = "recent_empty") {
                            ObsidianCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("home_recent_empty_card"),
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 20.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.MovieCreation,
                                        contentDescription = "No projects yet",
                                        tint = ObsidianColors.IconMuted,
                                        modifier = Modifier.size(28.dp)
                                    )
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = "No projects yet",
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = ObsidianColors.TextPrimary
                                        )
                                        Text(
                                            text = "Create a montage in Auto Studio or start a manual timeline edit in Pro Studio.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = ObsidianColors.TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        items(recentProjects, key = { it.id }) { project ->
                            RecentProjectCard(
                                project = project,
                                onClick = { onOpenProject(project.id) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioEntryCard(
    title: String,
    subtitle: String,
    testTag: String,
    onClick: () -> Unit
) {
    ObsidianCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
        cornerRadius = 22.dp,
        accentGlow = true,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 22.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Crisp vertical orange pill bar matching 01_home_authoritative.png
            Box(
                modifier = Modifier
                    .width(4.5.dp)
                    .height(48.dp)
                    .clip(RoundedCornerShape(50))
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                ObsidianColors.OrangeBright,
                                ObsidianColors.OrangeCore,
                                ObsidianColors.OrangeDeep
                            )
                        )
                    )
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.2).sp
                    ),
                    color = ObsidianColors.TextPrimary
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Normal
                    ),
                    color = Color(0xFF9EA4AE),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            ObsidianCircularChevron(size = 36.dp)
        }
    }
}

@Composable
private fun RecentProjectCard(
    project: ProjectEntity,
    onClick: () -> Unit
) {
    ObsidianCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("recent_project_${project.id}"),
        cornerRadius = 16.dp,
        accentGlow = false,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.Description,
                contentDescription = "Project file",
                tint = Color(0xFFB4B9C3),
                modifier = Modifier.size(26.dp)
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = project.name,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = ObsidianColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = buildString {
                    append(FormatUtils.formatDateMs(project.updatedAtMs))
                    append("  •  ")
                    append(FormatUtils.formatDurationUs(project.durationUs))
                    if (project.hasMissingAssets) append("  •  Missing media")
                }
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = if (project.hasMissingAssets) ObsidianColors.StatusWarning else ObsidianColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = "Open project",
                tint = ObsidianColors.IconMuted,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}
