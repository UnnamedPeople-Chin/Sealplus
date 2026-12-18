package com.junkfood.seal.ui.page.downloadv2.configure

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.ModalBottomSheetValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.rememberModalBottomSheetState
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImagePainter
import com.junkfood.seal.R
import com.junkfood.seal.ui.common.AsyncImageImpl
import com.junkfood.seal.ui.common.HapticFeedback.slightHapticFeedback
import com.junkfood.seal.ui.common.LocalDarkTheme
import com.junkfood.seal.ui.common.LocalWindowWidthState
import com.junkfood.seal.ui.component.SealModalBottomSheetM2Variant
import com.junkfood.seal.ui.page.downloadv2.configure.DownloadDialogViewModel.SelectionState
import com.junkfood.seal.util.TikTokPhotoPost
import com.junkfood.seal.util.TikTokPhotoUtil
import kotlinx.coroutines.launch

private enum class TikTokPhotoOutputMode {
    PHOTOS,
    VIDEO,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TikTokPhotoSelectionPage(
    state: SelectionState.PhotoSelection,
    onDismissRequest: () -> Unit = {},
) {
    val sheetState =
        rememberModalBottomSheetState(
            initialValue = ModalBottomSheetValue.Hidden,
            skipHalfExpanded = true,
        )

    LaunchedEffect(Unit) { sheetState.show() }
    val scope = rememberCoroutineScope()
    val onBack: () -> Unit = {
        scope.launch {
            sheetState.hide()
            onDismissRequest()
        }
    }

    BackHandler(onBack = onBack)

    SealModalBottomSheetM2Variant(sheetState = sheetState, sheetGesturesEnabled = false) {
        TikTokPhotoSelectionContent(
            post = state.post,
            onDismissRequest = onBack,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TikTokPhotoSelectionContent(
    post: TikTokPhotoPost,
    onDismissRequest: () -> Unit,
) {
    val view = LocalView.current
    val totalCount = post.images.size
    val hasAudio = !post.musicUrl.isNullOrBlank()

    val selectedIndices =
        rememberSaveable(
            post.id,
            saver =
                listSaver<MutableList<Int>, Int>(
                    save = { it.toList() },
                    restore = { it.toMutableStateList() },
                ),
        ) {
            mutableStateListOf<Int>().apply { addAll(post.images.indices) }
        }
    var includeAudio by rememberSaveable(post.id) { mutableStateOf(false) }
    var outputMode by
        rememberSaveable(post.id) {
            mutableStateOf(
                if (totalCount == 1 && hasAudio) TikTokPhotoOutputMode.VIDEO
                else TikTokPhotoOutputMode.PHOTOS
            )
        }
    var previewIndex by remember { mutableStateOf<Int?>(null) }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val windowWidth = LocalWindowWidthState.current
    val columnCount =
        when {
            totalCount <= 1 -> 1
            windowWidth != WindowWidthSizeClass.Compact -> 3
            else -> 2
        }

    val allSelected = totalCount > 0 && selectedIndices.size == totalCount
    val canDownload =
        when (outputMode) {
            TikTokPhotoOutputMode.PHOTOS -> selectedIndices.isNotEmpty() || (includeAudio && hasAudio)
            TikTokPhotoOutputMode.VIDEO -> selectedIndices.isNotEmpty()
        }

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text =
                                if (selectedIndices.isEmpty()) {
                                    stringResource(R.string.tiktok_photos_title)
                                } else {
                                    stringResource(
                                        R.string.tiktok_photos_selected_count,
                                        selectedIndices.size,
                                        totalCount,
                                    )
                                },
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (post.author.isNotBlank()) {
                            Text(
                                text = "@${post.author}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onDismissRequest) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.close),
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
                    HorizontalDivider(modifier = Modifier.fillMaxWidth())
                    SingleChoiceSegmentedButtonRow(
                        modifier =
                            Modifier.fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp)
                    ) {
                        SegmentedButton(
                            selected = outputMode == TikTokPhotoOutputMode.PHOTOS,
                            onClick = {
                                if (outputMode != TikTokPhotoOutputMode.PHOTOS) {
                                    view.slightHapticFeedback()
                                    outputMode = TikTokPhotoOutputMode.PHOTOS
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                            icon = {
                                SegmentedButtonDefaults.Icon(
                                    active = outputMode == TikTokPhotoOutputMode.PHOTOS
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.PhotoLibrary,
                                        contentDescription = null,
                                        modifier = Modifier.size(SegmentedButtonDefaults.IconSize),
                                    )
                                }
                            },
                            label = {
                                Text(
                                    text = stringResource(R.string.tiktok_mode_photos),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                        SegmentedButton(
                            selected = outputMode == TikTokPhotoOutputMode.VIDEO,
                            onClick = {
                                if (outputMode != TikTokPhotoOutputMode.VIDEO) {
                                    view.slightHapticFeedback()
                                    outputMode = TikTokPhotoOutputMode.VIDEO
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                            icon = {
                                SegmentedButtonDefaults.Icon(
                                    active = outputMode == TikTokPhotoOutputMode.VIDEO
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Movie,
                                        contentDescription = null,
                                        modifier = Modifier.size(SegmentedButtonDefaults.IconSize),
                                    )
                                }
                            },
                            label = {
                                Text(
                                    text = stringResource(R.string.tiktok_mode_video),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier =
                                Modifier.heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .selectable(
                                        selected = allSelected,
                                        indication = null,
                                        interactionSource = remember { MutableInteractionSource() },
                                        onClick = {
                                            view.slightHapticFeedback()
                                            if (allSelected) {
                                                selectedIndices.clear()
                                            } else {
                                                selectedIndices.clear()
                                                selectedIndices.addAll(post.images.indices)
                                            }
                                        },
                                    )
                                    .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = allSelected,
                                onCheckedChange = null,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.select_all),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        if (hasAudio) {
                            if (outputMode == TikTokPhotoOutputMode.PHOTOS) {
                                FilterChip(
                                    selected = includeAudio,
                                    onClick = {
                                        view.slightHapticFeedback()
                                        includeAudio = !includeAudio
                                    },
                                    label = {
                                        Text(
                                            text = stringResource(R.string.tiktok_include_audio),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector =
                                                if (includeAudio) Icons.Outlined.Check
                                                else Icons.Outlined.MusicNote,
                                            contentDescription = null,
                                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                                        )
                                    },
                                )
                            } else {
                                Row(
                                    modifier = Modifier.padding(end = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.MusicNote,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = stringResource(R.string.tiktok_video_audio_included),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    val primaryLabel =
                        buildDownloadActionLabel(
                            selectedPhotoCount = selectedIndices.size,
                            includeAudio = includeAudio && hasAudio,
                            outputMode = outputMode,
                        )

                    Button(
                        modifier =
                            Modifier.fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp, top = 4.dp)
                                .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        enabled = canDownload,
                        onClick = {
                            view.slightHapticFeedback()
                            if (outputMode == TikTokPhotoOutputMode.VIDEO) {
                                TikTokPhotoUtil.enqueueVideoDownload(
                                    post = post,
                                    selectedSlideIndices = selectedIndices.sorted(),
                                )
                            } else {
                                TikTokPhotoUtil.enqueuePhotoDownload(
                                    post = post,
                                    selectedSlideIndices = selectedIndices.sorted(),
                                    includeAudio = includeAudio && hasAudio,
                                )
                            }
                            onDismissRequest()
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FileDownload,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = primaryLabel)
                    }
                }
            }
        },
    ) { paddings ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(columnCount),
            modifier = Modifier.fillMaxSize().padding(paddings),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (post.title.isNotBlank()) {
                        Text(
                            text = post.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text =
                                if (totalCount == 1) {
                                    stringResource(R.string.tiktok_photo_count_single)
                                } else {
                                    stringResource(R.string.tiktok_photo_count, totalCount)
                                },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (!post.musicTitle.isNullOrBlank()) {
                            Row(
                                modifier = Modifier.weight(1f, fill = false),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.MusicNote,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = post.musicTitle,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            itemsIndexed(
                items = post.images,
                key = { index, url -> "${index}_$url" },
            ) { index, imageUrl ->
                val isSelected = selectedIndices.contains(index)
                val toggleSelection: () -> Unit = {
                    view.slightHapticFeedback()
                    if (isSelected) selectedIndices.remove(index) else selectedIndices.add(index)
                }

                if (columnCount == 1) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        TikTokPhotoTile(
                            modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth(),
                            index = index,
                            totalCount = totalCount,
                            imageUrl = imageUrl,
                            selected = isSelected,
                            onToggle = toggleSelection,
                            onPreview = {
                                view.slightHapticFeedback()
                                previewIndex = index
                            },
                        )
                    }
                } else {
                    TikTokPhotoTile(
                        modifier = Modifier.fillMaxWidth(),
                        index = index,
                        totalCount = totalCount,
                        imageUrl = imageUrl,
                        selected = isSelected,
                        onToggle = toggleSelection,
                        onPreview = {
                            view.slightHapticFeedback()
                            previewIndex = index
                        },
                    )
                }
            }
        }
    }

    previewIndex?.let { initialIndex ->
        TikTokPhotoLightboxDialog(
            images = post.images,
            initialIndex = initialIndex.coerceIn(post.images.indices),
            selectedIndices = selectedIndices,
            onToggleSelect = { idx ->
                view.slightHapticFeedback()
                if (selectedIndices.contains(idx)) {
                    selectedIndices.remove(idx)
                } else {
                    selectedIndices.add(idx)
                }
            },
            onDismiss = { previewIndex = null },
        )
    }
}

@Composable
private fun buildDownloadActionLabel(
    selectedPhotoCount: Int,
    includeAudio: Boolean,
    outputMode: TikTokPhotoOutputMode,
): String {
    if (outputMode == TikTokPhotoOutputMode.VIDEO) {
        return if (selectedPhotoCount <= 1) {
            stringResource(R.string.tiktok_save_as_video_single)
        } else {
            stringResource(R.string.tiktok_save_as_video_multi, selectedPhotoCount)
        }
    }
    return when {
        selectedPhotoCount == 0 && includeAudio ->
            stringResource(R.string.tiktok_save_audio_only)
        selectedPhotoCount <= 1 && includeAudio ->
            stringResource(R.string.tiktok_save_photo_single_and_audio)
        includeAudio ->
            stringResource(R.string.tiktok_save_photos_and_audio, selectedPhotoCount)
        selectedPhotoCount == 1 ->
            stringResource(R.string.tiktok_save_photo_single)
        selectedPhotoCount > 1 ->
            stringResource(R.string.tiktok_save_photos, selectedPhotoCount)
        else ->
            stringResource(R.string.tiktok_save_photos, 0)
    }
}

@Composable
private fun TikTokPhotoTile(
    modifier: Modifier = Modifier,
    index: Int,
    totalCount: Int,
    imageUrl: String,
    selected: Boolean,
    onToggle: () -> Unit,
    onPreview: () -> Unit,
) {
    val isDark = LocalDarkTheme.current.isDarkTheme()
    val unselectedBorder =
        if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.10f)
    val borderStroke =
        if (selected) {
            BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(1.dp, unselectedBorder)
        }
    val tileDescription = stringResource(R.string.tiktok_photo_slide_label, index + 1, totalCount)
    var imageState by remember(imageUrl) {
        mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty)
    }

    Surface(
        modifier =
            modifier
                .aspectRatio(0.8f)
                .clip(RoundedCornerShape(14.dp))
                .semantics { contentDescription = tileDescription }
                .clickable(role = Role.Checkbox, onClick = onToggle),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = borderStroke,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AsyncImageImpl(
                model = imageUrl,
                contentDescription = tileDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onState = { imageState = it },
            )

            when (imageState) {
                is AsyncImagePainter.State.Loading,
                AsyncImagePainter.State.Empty -> {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center).size(28.dp),
                        strokeWidth = 2.5.dp,
                    )
                }

                is AsyncImagePainter.State.Error -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(26.dp),
                        )
                        Text(
                            text = stringResource(R.string.tiktok_photo_load_failed),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                is AsyncImagePainter.State.Success -> {}
            }

            if (!selected) {
                Box(
                    modifier =
                        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.20f))
                )
            }

            // Index badge: outer radius 14dp - padding 8dp = inner radius 6dp
            Box(
                modifier =
                    Modifier.align(Alignment.TopStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.68f))
                        .padding(horizontal = 7.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "${index + 1}",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                )
            }

            // Selection check badge
            Box(
                modifier =
                    Modifier.align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(26.dp)
                        .clip(CircleShape)
                        .then(
                            if (selected) {
                                Modifier.background(MaterialTheme.colorScheme.primary)
                            } else {
                                Modifier.background(Color.Black.copy(alpha = 0.50f))
                                    .border(1.5.dp, Color.White.copy(alpha = 0.90f), CircleShape)
                            }
                        ),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(
                        imageVector = Icons.Outlined.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            // Fullscreen preview button (>= 44dp hit target)
            IconButton(
                onClick = onPreview,
                modifier = Modifier.align(Alignment.BottomEnd).size(44.dp),
            ) {
                Box(
                    modifier =
                        Modifier.size(30.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.68f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Fullscreen,
                        contentDescription = stringResource(R.string.tiktok_preview_photo, index + 1),
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TikTokPhotoLightboxDialog(
    images: List<String>,
    initialIndex: Int,
    selectedIndices: List<Int>,
    onToggleSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = initialIndex) { images.size }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.94f))) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                var pageState by remember(images[page]) {
                    mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty)
                }
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    AsyncImageImpl(
                        model = images[page],
                        contentDescription =
                            stringResource(R.string.tiktok_photo_slide_label, page + 1, images.size),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                        onState = { pageState = it },
                    )
                    when (pageState) {
                        is AsyncImagePainter.State.Loading,
                        AsyncImagePainter.State.Empty -> CircularProgressIndicator(color = Color.White)
                        is AsyncImagePainter.State.Error -> {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(32.dp),
                                )
                                Text(
                                    text = stringResource(R.string.tiktok_photo_load_failed),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White,
                                )
                            }
                        }

                        is AsyncImagePainter.State.Success -> {}
                    }
                }
            }

            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.close),
                        tint = Color.White,
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                Text(
                    text = "${pagerState.currentPage + 1} / ${images.size}",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                )

                Spacer(modifier = Modifier.weight(1f))

                val currentPage = pagerState.currentPage
                val currentSelected = selectedIndices.contains(currentPage)
                Surface(
                    modifier =
                        Modifier.heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(50))
                            .clickable { onToggleSelect(currentPage) },
                    shape = RoundedCornerShape(50),
                    color =
                        if (currentSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            Color.Black.copy(alpha = 0.65f)
                        },
                    border =
                        if (currentSelected) null
                        else BorderStroke(1.dp, Color.White.copy(alpha = 0.70f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (currentSelected) {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            text =
                                stringResource(
                                    if (currentSelected) R.string.tiktok_photo_selected
                                    else R.string.tiktok_photo_select
                                ),
                            style = MaterialTheme.typography.labelLarge,
                            color =
                                if (currentSelected) MaterialTheme.colorScheme.onPrimary
                                else Color.White,
                        )
                    }
                }
            }
        }
    }
}
