package com.vyomyn.ai.feature.prostudio

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vyomyn.ai.core.designsystem.ObsidianCard
import com.vyomyn.ai.core.designsystem.ObsidianClapperboardArt
import com.vyomyn.ai.core.designsystem.ObsidianColors
import com.vyomyn.ai.core.designsystem.ObsidianDimensions
import com.vyomyn.ai.core.designsystem.ObsidianPrimaryButton
import com.vyomyn.ai.core.designsystem.ObsidianScreenBackground
import com.vyomyn.ai.core.designsystem.ObsidianSecondaryButton
import com.vyomyn.ai.core.designsystem.ObsidianTopBar
import com.vyomyn.ai.core.designsystem.obsidianPressable
import com.vyomyn.ai.domain.model.AspectRatio
import com.vyomyn.ai.feature.autostudio.StudioFeatureRowCard

/**
 * Pro Studio Landing matching 02_auto_and_pro_studios.png Bottom Row Panel 1.
 */
@Composable
fun ProStudioLandingScreen(
    onBack: () -> Unit,
    onNewProject: () -> Unit
) {
    ObsidianScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .widthIn(max = ObsidianDimensions.MaxContentWidth)
                .align(Alignment.Center)
                .padding(horizontal = ObsidianDimensions.ScreenHorizontalPadding)
        ) {
            ObsidianTopBar(title = "Pro Studio", onBack = onBack)

            Spacer(modifier = Modifier.height(12.dp))

            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                ObsidianClapperboardArt(isProMode = true, size = 116.dp)
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Pro Studio",
                    style = MaterialTheme.typography.headlineMedium.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold),
                    color = ObsidianColors.TextPrimary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Advanced editing with full creative control",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ObsidianColors.TextSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(22.dp))
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    StudioFeatureRowCard(
                        icon = Icons.Outlined.ContentCut,
                        title = "Precision Editing",
                        subtitle = "Multi-track split, trim, crop, speed ramp, freeze frame & keyframes"
                    )
                    StudioFeatureRowCard(
                        icon = Icons.Outlined.AutoFixHigh,
                        title = "Effects & Transitions",
                        subtitle = "GPU colour grading, 3D LUTs, transitions, overlays & audio mixing"
                    )
                    StudioFeatureRowCard(
                        icon = Icons.Outlined.SmartToy,
                        title = "GHOST Assist",
                        subtitle = "Capability-gated intelligence boundary (offline manual toolkit always active)"
                    )
                }
            }

            ObsidianPrimaryButton(
                text = "New Project",
                onClick = onNewProject,
                testTag = "pro_new_project_button",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                trailingContent = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                        contentDescription = null,
                        tint = ObsidianColors.TextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )
        }
    }
}

/**
 * Pro Studio New Project Setup matching 02_auto_and_pro_studios.png Bottom Row Panel 2.
 * Honors the user's configured defaultAspectRatio from Settings (G4).
 */
@Composable
fun ProStudioNewProjectScreen(
    isCreating: Boolean,
    defaultAspectRatio: AspectRatio = AspectRatio.RATIO_16_9,
    onBack: () -> Unit,
    onCreateProject: (name: String, aspectRatio: AspectRatio, uris: List<Uri>) -> Unit
) {
    var projectName by remember { mutableStateOf("") }
    var selectedAspect by remember { mutableStateOf(defaultAspectRatio) }
    var userTouchedAspect by remember { mutableStateOf(false) }
    var selectedUris by remember { mutableStateOf<List<Uri>>(emptyList()) }

    LaunchedEffect(defaultAspectRatio) {
        if (!userTouchedAspect) {
            selectedAspect = defaultAspectRatio
        }
    }

    val galleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 12)
    ) { uris ->
        if (uris.isNotEmpty()) selectedUris = (selectedUris + uris).distinct()
    }

    val safPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) selectedUris = (selectedUris + uris).distinct()
    }

    ObsidianScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .widthIn(max = ObsidianDimensions.MaxContentWidth)
                .align(Alignment.Center)
                .padding(horizontal = ObsidianDimensions.ScreenHorizontalPadding)
        ) {
            ObsidianTopBar(title = "New Project", onBack = onBack)

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                item {
                    Text("Add Media", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    ObsidianCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pro_import_videos_card"),
                        onClick = {
                            galleryPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                            )
                        },
                        contentPadding = PaddingValues(vertical = 22.dp, horizontal = 16.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CloudUpload,
                                contentDescription = "Import videos",
                                tint = ObsidianColors.IconPrimary,
                                modifier = Modifier.size(32.dp)
                            )
                            Text("Import Videos", style = MaterialTheme.typography.titleMedium)
                            Text("(MP4 • MOV • 3GP)", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    ObsidianSecondaryButton(
                        text = "Browse Local Files (SAF)",
                        onClick = { safPicker.launch(arrayOf("video/*")) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (selectedUris.isNotEmpty()) {
                    items(selectedUris) { uri ->
                        ObsidianCard(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = uri.lastPathSegment ?: uri.toString(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ObsidianColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { selectedUris = selectedUris.filterNot { it == uri } },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Outlined.Close, contentDescription = "Remove media", tint = ObsidianColors.IconMuted)
                                }
                            }
                        }
                    }
                }

                item {
                    Text("Project Name", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(ObsidianColors.SurfaceInput)
                            .border(1.dp, ObsidianColors.BevelMid, RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 14.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Description,
                                contentDescription = null,
                                tint = ObsidianColors.IconMuted,
                                modifier = Modifier.size(20.dp)
                            )
                            Box(modifier = Modifier.weight(1f)) {
                                if (projectName.isEmpty()) {
                                    Text(
                                        text = "Enter project title",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = ObsidianColors.TextMuted
                                    )
                                }
                                BasicTextField(
                                    value = projectName,
                                    onValueChange = { projectName = it.take(48) },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = ObsidianColors.TextPrimary),
                                    cursorBrush = SolidColor(ObsidianColors.OrangeCore),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("pro_project_name_input")
                                )
                            }
                        }
                    }
                }

                item {
                    Text("Aspect Ratio", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        listOf(AspectRatio.RATIO_16_9, AspectRatio.RATIO_9_16, AspectRatio.RATIO_1_1).forEach { ratio ->
                            AspectRatioTile(
                                ratio = ratio,
                                selected = selectedAspect == ratio,
                                onClick = {
                                    userTouchedAspect = true
                                    selectedAspect = ratio
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        listOf(AspectRatio.RATIO_4_5, AspectRatio.RATIO_21_9).forEach { ratio ->
                            AspectRatioTile(
                                ratio = ratio,
                                selected = selectedAspect == ratio,
                                onClick = {
                                    userTouchedAspect = true
                                    selectedAspect = ratio
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            if (isCreating) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = ObsidianColors.OrangeCore)
                    Spacer(modifier = Modifier.size(10.dp))
                    Text("Preparing project & inspecting media...", style = MaterialTheme.typography.bodySmall)
                }
            }

            ObsidianPrimaryButton(
                text = "Create Project",
                onClick = { onCreateProject(projectName, selectedAspect, selectedUris) },
                enabled = !isCreating,
                testTag = "pro_create_project_submit",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                trailingContent = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                        contentDescription = null,
                        tint = ObsidianColors.TextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )
        }
    }
}

@Composable
private fun AspectRatioTile(
    ratio: AspectRatio,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 64.dp)
            .clip(shape)
            .background(if (selected) ObsidianColors.SurfaceElevated else ObsidianColors.SurfaceCardMid)
            .border(
                width = if (selected) 1.4.dp else 1.dp,
                color = if (selected) ObsidianColors.OrangeBorder else ObsidianColors.BevelMid,
                shape = shape
            )
            .obsidianPressable(onClick = onClick)
            .padding(vertical = 14.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val boxW = when (ratio) {
                AspectRatio.RATIO_16_9 -> 28.dp
                AspectRatio.RATIO_21_9 -> 32.dp
                AspectRatio.RATIO_9_16 -> 16.dp
                AspectRatio.RATIO_4_5 -> 19.dp
                AspectRatio.RATIO_1_1 -> 22.dp
            }
            val boxH = when (ratio) {
                AspectRatio.RATIO_16_9 -> 18.dp
                AspectRatio.RATIO_21_9 -> 15.dp
                AspectRatio.RATIO_9_16 -> 26.dp
                AspectRatio.RATIO_4_5 -> 24.dp
                AspectRatio.RATIO_1_1 -> 22.dp
            }
            Box(
                modifier = Modifier
                    .size(width = boxW, height = boxH)
                    .border(
                        width = 1.4.dp,
                        color = if (selected) ObsidianColors.OrangeCore else ObsidianColors.IconMuted,
                        shape = RoundedCornerShape(3.dp)
                    )
            )
            Text(
                text = ratio.label,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (selected) ObsidianColors.TextPrimary else ObsidianColors.TextSecondary
            )
            Text(
                text = "(${ratio.subtitle})",
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianColors.TextMuted
            )
        }
    }
}
