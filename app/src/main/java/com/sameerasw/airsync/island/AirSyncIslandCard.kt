package com.sameerasw.airsync.island

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sameerasw.airsync.R
import com.sameerasw.airsync.utils.MacModelMapper
import com.sameerasw.island.sdk.HostInfo
import com.sameerasw.island.sdk.compose.islandSnapshot

private val large = TextStyle(color = Color.White, fontWeight = FontWeight.SemiBold, fontFamily = IslandFontFamily)
private val small = TextStyle(color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp, fontFamily = IslandFontFamily)

@Composable
fun AirSyncIslandCard(state: AirSyncIslandState, host: HostInfo?, square: Boolean, onSnapshot: (Bitmap) -> Unit) {
    val accent = Color(host?.accent ?: 0xFFFFFFFF.toInt())
    val fallback = stringResource(R.string.island_default_device_name)
    val name = state.name.ifBlank { fallback }
    val level = state.batteryLevel.takeIf { state.connected && state.showBattery && it in 0..100 }
    val title = level?.let { "$it%" } ?: fallback
    val subtitle = when {
        !state.connected -> stringResource(R.string.disconnected)
        level != null -> name
        else -> stringResource(R.string.island_connected)
    }
    val bolt: @Composable () -> Unit = {
        if (level != null && state.isCharging) {
            Icon(painterResource(R.drawable.ic_bolt_24), null, Modifier.size(18.dp), tint = accent)
        }
    }

    if (square) {
        Column(Modifier.fillMaxSize().islandSnapshot(onSnapshot = onSnapshot).padding(14.dp)) {
            Image(
                painter = painterResource(MacModelMapper.getPreviewRes(state.name, state.model, state.deviceType)),
                contentDescription = null,
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = large.copy(fontSize = 32.sp), maxLines = 1)
                bolt()
            }
            Text(subtitle, style = small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else {
        Row(
            Modifier.fillMaxSize().islandSnapshot(onSnapshot = onSnapshot).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(MacModelMapper.getTileIconRes(state.name, state.model, state.deviceType)),
                null,
                Modifier.size(32.dp),
                tint = accent,
            )
            Spacer(Modifier.width(12.dp))
            Text(title, style = large.copy(fontSize = 28.sp), maxLines = 1)
            Spacer(Modifier.width(12.dp))
            Text(subtitle, style = small.copy(color = Color.White, fontSize = 14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            bolt()
        }
    }
}
