package com.junkfood.seal.ui.page

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.junkfood.seal.App
import com.junkfood.seal.R
import com.junkfood.seal.ui.component.SealModalBottomSheet
import com.junkfood.seal.ui.theme.SealTheme
import com.junkfood.seal.util.ReleaseNoteBlock
import com.junkfood.seal.util.ReleaseNoteSpan
import com.junkfood.seal.util.ReleaseNotesParser
import com.junkfood.seal.util.UpdateUtil
import com.junkfood.seal.util.makeToast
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
            if (
                Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                    context.packageManager.canRequestPackageInstalls()
            ) {
                UpdateUtil.installLatestApk(context)
            }
        }

    fun triggerInstall() {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !context.packageManager.canRequestPackageInstalls()
        ) {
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

    val safeTitle =
        release.name?.takeIf { it.isNotBlank() }
            ?: release.tagName?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.release)
    val matchingAsset = remember(release) { UpdateUtil.findMatchingAsset(release) }
    val currentVersionName = remember { App.packageInfo.versionName }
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
        currentVersionName = currentVersionName,
        publishedDate = publishedDate,
        apkSizeText = apkSizeText,
        onConfirmUpdate = {
            when (currentDownloadStatus) {
                is UpdateUtil.DownloadStatus.Finished -> triggerInstall()
                is UpdateUtil.DownloadStatus.Progress -> {}
                UpdateUtil.DownloadStatus.NotYet -> {
                    currentDownloadStatus = UpdateUtil.DownloadStatus.Progress(-1)
                    updateJob?.cancel()
                    updateJob =
                        scope.launch {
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
                                    context.makeToast(R.string.app_update_failed)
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

@OptIn(ExperimentalMaterial3Api::class)
internal fun shouldAllowUpdateSheetTransition(
    isDownloading: Boolean,
    targetValue: SheetValue,
): Boolean = !(isDownloading && targetValue == SheetValue.Hidden)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateDialogImpl(
    onDismissRequest: () -> Unit,
    title: String,
    onConfirmUpdate: () -> Unit,
    releaseNote: String,
    downloadStatus: UpdateUtil.DownloadStatus,
    versionTag: String? = null,
    currentVersionName: String? = null,
    publishedDate: String? = null,
    apkSizeText: String? = null,
    isUpdateAvailable: Boolean = true,
) {
    val parsedBlocks =
        remember(releaseNote, title) {
            ReleaseNotesParser.parse(markdown = releaseNote, dialogTitle = title)
        }
    val (headerTitle, versionBadge) =
        remember(title, versionTag) {
            ReleaseNotesParser.splitHeaderTitleAndBadge(title = title, versionTag = versionTag)
        }
    val versionTransition =
        remember(currentVersionName, versionTag, isUpdateAvailable) {
            if (isUpdateAvailable) {
                ReleaseNotesParser.formatVersionTransition(currentVersionName, versionTag)
            } else {
                null
            }
        }
    val metaItems =
        remember(versionTransition, publishedDate, apkSizeText) {
            listOfNotNull(
                versionTransition?.takeIf { it.isNotBlank() },
                publishedDate?.takeIf { it.isNotBlank() },
                apkSizeText?.takeIf { it.isNotBlank() },
            )
        }
    val scrollState = rememberScrollState()
    val isDownloading = downloadStatus is UpdateUtil.DownloadStatus.Progress
    val isDownloadingState = rememberUpdatedState(isDownloading)
    // Keep confirmValueChange reference stable so rememberModalBottomSheetState
    // does not recreate SheetState(Hidden) when isDownloading flips false -> true.
    val confirmSheetValueChange =
        remember(isDownloadingState) {
            { targetValue: SheetValue ->
                shouldAllowUpdateSheetTransition(
                    isDownloading = isDownloadingState.value,
                    targetValue = targetValue,
                )
            }
        }
    val sheetState =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = confirmSheetValueChange,
        )
    val sheetProperties =
        remember(isDownloading) {
            ModalBottomSheetProperties(shouldDismissOnBackPress = !isDownloading)
        }
    val recessedSurfaceColor = MaterialTheme.colorScheme.surfaceContainerLow

    SealModalBottomSheet(
        onDismissRequest = { if (!isDownloadingState.value) onDismissRequest() },
        sheetState = sheetState,
        contentPadding = PaddingValues(horizontal = 20.dp),
        properties = sheetProperties,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.SystemUpdate,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = headerTitle,
                            style =
                                MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.SemiBold
                                ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (versionBadge != null) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ) {
                                Text(
                                    text = versionBadge,
                                    style =
                                        MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    if (metaItems.isNotEmpty()) {
                        Text(
                            text = metaItems.joinToString("  \u00B7  "),
                            style =
                                MaterialTheme.typography.bodySmall.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = recessedSurfaceColor,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 320.dp)) {
                    SelectionContainer {
                        Column(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .verticalScroll(scrollState)
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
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
                        Box(
                            modifier =
                                Modifier.align(Alignment.TopCenter)
                                    .fillMaxWidth()
                                    .height(20.dp)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(recessedSurfaceColor, Color.Transparent)
                                        )
                                    )
                        )
                    }

                    if (scrollState.canScrollForward) {
                        Box(
                            modifier =
                                Modifier.align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(32.dp)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(Color.Transparent, recessedSurfaceColor)
                                        )
                                    )
                        )
                    }
                }
            }

            AnimatedVisibility(visible = isDownloading) {
                val progressStatus = downloadStatus as? UpdateUtil.DownloadStatus.Progress
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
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
                        if (progressStatus != null && progressStatus.percent >= 0) {
                            Text(
                                text = "${progressStatus.percent}%",
                                style =
                                    MaterialTheme.typography.labelMedium.copy(
                                        fontFeatureSettings = "tnum",
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    if (progressStatus != null && progressStatus.percent >= 0) {
                        LinearProgressIndicator(
                            progress = { (progressStatus.percent / 100f).coerceIn(0f, 1f) },
                            modifier =
                                Modifier.fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                    }
                }
            }

            if (!isUpdateAvailable) {
                FilledTonalButton(
                    onClick = onDismissRequest,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                ) {
                    Text(text = stringResource(R.string.close), maxLines = 1)
                }
            } else {
                val confirmLabel =
                    when (downloadStatus) {
                        is UpdateUtil.DownloadStatus.Progress ->
                            if (downloadStatus.percent >= 0) "${downloadStatus.percent}%"
                            else stringResource(R.string.update)

                        is UpdateUtil.DownloadStatus.Finished -> stringResource(R.string.install)

                        UpdateUtil.DownloadStatus.NotYet -> stringResource(R.string.update)
                    }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onDismissRequest,
                        modifier = Modifier.weight(1f).height(46.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Text(text = stringResource(id = R.string.dismiss), maxLines = 1)
                    }
                    Button(
                        onClick = onConfirmUpdate,
                        enabled = !isDownloading,
                        modifier = Modifier.weight(1.4f).height(46.dp),
                    ) {
                        when (downloadStatus) {
                            is UpdateUtil.DownloadStatus.Finished -> {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }

                            UpdateUtil.DownloadStatus.NotYet -> {
                                Icon(
                                    imageVector = Icons.Outlined.FileDownload,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }

                            is UpdateUtil.DownloadStatus.Progress -> Unit
                        }
                        Text(
                            text = confirmLabel,
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseNotesContent(blocks: List<ReleaseNoteBlock>) {
    val bodyStyle =
        MaterialTheme.typography.bodyMedium.copy(
            lineHeight = 21.sp,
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
                        MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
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
                            top = if (index > 0) 6.dp else 0.dp,
                            bottom = 0.dp,
                        ),
                )
            }

            is ReleaseNoteBlock.BulletItem -> {
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(start = if (block.indentLevel > 0) 14.dp else 0.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(
                        modifier =
                            Modifier.padding(top = 8.dp, end = 10.dp)
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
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
                    modifier = Modifier.padding(vertical = 2.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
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
                        fontSize = 12.5.sp,
                        background = codeBackground,
                        color = codeTextColor,
                    )
                ) {
                    append("\u2009${span.text}\u2009")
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
            title = "Seal Plus v3.6.2",
            versionTag = "v3.6.2",
            currentVersionName = "3.6.1",
            publishedDate = "25 Des 2026",
            apkSizeText = "59.7 MB",
            onConfirmUpdate = { downloading = true },
            releaseNote =
                """
                ### What's New
                - **Bottom Sheet Update Prompt**: Cleaner header with version badge, recessed release notes card, smooth scroll fade, and full-width action buttons.
                - **Readable Release Notes**: Better spacing, aligned bullets, and clearer inline code highlights.
                """.trimIndent(),
            downloadStatus = status,
        )
    }
}
