package com.mochyy.mochymusic.ui.screens.playlist

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.db.entities.Song
import com.mochyy.mochymusic.utils.ArtistGenres
import com.mochyy.mochymusic.utils.OfflineMode
import com.mochyy.mochymusic.viewmodels.genres
import com.mochyy.mochymusic.viewmodels.unknownArtists
import java.text.Collator

private enum class PlaybackOrder(val label: Int) {
    Current(R.string.playmusic_order_current),
    Alphabetical(R.string.playmusic_order_alphabetical),
    RecentDownloads(R.string.playmusic_order_downloads),
    Random(R.string.shuffle),
}

@Composable
internal fun <T> PlaylistPlaybackButton(
    tracks: List<T>,
    songOf: (T) -> Song,
    onPlay: (List<T>) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(enabled = tracks.isNotEmpty(), onClick = { open = true }) {
        Text(stringResource(R.string.playmusic_playback_options))
    }
    if (open) {
        PlaylistPlaybackDialog(
            tracks = tracks,
            songOf = songOf,
            onDismiss = { open = false },
            onPlay = {
                open = false
                onPlay(it)
            },
        )
    }
}

@Composable
private fun <T> PlaylistPlaybackDialog(
    tracks: List<T>,
    songOf: (T) -> Song,
    onDismiss: () -> Unit,
    onPlay: (List<T>) -> Unit,
) {
    val context = LocalContext.current
    val songs = remember(tracks) { tracks.map(songOf) }
    val known by ArtistGenres.known.collectAsState()
    LaunchedEffect(songs) {
        val cached = ArtistGenres.load(context)
        if (!OfflineMode.isOn) ArtistGenres.lookUp(context, unknownArtists(songs, cached))
    }
    val genresByIndex = remember(songs, known) { songs.map { it.genres(known.orEmpty()) } }
    val genres = remember(genresByIndex) {
        genresByIndex.flatten().distinctBy { it.lowercase() }.sortedWith(Collator.getInstance())
    }
    var genre by remember { mutableStateOf<String?>(null) }
    var unclassified by remember { mutableStateOf(false) }
    var order by remember { mutableStateOf(PlaybackOrder.Current) }
    val selected = remember(tracks, genresByIndex, genre, unclassified) {
        tracks.filterIndexed { index, _ ->
            val trackGenres = genresByIndex[index]
            when {
                unclassified -> trackGenres.isEmpty()
                genre != null -> trackGenres.any { it.equals(genre, ignoreCase = true) }
                else -> true
            }
        }
    }
    val hasDownloads = selected.any { songOf(it).song.dateDownload != null }
    val effectiveOrder = if (order == PlaybackOrder.RecentDownloads && !hasDownloads) PlaybackOrder.Current else order

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.playmusic_playback_options)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 430.dp)) {
                item {
                    Column {
                        Text(pluralStringResource(R.plurals.n_song, selected.size, selected.size))
                        Text(stringResource(R.string.pc_about_genre))
                        PlaybackChoice(stringResource(R.string.queue_all_songs), genre == null && !unclassified) {
                            genre = null
                            unclassified = false
                        }
                    }
                }
                items(genres) { name ->
                    PlaybackChoice(name, genre == name && !unclassified) {
                        unclassified = false
                        genre = name
                    }
                }
                if (genresByIndex.any { it.isEmpty() }) {
                    item {
                        PlaybackChoice(stringResource(R.string.playmusic_uncategorized), unclassified) {
                            genre = null
                            unclassified = true
                        }
                    }
                }
                item { Text(stringResource(R.string.playmusic_playback_order)) }
                items(PlaybackOrder.entries.filter { it != PlaybackOrder.RecentDownloads || hasDownloads }) { option ->
                    PlaybackChoice(stringResource(option.label), effectiveOrder == option) { order = option }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = selected.isNotEmpty(), onClick = {
                val queue = when (effectiveOrder) {
                    PlaybackOrder.Current -> selected
                    PlaybackOrder.Alphabetical -> selected.sortedWith(compareBy(Collator.getInstance()) { songOf(it).song.title })
                    PlaybackOrder.RecentDownloads -> selected.sortedByDescending { songOf(it).song.dateDownload }
                    PlaybackOrder.Random -> selected.shuffled()
                }
                onPlay(queue)
            }) { Text(stringResource(R.string.play)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun PlaybackChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected, role = Role.RadioButton, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null)
        Text(label)
    }
}
