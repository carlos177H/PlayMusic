package com.mochyy.mochymusic.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.offline.Download
import com.mochyy.mochymusic.LocalDownloadUtil
import com.mochyy.mochymusic.LocalPlayerConnection
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ui.player.share.song.SongShare

@Composable
internal fun QuickTrackActions(
    onAddToPlaylist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val player = LocalPlayerConnection.current ?: return
    val metadata by player.mediaMetadata.collectAsState()
    val track = metadata ?: return
    val downloadUtil = LocalDownloadUtil.current
    val download by remember(downloadUtil, track.id) { downloadUtil.getDownload(track.id) }
        .collectAsState(initial = null)
    val saved = download?.state == Download.STATE_COMPLETED || track.localUri != null || track.id.startsWith("LOCAL_")
    val working = download?.state in setOf(Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING)
    val colors = IconButtonDefaults.filledTonalIconButtonColors(
        containerColor = Color.White.copy(alpha = 0.12f),
        contentColor = Color.White.copy(alpha = 0.94f),
        disabledContainerColor = Color.White.copy(alpha = 0.07f),
        disabledContentColor = Color.White.copy(alpha = 0.52f),
    )
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FilledTonalIconButton(enabled = !saved && !working, onClick = { downloadUtil.queueSong(track) }, colors = colors) {
            Icon(
                painterResource(if (saved) R.drawable.check else R.drawable.download),
                stringResource(if (saved) R.string.playmusic_saved_track else if (working) R.string.downloading else R.string.playmusic_download_offline),
                Modifier.size(21.dp),
            )
        }
        FilledTonalIconButton(onClick = { SongShare.open(track) }, colors = colors) {
            Icon(painterResource(R.drawable.share), stringResource(R.string.share), Modifier.size(21.dp))
        }
        FilledTonalIconButton(onClick = onAddToPlaylist, colors = colors) {
            Icon(painterResource(R.drawable.playlist_add), stringResource(R.string.add_to_playlist), Modifier.size(21.dp))
        }
    }
}
