package com.mochyy.mochymusic.ui.menu

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ui.screens.settings.storage.mediaExportBatch

@Composable
internal fun Mp3BatchMenuButton(tracks: List<Pair<String, String>>, onClick: () -> Unit) {
    if (tracks.isEmpty()) return
    val available = androidx.compose.runtime.remember(tracks) { mediaExportBatch(tracks).isNotEmpty() }
    if (!available) return
    FilledTonalButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
    ) {
        Text(stringResource(R.string.playmusic_batch_download))
    }
}
