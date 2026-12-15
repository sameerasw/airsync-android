package com.sameerasw.airsync.presentation.ui.components.cards

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sameerasw.airsync.R
import com.sameerasw.airsync.data.local.DataStoreManager
import com.sameerasw.airsync.utils.ClipboardSyncManager
import com.sameerasw.airsync.utils.ClipboardUtil
import com.sameerasw.airsync.utils.HapticUtil
import com.sameerasw.airsync.utils.SyncControlReceiver
import kotlinx.coroutines.launch
import java.util.UUID

private const val TOKEN_DOTS = 16

private fun newToken() = UUID.randomUUID().toString().replace("-", "")

@Composable
fun ExternalControlCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val dataStore = remember { DataStoreManager.getInstance(context) }
    val enabled by dataStore.getExternalControlEnabled().collectAsState(initial = false)
    val token by dataStore.getExternalControlToken().collectAsState(initial = "")
    var tokenVisible by remember { mutableStateOf(false) }

    LaunchedEffect(enabled, token) {
        if (enabled && token.isBlank()) dataStore.setExternalControlToken(newToken())
    }

    // The token is a secret: mark the clip sensitive and keep AirSync's own clipboard sync off it
    fun copySecret(text: String) {
        ClipboardSyncManager.markInternalCopy(text)
        ClipboardUtil.setClipboardText(context, text, sensitive = true)
        Toast.makeText(context, R.string.external_control_copied, Toast.LENGTH_SHORT).show()
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraSmall,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceBright)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.external_control_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = stringResource(R.string.external_control_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { checked ->
                        if (checked) HapticUtil.performToggleOn(haptics) else HapticUtil.performToggleOff(haptics)
                        scope.launch {
                            if (checked && token.isBlank()) dataStore.setExternalControlToken(newToken())
                            dataStore.setExternalControlEnabled(checked)
                        }
                    }
                )
            }

            if (enabled && token.isNotBlank()) {
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        HapticUtil.performClick(haptics)
                        copySecret(
                            "am broadcast -a ${SyncControlReceiver.ACTION_PAUSE_SYNC} " +
                                    "-p ${context.packageName} --es ${SyncControlReceiver.EXTRA_TOKEN} $token"
                        )
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.external_control_copy_command),
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Surface(
                        onClick = {
                            HapticUtil.performClick(haptics)
                            tokenVisible = !tokenVisible
                        },
                        modifier = Modifier.weight(1f),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest
                    ) {
                        Text(
                            text = if (tokenVisible) token else "•".repeat(TOKEN_DOTS),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = {
                        HapticUtil.performClick(haptics)
                        scope.launch { dataStore.setExternalControlToken(newToken()) }
                    }) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.external_control_refresh)
                        )
                    }
                    IconButton(onClick = {
                        HapticUtil.performClick(haptics)
                        copySecret(token)
                    }) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(R.string.external_control_copy_token)
                        )
                    }
                }
            }
        }
    }
}
