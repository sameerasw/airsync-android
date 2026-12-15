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
import android.util.Size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.runtime.mutableIntStateOf
import com.sameerasw.airsync.presentation.ui.components.AirSyncFloatingToolbar
import com.sameerasw.airsync.presentation.ui.models.AirSyncTab
import com.sameerasw.airsync.presentation.ui.modifiers.BlurDirection
import com.sameerasw.airsync.presentation.ui.modifiers.progressiveBlur
import android.util.Base64
import androidx.lifecycle.lifecycleScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.zIndex
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sameerasw.airsync.R
import com.sameerasw.airsync.ui.theme.AirSyncTheme
import com.sameerasw.airsync.utils.HapticUtil
import com.sameerasw.airsync.utils.JsonUtil
import com.sameerasw.airsync.utils.WebSocketUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Experimental grid of recent photos and videos, meant to be opened on the mirrored screen only.
 * A long press announces the file to the Mac so it can start a native drag once the pointer
 * leaves the mirror window.
 */
class MirrorMediaGridActivity : ComponentActivity() {

    private data class MediaItem(
        val uri: Uri,
        val path: String,
        val name: String,
        val mime: String,
        val isVideo: Boolean
    )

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

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun MediaScreen(items: List<MediaItem>) {
        val density = LocalDensity.current
        var selectedTab by remember { mutableIntStateOf(0) }
        val tabs = remember {
            listOf(
                AirSyncTab(R.string.tab_media_all, Icons.Rounded.PhotoLibrary, 0),
                AirSyncTab(R.string.tab_media_photos, Icons.Rounded.Image, 1),
                AirSyncTab(R.string.tab_media_videos, Icons.Rounded.Videocam, 2)
            )
        }
        val visibleItems = remember(items, selectedTab) {
            when (selectedTab) {
                1 -> items.filterNot { it.isVideo }
                2 -> items.filter { it.isVideo }
                else -> items
            }
        }
        val statusBarPx = with(density) { WindowInsets.statusBars.asPaddingValues().calculateTopPadding().toPx() }
        val bottomBlurPx = with(density) { 180.dp.toPx() }

        Box(modifier = Modifier.fillMaxSize()) {
            if (visibleItems.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.mirror_media_grid_empty))
                }
            } else {
                MediaGrid(
                    items = visibleItems,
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

    @Composable
    private fun MediaGrid(items: List<MediaItem>, modifier: Modifier) {
        val insets = WindowInsets.systemBars.asPaddingValues()
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 96.dp),
            contentPadding = PaddingValues(
                start = 4.dp,
                end = 4.dp,
                top = insets.calculateTopPadding() + 4.dp,
                bottom = insets.calculateBottomPadding() + 96.dp
            ),
            modifier = modifier
        ) {
            items(items, key = { it.uri.toString() }) { item ->
                MediaCell(item)
            }
        }
    }

    @Composable
    private fun MediaCell(item: MediaItem) {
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

        val bitmap by produceState<Bitmap?>(null, item.uri) {
            value = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.loadThumbnail(item.uri, Size(320, 320), null) }.getOrNull()
            }
        }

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
            bitmap?.let {
                Image(
                    bitmap = remember(it) { it.asImageBitmap() },
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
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
            MediaStore.Files.FileColumns.DATA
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
                    result += MediaItem(
                        uri = ContentUris.withAppendedId(base, id),
                        path = path,
                        name = cursor.getString(1) ?: path.substringAfterLast('/'),
                        mime = cursor.getString(2) ?: "application/octet-stream",
                        isVideo = isVideo
                    )
                }
            }
        }
        return result
    }
}
