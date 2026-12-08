package com.junkfood.seal.ui.page

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.junkfood.seal.App
import com.junkfood.seal.R
import com.junkfood.seal.ui.theme.SealTheme
import com.junkfood.seal.util.ReleaseNoteBlock
import com.junkfood.seal.util.ReleaseNoteSpan
import com.junkfood.seal.util.ReleaseNotesParser
import com.junkfood.seal.util.UpdateUtil
import com.junkfood.seal.util.makeToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Composable
fun UpdateDialog(
    onDismissRequest: () -> Unit,
    release: UpdateUtil.Release,
    isUpdateAvailable: Boolean = true,
) {
    var currentDownloadStatus by remember(release.tagName, release.name) {
        mutableStateOf<UpdateUtil.DownloadStatus>(UpdateUtil.DownloadStatus.NotYet)
    }
    var updateJob by remember { mutableStateOf<Job?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val settingsLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            UpdateUtil.installLatestApk(context)
        }
    val permissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                UpdateUtil.installLatestApk(context)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (!context.packageManager.canRequestPackageInstalls()) {
                    settingsLauncher.launch(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}"),
                        )
                    )
                } else {
                    UpdateUtil.installLatestApk(context)
                }
            }
        }

    fun triggerInstall() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!context.packageManager.canRequestPackageInstalls()) {
                permissionLauncher.launch(Manifest.permission.REQUEST_INSTALL_PACKAGES)
            } else {
                UpdateUtil.installLatestApk(context)
            }
        } else {
            UpdateUtil.installLatestApk(context)
        }
    }

    val safeTitle =
        release.name?.takeIf { it.isNotBlank() }
            ?: release.tagName?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.release)
    val matchingAsset = remember(release) { UpdateUtil.findMatchingAsset(release) }
    val publishedDate = remember(release.publishedAt) { ReleaseNotesParser.formatReleaseDate(release.publishedAt) }
    val apkSizeText = remember(matchingAsset) { ReleaseNotesParser.formatApkSize(matchingAsset?.size) }

    val handleDismiss: () -> Unit = {
        updateJob?.cancel()
        updateJob = null
        onDismissRequest()
    }

    UpdateDialogImpl(
        onDismissRequest = handleDismiss,
        title = safeTitle,
        versionTag = release.tagName,
        publishedDate = publishedDate,
        apkSizeText = apkSizeText,
        onConfirmUpdate = {
            when (currentDownloadStatus) {
                is UpdateUtil.DownloadStatus.Finished -> triggerInstall()
                is UpdateUtil.DownloadStatus.Progress -> {}
                UpdateUtil.DownloadStatus.NotYet -> {
                    updateJob?.cancel()
                    updateJob =
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                    UpdateUtil.downloadApk(context = context, release = release)
                                        .collect { status ->
                                            currentDownloadStatus = status
                                            if (status is UpdateUtil.DownloadStatus.Finished) {
                                                triggerInstall()
                                            }
                                        }
                                }
                                .onFailure { th ->
                                    if (th is kotlinx.coroutines.CancellationException) throw th
                                    th.printStackTrace()
                                    currentDownloadStatus = UpdateUtil.DownloadStatus.NotYet
                                    App.applicationScope.launch(Dispatchers.Main) {
                                        context.makeToast(R.string.app_update_failed)
                                    }
                                }
                        }
                }
            }
        },
        releaseNote = release.body.orEmpty(),
        downloadStatus = currentDownloadStatus,
        isUpdateAvailable = isUpdateAvailable,
    )
}

@Composable
fun UpdateDialogImpl(
    onDismissRequest: () -> Unit,
    title: String,
    onConfirmUpdate: () -> Unit,
    releaseNote: String,
    downloadStatus: UpdateUtil.DownloadStatus,
    versionTag: String? = null,
    publishedDate: String? = null,
    apkSizeText: String? = null,
    isUpdateAvailable: Boolean = true,
) {
    val parsedBlocks =
        remember(releaseNote, title) {
            ReleaseNotesParser.parse(markdown = releaseNote, dialogTitle = title)
        }
    val metaItems =
        remember(title, versionTag, publishedDate, apkSizeText) {
            listOfNotNull(
                versionTag?.takeIf { it.isNotBlank() && !title.contains(it, ignoreCase = true) },
                publishedDate?.takeIf { it.isNotBlank() },
                apkSizeText?.takeIf { it.isNotBlank() },
            )
        }
    val scrollState = rememberScrollState()
    val isDownloading = downloadStatus is UpdateUtil.DownloadStatus.Progress

    AlertDialog(
        onDismissRequest = { if (!isDownloading) onDismissRequest() },
        icon = { Icon(Icons.Outlined.NewReleases, contentDescription = null) },
        title = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(text = title, textAlign = TextAlign.Center)
                if (metaItems.isNotEmpty()) {
                    Text(
                        text = metaItems.joinToString("  \u00B7  "),
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                fontFeatureSettings = "tnum"
                            ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        },
        confirmButton = {
            if (!isUpdateAvailable) {
                Button(onClick = onDismissRequest) {
                    Text(text = stringResource(R.string.close), maxLines = 1)
                }
            } else {
                Button(
                    onClick = onConfirmUpdate,
                    enabled = !isDownloading,
                ) {
                    val label =
                        when (downloadStatus) {
                            is UpdateUtil.DownloadStatus.Progress ->
                                if (downloadStatus.percent >= 0) "${downloadStatus.percent}%"
                                else stringResource(R.string.update)

                            is UpdateUtil.DownloadStatus.Finished ->
                                stringResource(R.string.install)

                            UpdateUtil.DownloadStatus.NotYet ->
                                stringResource(R.string.update)
                        }
                    Text(
                        text = label,
                        style =
                            MaterialTheme.typography.labelLarge.copy(
                                fontFeatureSettings = "tnum"
                            ),
                        maxLines = 1,
                    )
                }
            }
        },
        dismissButton =
            if (isUpdateAvailable) {
                {
                    OutlinedButton(onClick = onDismissRequest) {
                        Text(text = stringResource(id = R.string.dismiss), maxLines = 1)
                    }
                }
            } else {
                null
            },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    SelectionContainer {
                        Column(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .verticalScroll(scrollState)
                                    .padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (parsedBlocks.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.release_notes_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                ReleaseNotesContent(blocks = parsedBlocks)
                            }
                        }
                    }

                    if (scrollState.canScrollBackward) {
                        HorizontalDivider(
                            modifier = Modifier.align(Alignment.TopCenter),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        )
                    }

                    if (scrollState.canScrollForward) {
                        Box(
                            modifier =
                                Modifier.align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(24.dp)
                                    .background(
                                        Brush.verticalGradient(
                                            colors =
                                                listOf(
                                                    Color.Transparent,
                                                    AlertDialogDefaults.containerColor,
                                                )
                                        )
                                    )
                        )
                        HorizontalDivider(
                            modifier = Modifier.align(Alignment.BottomCenter),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        )
                    }
                }

                if (downloadStatus is UpdateUtil.DownloadStatus.Progress) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.downloading_update),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (downloadStatus.percent >= 0) {
                                Text(
                                    text = "${downloadStatus.percent}%",
                                    style =
                                        MaterialTheme.typography.labelMedium.copy(
                                            fontFeatureSettings = "tnum",
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        if (downloadStatus.percent >= 0) {
                            LinearProgressIndicator(
                                progress = { (downloadStatus.percent / 100f).coerceIn(0f, 1f) },
                                modifier =
                                    Modifier.fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp)),
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier =
                                    Modifier.fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun ReleaseNotesContent(blocks: List<ReleaseNoteBlock>) {
    val bodyStyle =
        MaterialTheme.typography.bodyMedium.copy(
            lineHeight = 20.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    val boldColor = MaterialTheme.colorScheme.onSurface
    val linkColor = MaterialTheme.colorScheme.primary
    val codeBackground = MaterialTheme.colorScheme.surfaceContainerHighest
    val codeTextColor = MaterialTheme.colorScheme.onSurface

    blocks.forEachIndexed { index, block ->
        when (block) {
            is ReleaseNoteBlock.Heading -> {
                val isPrimaryGroup = block.level <= 2
                val headingStyle =
                    if (isPrimaryGroup) {
                        MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    } else {
                        MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    }
                val headingColor =
                    if (isPrimaryGroup) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.primary
                Text(
                    text =
                        buildStyledSpans(
                            spans = block.spans,
                            boldColor = headingColor,
                            linkColor = linkColor,
                            codeBackground = codeBackground,
                            codeTextColor = codeTextColor,
                        ),
                    style = headingStyle,
                    color = headingColor,
                    modifier =
                        Modifier.padding(
                            top = if (index > 0) 10.dp else 0.dp,
                            bottom = 2.dp,
                        ),
                )
            }

            is ReleaseNoteBlock.BulletItem -> {
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(
                                start = if (block.indentLevel > 0) 14.dp else 0.dp,
                                top = 1.dp,
                                bottom = 1.dp,
                            ),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = "\u2022",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    Text(
                        text =
                            buildStyledSpans(
                                spans = block.spans,
                                boldColor = boldColor,
                                linkColor = linkColor,
                                codeBackground = codeBackground,
                                codeTextColor = codeTextColor,
                            ),
                        style = bodyStyle,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            is ReleaseNoteBlock.Paragraph -> {
                Text(
                    text =
                        buildStyledSpans(
                            spans = block.spans,
                            boldColor = boldColor,
                            linkColor = linkColor,
                            codeBackground = codeBackground,
                            codeTextColor = codeTextColor,
                        ),
                    style = bodyStyle,
                )
            }

            ReleaseNoteBlock.Divider -> {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
            }
        }
    }
}

private fun buildStyledSpans(
    spans: List<ReleaseNoteSpan>,
    boldColor: Color,
    linkColor: Color,
    codeBackground: Color,
    codeTextColor: Color,
): AnnotatedString = buildAnnotatedString {
    spans.forEach { span ->
        when (span) {
            is ReleaseNoteSpan.Text -> append(span.text)
            is ReleaseNoteSpan.Bold -> {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = boldColor)) {
                    append(span.text)
                }
            }

            is ReleaseNoteSpan.Italic -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(span.text)
                }
            }

            is ReleaseNoteSpan.Code -> {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        background = codeBackground,
                        color = codeTextColor,
                    )
                ) {
                    append("\u00A0${span.text}\u00A0")
                }
            }

            is ReleaseNoteSpan.Link -> {
                val link =
                    LinkAnnotation.Url(
                        url = span.url,
                        styles =
                            TextLinkStyles(
                                style =
                                    SpanStyle(
                                        color = linkColor,
                                        fontWeight = FontWeight.Medium,
                                        textDecoration = TextDecoration.Underline,
                                    )
                            ),
                    )
                withLink(link) { append(span.label) }
            }
        }
    }
}

@Preview
@Composable
private fun Preview() {
    var downloading by remember { mutableStateOf(false) }
    val flow: MutableStateFlow<UpdateUtil.DownloadStatus> = remember {
        MutableStateFlow(UpdateUtil.DownloadStatus.NotYet)
    }

    LaunchedEffect(downloading) {
        if (downloading) {
            repeat(100) { i ->
                flow.update { UpdateUtil.DownloadStatus.Progress(percent = i) }
                delay(50)
            }
        } else {
            flow.update { UpdateUtil.DownloadStatus.NotYet }
        }
    }

    val status by flow.collectAsStateWithLifecycle()

    SealTheme {
        UpdateDialogImpl(
            onDismissRequest = { downloading = false },
            title = "Seal Plus v3.4.0",
            versionTag = "v3.4.0",
            publishedDate = "8 Dec 2026",
            apkSizeText = "67.2 MB",
            onConfirmUpdate = { downloading = true },
            releaseNote =
                """
                ## What's New in v3.4.0

                ### TikTok Photo / Slideshow Support
                - **Photo Picker & Lightbox**: Pick individual slides with **Select all** and optional **MP3 audio** ([Seal #2331](https://github.com/JunkFood02/Seal/issues/2331)).
                - **Queue Fallback**: Queued links save slides to `Downloads/SealPlus/Photos`.
                """.trimIndent(),
            downloadStatus = status,
        )
    }
}
