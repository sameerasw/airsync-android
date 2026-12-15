package com.sameerasw.airsync.presentation.ui.activities

import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Base64
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.lifecycleScope
import com.sameerasw.airsync.R
import com.sameerasw.airsync.presentation.ui.components.AirSyncFloatingToolbar
import com.sameerasw.airsync.presentation.ui.models.AirSyncTab
import com.sameerasw.airsync.presentation.ui.modifiers.BlurDirection
import com.sameerasw.airsync.presentation.ui.modifiers.progressiveBlur
import com.sameerasw.airsync.ui.theme.AirSyncTheme
import com.sameerasw.airsync.utils.HapticUtil
import com.sameerasw.airsync.utils.JsonUtil
import com.sameerasw.airsync.utils.WebSocketUtil
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Experimental grid of recent photos and videos, meant to be opened on the mirrored screen only.
 * A long press announces the file to the Mac so it can start a native drag once the pointer
 * leaves the mirror window.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
class MirrorMediaGridActivity : ComponentActivity() {

    private data class MediaItem(
        val uri: Uri,
        val path: String,
        val name: String,
        val mime: String,
        val isVideo: Boolean,
        val timeMillis: Long
    )

    private sealed interface GridEntry {
        data class Header(val label: String) : GridEntry
        data class Media(val item: MediaItem) : GridEntry
    }

    private val closeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        registerCloseReceiver()
        WebSocketUtil.sendMessage(JsonUtil.createMediaGridStateJson(true))
        lifecycleScope.launch {
            WebSocketUtil.connectionState.collect { connected -> if (!connected) finish() }
        }

        val items = loadRecentMedia(this)
        setContent {
            AirSyncTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    MediaScreen(items)
                }
            }
        }
    }

    private fun registerCloseReceiver() {
        registerReceiver(
            closeReceiver,
            IntentFilter(ACTION_CLOSE),
            "android.permission.DUMP",
            null,
            RECEIVER_EXPORTED
        )
    }

    override fun onDestroy() {
        unregisterReceiver(closeReceiver)
        WebSocketUtil.sendMessage(JsonUtil.createMediaGridStateJson(false))
        super.onDestroy()
    }

    companion object {
        const val ACTION_CLOSE = "com.sameerasw.airsync.action.CLOSE_MEDIA_GRID"
    }

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun MediaScreen(items: List<MediaItem>) {
        val context = LocalContext.current
        val density = LocalDensity.current
        var selectedTab by remember { mutableIntStateOf(0) }
        var expanded by remember { mutableStateOf<MediaItem?>(null) }
        val gridState = rememberLazyGridState()
        val backProgress = remember { Animatable(0f) }

        PredictiveBackHandler(enabled = expanded != null) { progress ->
            try {
                progress.collect { backProgress.snapTo(it.progress) }
                expanded = null
            } catch (cancelled: CancellationException) {
                backProgress.animateTo(0f, spring())
            }
        }
        LaunchedEffect(expanded) { if (expanded != null) backProgress.snapTo(0f) }
        val thumbnails = remember { mutableStateMapOf<Uri, Bitmap>() }

        val tabs = remember {
            listOf(
                AirSyncTab(R.string.tab_media_all, Icons.Rounded.PhotoLibrary, 0),
                AirSyncTab(R.string.tab_media_photos, Icons.Rounded.Image, 1),
                AirSyncTab(R.string.tab_media_videos, Icons.Rounded.Videocam, 2)
            )
        }
        val entries = remember(items, selectedTab) {
            val visible = when (selectedTab) {
                1 -> items.filterNot { it.isVideo }
                2 -> items.filter { it.isVideo }
                else -> items
            }
            groupByTime(context, visible)
        }
        val statusBarPx = with(density) { WindowInsets.statusBars.asPaddingValues().calculateTopPadding().toPx() }
        val bottomBlurPx = with(density) { 180.dp.toPx() }

        LaunchedEffect(selectedTab) { gridState.scrollToItem(0) }

        SharedTransitionLayout {
            AnimatedContent(targetState = expanded, label = "media_expand") { current ->
                Box(modifier = Modifier.fillMaxSize()) {
                    if (current == null) {
                        if (entries.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(stringResource(R.string.mirror_media_grid_empty))
                            }
                        } else {
                            MediaGrid(
                                entries = entries,
                                state = gridState,
                                thumbnails = thumbnails,
                                showVideoBadge = selectedTab == 0,
                                sharedScope = this@SharedTransitionLayout,
                                animatedScope = this@AnimatedContent,
                                onOpen = { expanded = it },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .progressiveBlur(blurRadius = 40f, height = statusBarPx * 1.15f, direction = BlurDirection.TOP)
                                    .progressiveBlur(blurRadius = 40f, height = bottomBlurPx, direction = BlurDirection.BOTTOM)
                            )
                        }

                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
                                .zIndex(2f),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            AirSyncFloatingToolbar(
                                currentPage = selectedTab,
                                tabs = tabs,
                                onTabSelected = { selectedTab = it }
                            )
                        }
                    } else {
                        FullScreenMedia(
                            item = current,
                            thumbnails = thumbnails,
                            sharedScope = this@SharedTransitionLayout,
                            animatedScope = this@AnimatedContent,
                            backProgress = backProgress.value,
                            onClose = { expanded = null }
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun MediaGrid(
        entries: List<GridEntry>,
        state: LazyGridState,
        thumbnails: SnapshotStateMap<Uri, Bitmap>,
        showVideoBadge: Boolean,
        sharedScope: SharedTransitionScope,
        animatedScope: AnimatedVisibilityScope,
        onOpen: (MediaItem) -> Unit,
        modifier: Modifier
    ) {
        val insets = WindowInsets.systemBars.asPaddingValues()
        LazyVerticalGrid(
            state = state,
            columns = GridCells.Adaptive(minSize = 96.dp),
            contentPadding = PaddingValues(
                start = 4.dp,
                end = 4.dp,
                top = insets.calculateTopPadding() + 4.dp,
                bottom = insets.calculateBottomPadding() + 96.dp
            ),
            modifier = modifier
        ) {
            items(
                items = entries,
                key = {
                    when (it) {
                        is GridEntry.Header -> "header_${it.label}"
                        is GridEntry.Media -> it.item.uri.toString()
                    }
                },
                span = {
                    when (it) {
                        is GridEntry.Header -> GridItemSpan(maxLineSpan)
                        is GridEntry.Media -> GridItemSpan(1)
                    }
                }
            ) { entry ->
                when (entry) {
                    is GridEntry.Header -> Text(
                        text = entry.label,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 6.dp)
                    )

                    is GridEntry.Media -> MediaCell(
                        item = entry.item,
                        thumbnails = thumbnails,
                        showVideoBadge = showVideoBadge,
                        sharedScope = sharedScope,
                        animatedScope = animatedScope,
                        onOpen = onOpen
                    )
                }
            }
        }
    }

    @Composable
    private fun MediaCell(
        item: MediaItem,
        thumbnails: SnapshotStateMap<Uri, Bitmap>,
        showVideoBadge: Boolean,
        sharedScope: SharedTransitionScope,
        animatedScope: AnimatedVisibilityScope,
        onOpen: (MediaItem) -> Unit
    ) {
        val context = LocalContext.current
        val haptics = LocalHapticFeedback.current
        val scope = rememberCoroutineScope()
        val density = LocalDensity.current
        val metrics = context.resources.displayMetrics
        val edgePx = with(density) { 8.dp.toPx() }

        val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
        val scale = remember { Animatable(1f) }
        val alpha = remember { Animatable(1f) }
        var cellPosition by remember { mutableStateOf(Offset.Zero) }
        var cellWidth by remember { mutableFloatStateOf(1f) }
        var pointerInRoot by remember { mutableStateOf(Offset.Zero) }

        LaunchedEffect(item.uri) {
            if (thumbnails[item.uri] == null) {
                withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.loadThumbnail(item.uri, Size(320, 320), null) }.getOrNull()
                }?.let { thumbnails[item.uri] = it }
            }
        }
        val bitmap = thumbnails[item.uri]

        val lift = spring<Float>(dampingRatio = 0.55f, stiffness = Spring.StiffnessMedium)

        Box(
            modifier = Modifier
                .padding(2.dp)
                .aspectRatio(1f)
                .zIndex(if (scale.value != 1f || offset.value != Offset.Zero) 1f else 0f)
                .onGloballyPositioned {
                    cellPosition = it.positionInRoot()
                    cellWidth = it.size.width.toFloat()
                }
                .pointerInput(item.uri) {
                    detectTapGestures(onTap = { onOpen(item) })
                }
                .pointerInput(item.uri, "drag") {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { start ->
                            pointerInRoot = cellPosition + start
                            HapticUtil.performClick(haptics)
                            scope.launch { scale.animateTo(1.2f, lift) }
                            WebSocketUtil.sendMessage(
                                JsonUtil.createMediaDragStartJson(
                                    path = item.path,
                                    name = item.name,
                                    mime = item.mime,
                                    thumbnailBase64 = encodeThumbnail(bitmap),
                                    sizeFraction = cellWidth * 1.2f / metrics.widthPixels
                                )
                            )
                        },
                        onDrag = { change, delta ->
                            change.consume()
                            pointerInRoot = cellPosition + change.position + offset.value
                            scope.launch { offset.snapTo(offset.value + delta) }
                        },
                        onDragEnd = {
                            val atEdge = pointerInRoot.x < edgePx || pointerInRoot.y < edgePx ||
                                pointerInRoot.x > metrics.widthPixels - edgePx ||
                                pointerInRoot.y > metrics.heightPixels - edgePx
                            scope.launch {
                                if (atEdge) {
                                    launch { scale.animateTo(0.5f, tween(220)) }
                                    alpha.animateTo(0f, tween(220))
                                    offset.snapTo(Offset.Zero)
                                    scale.snapTo(1f)
                                    alpha.animateTo(1f, tween(350))
                                } else {
                                    launch { scale.animateTo(1f, spring(dampingRatio = 0.7f)) }
                                    offset.animateTo(Offset.Zero, spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow))
                                }
                            }
                        },
                        onDragCancel = {
                            scope.launch {
                                launch { scale.animateTo(1f, spring()) }
                                offset.animateTo(Offset.Zero, spring())
                            }
                        }
                    )
                }
                .graphicsLayer {
                    translationX = offset.value.x
                    translationY = offset.value.y
                    scaleX = scale.value
                    scaleY = scale.value
                    this.alpha = alpha.value
                    shadowElevation = (scale.value - 1f) * 120f
                    shape = RoundedCornerShape(16.dp)
                    clip = true
                }
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
        ) {
            val cornerRadius by animatedScope.transition.animateDp(label = "cell_corner") { state ->
                if (state == EnterExitState.Visible) 16.dp else 0.dp
            }
            with(sharedScope) {
                bitmap?.let {
                    Image(
                        bitmap = remember(it) { it.asImageBitmap() },
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .sharedBounds(
                                sharedContentState = rememberSharedContentState(key = item.uri.toString()),
                                animatedVisibilityScope = animatedScope
                            )
                            .clip(RoundedCornerShape(cornerRadius))
                    )
                }
            }
            if (item.isVideo && showVideoBadge) {
                Icon(
                    imageVector = Icons.Rounded.Videocam,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .padding(3.dp)
                        .size(14.dp)
                )
            }
        }
    }

    @Composable
    private fun FullScreenMedia(
        item: MediaItem,
        thumbnails: SnapshotStateMap<Uri, Bitmap>,
        sharedScope: SharedTransitionScope,
        animatedScope: AnimatedVisibilityScope,
        backProgress: Float,
        onClose: () -> Unit
    ) {
        val context = LocalContext.current
        val preview = thumbnails[item.uri]
        val large = produceState<Bitmap?>(null, item.uri) {
            value = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.loadThumbnail(item.uri, Size(1440, 1440), null) }.getOrNull()
            }
        }.value
        val shown = large ?: preview
        val cornerRadius by animatedScope.transition.animateDp(label = "full_corner") { state ->
            if (state == EnterExitState.Visible) 0.dp else 16.dp
        }
        val backRadius = cornerRadius + (28.dp * backProgress)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 1f - 0.6f * backProgress))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClose
                )
        ) {
            with(sharedScope) {
                shown?.let {
                    // Shrinking the real layout bounds (not a graphicsLayer) keeps the shared transition
                    // starting from where the back gesture stopped.
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Image(
                            bitmap = remember(it) { it.asImageBitmap() },
                            contentDescription = item.name,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize(1f - 0.12f * backProgress)
                                .offset { IntOffset(0, (24.dp * backProgress).roundToPx()) }
                                .sharedBounds(
                                    sharedContentState = rememberSharedContentState(key = item.uri.toString()),
                                    animatedVisibilityScope = animatedScope
                                )
                                .clip(RoundedCornerShape(backRadius))
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = item.isVideo,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Videocam,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .padding(14.dp)
                        .size(32.dp)
                )
            }
        }
    }

    private fun groupByTime(context: Context, items: List<MediaItem>): List<GridEntry> {
        val zone = ZoneId.systemDefault()
        val locale = Locale.getDefault()
        val today = LocalDate.now(zone)
        val weekDay = WeekFields.of(locale).dayOfWeek()
        val thisWeekStart = today.with(weekDay, 1)
        val lastWeekStart = thisWeekStart.minusWeeks(1)

        fun label(date: LocalDate): String = when {
            date == today -> context.getString(R.string.media_group_today)
            date == today.minusDays(1) -> context.getString(R.string.media_group_yesterday)
            !date.isBefore(thisWeekStart) -> context.getString(R.string.media_group_this_week)
            !date.isBefore(lastWeekStart) -> context.getString(R.string.media_group_last_week)
            else -> {
                val month = YearMonth.from(date)
                val name = month.month.getDisplayName(TextStyle.FULL_STANDALONE, locale)
                if (month.year == today.year) name else "$name ${month.year}"
            }
        }

        val result = mutableListOf<GridEntry>()
        var currentLabel: String? = null
        items.sortedByDescending { it.timeMillis }.forEach { item ->
            val itemLabel = label(Instant.ofEpochMilli(item.timeMillis).atZone(zone).toLocalDate())
            if (itemLabel != currentLabel) {
                result += GridEntry.Header(itemLabel)
                currentLabel = itemLabel
            }
            result += GridEntry.Media(item)
        }
        return result
    }

    private fun encodeThumbnail(source: Bitmap?): String {
        source ?: return ""
        val edge = minOf(source.width, source.height)
        val square = Bitmap.createBitmap(source, (source.width - edge) / 2, (source.height - edge) / 2, edge, edge)
        val scaled = Bitmap.createScaledBitmap(square, 160, 160, true)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun loadRecentMedia(context: Context): List<MediaItem> {
        val result = mutableListOf<MediaItem>()
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.DATE_TAKEN,
            MediaStore.Files.FileColumns.DATE_ADDED
        )
        val args = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)"
            )
            putStringArray(
                ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                    MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
                )
            )
            putStringArray(
                ContentResolver.QUERY_ARG_SORT_COLUMNS,
                arrayOf(MediaStore.Files.FileColumns.DATE_ADDED)
            )
            putInt(
                ContentResolver.QUERY_ARG_SORT_DIRECTION,
                ContentResolver.QUERY_SORT_DIRECTION_DESCENDING
            )
            putInt(ContentResolver.QUERY_ARG_LIMIT, 300)
        }
        runCatching {
            context.contentResolver.query(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), projection, args, null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val isVideo = cursor.getInt(3) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val base = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    val path = cursor.getString(4) ?: continue
                    val taken = cursor.getLong(5)
                    val added = cursor.getLong(6) * 1000
                    result += MediaItem(
                        uri = ContentUris.withAppendedId(base, id),
                        path = path,
                        name = cursor.getString(1) ?: path.substringAfterLast('/'),
                        mime = cursor.getString(2) ?: "application/octet-stream",
                        isVideo = isVideo,
                        timeMillis = if (taken > 0) taken else added
                    )
                }
            }
        }
        return result
    }
}
