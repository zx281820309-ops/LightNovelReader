package indi.dmzz_yyhyy.lightnovelreader.ui.home.bookshelf.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults.SecondaryIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.promeg.pinyinhelper.Pinyin
import com.valentinilk.shimmer.ShimmerBounds
import com.valentinilk.shimmer.rememberShimmer
import com.valentinilk.shimmer.unclippedBoundsInWindow
import indi.dmzz_yyhyy.lightnovelreader.R
import indi.dmzz_yyhyy.lightnovelreader.ui.components.BookCardItem
import indi.dmzz_yyhyy.lightnovelreader.ui.components.Cover
import indi.dmzz_yyhyy.lightnovelreader.ui.components.EmptyPage
import indi.dmzz_yyhyy.lightnovelreader.utils.bottomBarPadding
import indi.dmzz_yyhyy.lightnovelreader.utils.bottomBarSpacer
import indi.dmzz_yyhyy.lightnovelreader.utils.navigationBarSpacer
import io.nightfish.lightnovelreader.api.book.BookInformation
import io.nightfish.lightnovelreader.api.book.BookVolumes
import io.nightfish.lightnovelreader.api.book.UserReadingData
import io.nightfish.lightnovelreader.api.bookshelf.BookshelfBookMetadata
import io.nightfish.lightnovelreader.api.bookshelf.BookshelfSortType
import kotlinx.coroutines.delay
import java.text.Collator
import java.time.LocalDateTime
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookshelfHomeContent(
    uiState: BookshelfHomeUiState,
    dataSources: BookshelfHomeDataSources,
    listState: LazyListState,
    scrollBehavior: TopAppBarScrollBehavior,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = !uiState.selectMode,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            if (uiState.bookshelfList.isNotEmpty()) {
                val selectedIndex = uiState.selectedTabIndex
                    .takeIf { it in uiState.bookshelfList.indices } ?: 0

                PrimaryScrollableTabRow(
                    selectedTabIndex = selectedIndex,
                    edgePadding = 0.dp,
                    indicator = {
                        SecondaryIndicator(
                            modifier = Modifier
                                .tabIndicatorOffset(
                                    selectedTabIndex = selectedIndex,
                                    matchContentSize = true
                                )
                                .height(4.dp)
                                .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)),
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                ) {
                    uiState.bookshelfList.forEach { bookshelf ->
                        Tab(
                            selected = uiState.selectedBookshelfId == bookshelf.id,
                            onClick = {
                                if (!uiState.selectMode) uiState.changePage(bookshelf.id)
                            },
                            text = {
                                Text(
                                    text = bookshelf.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        )
                    }
                }
            }
        }

        val allBookIds = remember(uiState.selectedBookshelf.allBookIds) {
            uiState.selectedBookshelf.allBookIds.toList()
        }
        val bookInfoMap = linkedMapOf<String, BookInformation>()
        allBookIds.forEach { id ->
            val infoFlow = remember(id) { dataSources.getBookInfoFlow(id) }
            val info by infoFlow.collectAsStateWithLifecycle()
            bookInfoMap[id] = info
        }
        val bookMetadataMap = linkedMapOf<String, BookshelfBookMetadata?>()
        allBookIds.forEach { id ->
            val metadataFlow = remember(id) { dataSources.getBookMetadataFlow(id) }
            val metadata by metadataFlow.collectAsStateWithLifecycle()
            bookMetadataMap[id] = metadata
        }

        val updatedIds = sortBookIds(
            sourceIds = uiState.selectedBookshelf.updatedBookIds,
            allBookIds = allBookIds,
            sortType = uiState.selectedBookshelf.sortType,
            sortReversed = uiState.selectedBookshelf.sortReversed,
            bookInfoMap = bookInfoMap,
            bookMetadataMap = bookMetadataMap
        )
        val pinnedIds = sortBookIds(
            sourceIds = uiState.selectedBookshelf.pinnedBookIds,
            allBookIds = allBookIds,
            sortType = uiState.selectedBookshelf.sortType,
            sortReversed = uiState.selectedBookshelf.sortReversed,
            bookInfoMap = bookInfoMap,
            bookMetadataMap = bookMetadataMap
        )
        val visibleAllIds = sortBookIds(
            sourceIds = allBookIds,
            allBookIds = allBookIds,
            sortType = uiState.selectedBookshelf.sortType,
            sortReversed = uiState.selectedBookshelf.sortReversed,
            bookInfoMap = bookInfoMap,
            bookMetadataMap = bookMetadataMap
        )

        val selectedBookIdSet = uiState.selectedBookIds.toHashSet()
        val onLongPress: (String) -> Unit = { bookId ->
            if (!uiState.selectMode) {
                uiState.onEnableSelectMode()
            }
            uiState.changeBookSelectState(bookId)
        }
        var initialScrollApplied by remember(uiState.selectedBookshelfId) { mutableStateOf(false) }
        var showEmptyPage by remember { mutableStateOf(allBookIds.isEmpty()) }

        LaunchedEffect(uiState.selectedBookshelfId, allBookIds.isNotEmpty()) {
            if (initialScrollApplied || allBookIds.isEmpty()) return@LaunchedEffect
            listState.scrollToItem(0)
            initialScrollApplied = true
        }
        LaunchedEffect(allBookIds) {
            if (allBookIds.isEmpty()) {
                delay(140)
                showEmptyPage = true
            } else {
                showEmptyPage = false
            }
        }
        val shimmerInstance = rememberShimmer(ShimmerBounds.Custom)
        val density = LocalDensity.current
        val lineHeight = MaterialTheme.typography.titleMedium.lineHeight
        val titleHeight = with(density) { (lineHeight * 2.2f).toDp() }
        var expandedScrollKey by remember(uiState.selectedBookshelfId, uiState.viewMode) {
            mutableStateOf<String?>(null)
        }

        AnimatedVisibility(
            visible = showEmptyPage,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            EmptyPage(
                modifier = Modifier
                    .navigationBarsPadding()
                    .bottomBarPadding(),
                icon = painterResource(R.drawable.bookmarks_90px),
                title = stringResource(R.string.nothing_here),
                description = stringResource(R.string.nothing_here_desc_bookshelf)
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .onGloballyPositioned { layoutCoordinates ->
                    shimmerInstance.updateBounds(layoutCoordinates.unclippedBoundsInWindow())
                },
            state = listState
        ) {
            if (updatedIds.isNotEmpty()) {
                stickyHeader(key = "header_updated") {
                    CollapseHeader(
                        modifier = Modifier.animateItem(),
                        icon = painterResource(R.drawable.autorenew_24px),
                        title = stringResource(R.string.bookshelf_group_label_updated),
                        count = updatedIds.size,
                        expanded = uiState.updatedExpanded,
                        onToggleExpand = { uiState.updatedExpanded = !uiState.updatedExpanded }
                    )
                }
                bookshelfGroupItems(
                    groupKeyPrefix = "updated",
                    ids = updatedIds,
                    expanded = uiState.updatedExpanded,
                    viewMode = uiState.viewMode,
                    showLatestChapter = true,
                    bookInfoMap = bookInfoMap,
                    dataSources = dataSources,
                    selectedBookIdSet = selectedBookIdSet,
                    selectMode = uiState.selectMode,
                    bookLastChapterTitleMap = uiState.bookLastChapterTitleMap,
                    titleHeight = titleHeight,
                    shimmer = shimmerInstance,
                    expandedScrollKey = expandedScrollKey,
                    scrollAutoLocate = uiState.scrollAutoLocate,
                    onToggleScrollKey = { key ->
                        expandedScrollKey = if (expandedScrollKey == key) null else key
                    },
                    onBookClick = uiState.onBookClick,
                    onBookVolumeClick = uiState.onBookVolumeClick,
                    onBookSelect = uiState.changeBookSelectState,
                    onLongPress = onLongPress
                )
            }

            if (pinnedIds.isNotEmpty()) {
                stickyHeader(key = "header_pinned") {
                    CollapseHeader(
                        modifier = Modifier.animateItem(),
                        icon = painterResource(R.drawable.keep_24px),
                        title = stringResource(R.string.bookshelf_group_label_pinned),
                        count = pinnedIds.size,
                        expanded = uiState.pinnedExpanded,
                        onToggleExpand = { uiState.pinnedExpanded = !uiState.pinnedExpanded }
                    )
                }
                bookshelfGroupItems(
                    groupKeyPrefix = "pinned",
                    ids = pinnedIds,
                    expanded = uiState.pinnedExpanded,
                    viewMode = uiState.viewMode,
                    showLatestChapter = false,
                    bookInfoMap = bookInfoMap,
                    dataSources = dataSources,
                    selectedBookIdSet = selectedBookIdSet,
                    selectMode = uiState.selectMode,
                    bookLastChapterTitleMap = uiState.bookLastChapterTitleMap,
                    titleHeight = titleHeight,
                    shimmer = shimmerInstance,
                    expandedScrollKey = expandedScrollKey,
                    scrollAutoLocate = uiState.scrollAutoLocate,
                    onToggleScrollKey = { key ->
                        expandedScrollKey = if (expandedScrollKey == key) null else key
                    },
                    onBookClick = uiState.onBookClick,
                    onBookVolumeClick = uiState.onBookVolumeClick,
                    onBookSelect = uiState.changeBookSelectState,
                    onLongPress = onLongPress
                )
            }

            if (visibleAllIds.isNotEmpty()) {
                stickyHeader(key = "header_all") {
                    CollapseHeader(
                        modifier = Modifier.animateItem(),
                        icon = painterResource(R.drawable.outline_bookmark_24px),
                        title = stringResource(R.string.bookshelf_group_label_all),
                        count = visibleAllIds.size,
                        expanded = uiState.allExpanded,
                        onToggleExpand = { uiState.allExpanded = !uiState.allExpanded }
                    )
                }
                bookshelfGroupItems(
                    groupKeyPrefix = "book",
                    ids = visibleAllIds,
                    expanded = uiState.allExpanded,
                    viewMode = uiState.viewMode,
                    showLatestChapter = false,
                    bookInfoMap = bookInfoMap,
                    dataSources = dataSources,
                    selectedBookIdSet = selectedBookIdSet,
                    selectMode = uiState.selectMode,
                    bookLastChapterTitleMap = uiState.bookLastChapterTitleMap,
                    titleHeight = titleHeight,
                    shimmer = shimmerInstance,
                    expandedScrollKey = expandedScrollKey,
                    scrollAutoLocate = uiState.scrollAutoLocate,
                    onToggleScrollKey = { key ->
                        expandedScrollKey = if (expandedScrollKey == key) null else key
                    },
                    onBookClick = uiState.onBookClick,
                    onBookVolumeClick = uiState.onBookVolumeClick,
                    onBookSelect = uiState.changeBookSelectState,
                    onLongPress = onLongPress
                )
                item(key = "footer_all") {
                    CollapsibleBookItem(
                        visible = uiState.allExpanded,
                        modifier = Modifier.animateItem()
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                modifier = Modifier.padding(vertical = 18.dp),
                                text = stringResource(R.string.n_books, allBookIds.size),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.W600,
                                color = MaterialTheme.colorScheme.outline
                            )
                            Spacer(Modifier.height(20.dp))
                        }
                    }
                }
            }

            navigationBarSpacer()
            bottomBarSpacer()
        }
    }
}

@Composable
private fun BookshelfBookCard(
    id: String,
    info: BookInformation,
    selected: Boolean,
    selectMode: Boolean,
    latestChapterTitle: String?,
    titleHeight: androidx.compose.ui.unit.Dp,
    shimmer: com.valentinilk.shimmer.Shimmer,
    onBookClick: (String) -> Unit,
    onBookSelect: (String) -> Unit,
    onLongPress: (String) -> Unit,
) {
    BookCardItem(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(vertical = 6.dp),
        bookInformation = info,
        selected = selected,
        collected = false,
        onClick = {
            if (!selectMode) onBookClick(id)
            else onBookSelect(id)
        },
        onLongPress = { onLongPress(id) },
        latestChapterTitle = latestChapterTitle,
        shimmer = shimmer,
        titleHeight = titleHeight
    )
}

@Composable
private fun CollapsibleBookItem(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = expandVertically(
            animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
            expandFrom = Alignment.Top
        ) + fadeIn(animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)),
        exit = shrinkVertically(
            animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
            shrinkTowards = Alignment.Top
        ) + fadeOut(animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing))
    ) {
        content()
    }
}

@Composable
private fun CollapseHeader(
    modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.painter.Painter,
    title: String,
    count: Int,
    expanded: Boolean,
    onToggleExpand: () -> Unit
) {
    val containerColor by animateColorAsState(
        targetValue = if (expanded) {
            MaterialTheme.colorScheme.surfaceContainerLow
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = tween(durationMillis = 220),
        label = "collapseHeaderBg"
    )
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 0f else 180f,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "collapseArrowRotation"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onToggleExpand),
            shape = RoundedCornerShape(14.dp),
            color = containerColor,
            border = BorderStroke(
                width = 0.8.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.38f)
            ),
            shadowElevation = 0.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .padding(start = 10.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Keep exact original icon badge style
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        modifier = Modifier.size(16.dp),
                        painter = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.W600
                )
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f)
                ) {
                    Text(
                        text = count.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp)
                    )
                }
                Spacer(Modifier.weight(1f))
                Icon(
                    modifier = Modifier
                        .rotate(rotation)
                        .padding(6.dp),
                    painter = painterResource(R.drawable.keyboard_arrow_up_24px),
                    contentDescription = "expand",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun LazyListScope.bookshelfGroupItems(
    groupKeyPrefix: String,
    ids: List<String>,
    expanded: Boolean,
    viewMode: BookshelfViewMode,
    showLatestChapter: Boolean,
    bookInfoMap: Map<String, BookInformation>,
    dataSources: BookshelfHomeDataSources,
    selectedBookIdSet: Set<String>,
    selectMode: Boolean,
    bookLastChapterTitleMap: Map<String, String>,
    titleHeight: androidx.compose.ui.unit.Dp,
    shimmer: com.valentinilk.shimmer.Shimmer,
    expandedScrollKey: String?,
    scrollAutoLocate: Boolean,
    onToggleScrollKey: (String) -> Unit,
    onBookClick: (String) -> Unit,
    onBookVolumeClick: (String, String) -> Unit,
    onBookSelect: (String) -> Unit,
    onLongPress: (String) -> Unit
) {
    if (viewMode == BookshelfViewMode.GRID) {
        val rows = ids.chunked(3)
        items(
            items = rows,
            key = { row -> "${groupKeyPrefix}_grid_${row.first()}" },
            contentType = { "book_grid_row" }
        ) { rowIds ->
            CollapsibleBookItem(
                visible = expanded,
                modifier = Modifier.animateItem()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    rowIds.forEach { id ->
                        val info = bookInfoMap[id] ?: BookInformation.empty(id)
                        PureCoverGridTile(
                            modifier = Modifier.weight(1f),
                            info = info,
                            selected = selectedBookIdSet.contains(id),
                            onClick = {
                                if (!selectMode) onBookClick(id)
                                else onBookSelect(id)
                            },
                            onLongPress = { onLongPress(id) }
                        )
                    }
                    repeat(3 - rowIds.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        return
    }

    items(ids, key = { "${groupKeyPrefix}_$it" }, contentType = { "book_card" }) { id ->
        val itemKey = "${groupKeyPrefix}_$id"
        val isScrollExpanded = viewMode == BookshelfViewMode.SCROLL && !selectMode && expandedScrollKey == itemKey
        CollapsibleBookItem(
            visible = expanded,
            modifier = Modifier.animateItem()
        ) {
            val info = bookInfoMap[id] ?: BookInformation.empty(id)
            val needVolumes = showLatestChapter || isScrollExpanded
            val volumesFlow = remember(id, needVolumes) {
                if (needVolumes) dataSources.getBookVolumesFlow(id) else null
            }
            val volumesState = volumesFlow?.collectAsStateWithLifecycle()
            val volumes = volumesState?.value ?: BookVolumes.empty(id)
            val latestTitle = if (showLatestChapter) {
                if (volumes.volumes.isNotEmpty() && volumes.volumes.last().chapters.isNotEmpty()) {
                    "${volumes.volumes.last().volumeTitle} ${volumes.volumes.last().chapters.last().title}"
                } else {
                    bookLastChapterTitleMap[id]
                }
            } else null

            Column(modifier = Modifier.fillMaxWidth()) {
                // Keep exact original book card row completely unchanged!
                BookshelfBookCard(
                    id = id,
                    info = info,
                    selected = selectedBookIdSet.contains(id),
                    selectMode = selectMode,
                    latestChapterTitle = latestTitle,
                    titleHeight = titleHeight,
                    shimmer = shimmer,
                    onBookClick = { bookId ->
                        if (viewMode == BookshelfViewMode.SCROLL) {
                            onToggleScrollKey(itemKey)
                        } else {
                            onBookClick(bookId)
                        }
                    },
                    onBookSelect = onBookSelect,
                    onLongPress = onLongPress
                )

                if (viewMode == BookshelfViewMode.SCROLL) {
                    val readingDataFlow = remember(id) { dataSources.getUserReadingDataFlow(id) }
                    val userReadingData by readingDataFlow.collectAsStateWithLifecycle()
                    BookshelfVolumeScroll(
                        visible = isScrollExpanded,
                        volumes = volumes,
                        userReadingData = userReadingData,
                        autoLocate = scrollAutoLocate,
                        onClickVolume = { volumeId ->
                            onBookVolumeClick(id, volumeId)
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PureCoverGridTile(
    modifier: Modifier = Modifier,
    info: BookInformation,
    selected: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit
) {
    BoxWithConstraints(
        modifier = modifier
            .aspectRatio(0.71f)
            .clip(RoundedCornerShape(10.dp))
            .border(
                width = if (selected) 2.dp else 0.6.dp,
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                shape = RoundedCornerShape(10.dp)
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongPress
            )
    ) {
        Cover(
            width = maxWidth,
            height = maxHeight,
            uri = info.coverUri,
            rounded = 10.dp
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.check_24px),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
private fun BookshelfVolumeScroll(
    visible: Boolean,
    volumes: BookVolumes,
    userReadingData: UserReadingData,
    autoLocate: Boolean,
    onClickVolume: (volumeId: String) -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(
            animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing),
            expandFrom = Alignment.Top
        ) + fadeIn(animationSpec = tween(durationMillis = 240)),
        exit = shrinkVertically(
            animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
            shrinkTowards = Alignment.Top
        ) + fadeOut(animationSpec = tween(durationMillis = 160))
    ) {
        val volumeList = volumes.volumes
        val readingVolumeIndex = remember(volumeList, userReadingData.lastReadChapterId, userReadingData.maxChapterReadingProgressMap) {
            val byLast = if (userReadingData.lastReadChapterId.isNotBlank()) {
                volumeList.indexOfFirst { vol ->
                    vol.chapters.any { it.id == userReadingData.lastReadChapterId }
                }
            } else -1
            if (byLast >= 0) byLast
            else volumeList.indexOfLast { vol ->
                vol.chapters.any { ch ->
                    (userReadingData.maxChapterReadingProgressMap[ch.id]
                        ?: userReadingData.currentChapterReadingProgressMap[ch.id] ?: 0f) > 0f
                }
            }
        }

        val volListState = rememberLazyListState()
        LaunchedEffect(visible, autoLocate, readingVolumeIndex, volumeList.size) {
            if (visible && autoLocate && readingVolumeIndex > 0 && readingVolumeIndex < volumeList.size) {
                delay(120)
                volListState.animateScrollToItem(readingVolumeIndex)
            }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(
                width = 0.8.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            )
        ) {
            if (volumeList.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 18.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.bookshelf_scroll_loading_volumes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    state = volListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 312.dp)
                ) {
                    items(
                        items = volumeList,
                        key = { it.volumeId }
                    ) { volume ->
                        val isCurrent = readingVolumeIndex >= 0 &&
                            volumeList.getOrNull(readingVolumeIndex)?.volumeId == volume.volumeId
                        val progress = remember(
                            volume.volumeId,
                            userReadingData.maxChapterReadingProgressMap,
                            userReadingData.currentChapterReadingProgressMap
                        ) {
                            if (volume.chapters.isEmpty()) 0f
                            else {
                                val sum = volume.chapters.sumOf { ch ->
                                    val p = userReadingData.maxChapterReadingProgressMap[ch.id]
                                        ?: userReadingData.currentChapterReadingProgressMap[ch.id]
                                        ?: 0f
                                    p.coerceIn(0f, 1f).toDouble()
                                }
                                (sum / volume.chapters.size.toDouble()).toFloat().coerceIn(0f, 1f)
                            }
                        }
                        val pct = (progress * 100f).toInt()

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onClickVolume(volume.volumeId) }
                                .padding(horizontal = 14.dp, vertical = 11.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isCurrent) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary)
                                    )
                                    Spacer(Modifier.width(7.dp))
                                }
                                Text(
                                    text = volume.volumeTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (isCurrent) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "$pct%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isCurrent) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    painter = painterResource(R.drawable.arrow_forward_ios_24px),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp)
                            )
                        }
                        if (volume.volumeId != volumeList.last().volumeId) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                thickness = 0.6.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun sortBookIds(
    sourceIds: List<String>,
    allBookIds: List<String>,
    sortType: BookshelfSortType,
    sortReversed: Boolean,
    bookInfoMap: Map<String, BookInformation>,
    bookMetadataMap: Map<String, BookshelfBookMetadata?>
): List<String> {
    val stableIndexMap = allBookIds.withIndex().associate { it.value to it.index }
    val sourceIdSet = sourceIds.toHashSet()
    val locale = Locale.getDefault()
    val collator = Collator.getInstance(locale)
    val sortedIds = when (sortType) {
        BookshelfSortType.Default -> allBookIds.filter(sourceIdSet::contains)
        BookshelfSortType.Latest -> sourceIds.sortedWith(
            compareByDescending<String> {
                bookMetadataMap[it]?.lastUpdate ?: LocalDateTime.MIN
            }.thenBy { stableIndexMap[it] ?: Int.MAX_VALUE }
        )
        BookshelfSortType.Name -> sourceIds.sortedWith(
            Comparator { left, right ->
                val leftTitle = bookInfoMap[left]?.title.orEmpty()
                val rightTitle = bookInfoMap[right]?.title.orEmpty()
                val nameCompare = collator.compare(
                    titleSortKey(leftTitle, locale),
                    titleSortKey(rightTitle, locale)
                )
                if (nameCompare != 0) {
                    nameCompare
                } else {
                    (stableIndexMap[left] ?: Int.MAX_VALUE).compareTo(stableIndexMap[right] ?: Int.MAX_VALUE)
                }
            }
        )
        BookshelfSortType.WordCount -> sourceIds.sortedWith(
            compareByDescending<String> {
                bookInfoMap[it]?.wordCount?.count ?: Int.MIN_VALUE
            }.thenBy { stableIndexMap[it] ?: Int.MAX_VALUE }
        )
    }
    return if (sortType != BookshelfSortType.Default && sortReversed) {
        sortedIds.reversed()
    } else {
        sortedIds
    }
}

private fun titleSortKey(
    title: String,
    locale: Locale
): String {
    if (title.any { Pinyin.isChinese(it) }) {
        return Pinyin.toPinyin(title, "").lowercase(locale)
    }
    return title.lowercase(locale)
}
