package com.mochyy.mochymusic.ui.screens.settings.storage

import android.content.ClipData
import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.navigation.NavController
import com.mochyy.mochymusic.LocalPlayerConnection
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.backend.CatalogBackend
import com.mochyy.mochymusic.extensions.toMediaItem
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.module.catalog.SongItem
import com.mochyy.mochymusic.playback.MediaFileDownloads
import com.mochyy.mochymusic.playback.MediaFilePhase
import com.mochyy.mochymusic.playback.VideoFileFormat
import com.mochyy.mochymusic.playback.MediaFileProgress
import com.mochyy.mochymusic.playback.queues.ListQueue
import com.mochyy.mochymusic.ui.component.SubSettingsScaffold
import com.mochyy.mochymusic.utils.youtubeIdOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal const val MediaDownloadsRoute = "playmusic_download_files"
internal const val MediaDownloadsRoutePattern = "$MediaDownloadsRoute?track={track}&title={title}&video={video}&batch={batch}"

internal data class DownloadCandidate(val id: String, val title: String)

internal fun mediaFileDownloadRoute(id: String, title: String, video: Boolean): String =
    "$MediaDownloadsRoute?track=${Uri.encode(id)}&title=${Uri.encode(title)}&video=$video"

internal const val MediaExportBatchKey = "playmusic_export_batch"

internal fun mediaExportBatch(tracks: List<Pair<String, String>>): List<DownloadCandidate> =
    tracks.mapNotNull { (id, title) -> youtubeIdOrNull(id)?.let { DownloadCandidate(it, title) } }
        .distinctBy { it.id }

internal fun NavController.openMediaExportBatch(tracks: List<Pair<String, String>>) {
    val candidates = mediaExportBatch(tracks)
    if (candidates.isEmpty()) return
    currentBackStackEntry?.savedStateHandle?.set(
        MediaExportBatchKey, ArrayList(candidates.flatMap { listOf(it.id, it.title) }),
    )
    navigate("$MediaDownloadsRoute?batch=true")
}

private enum class SoundQuality(val nameRes: Int, val bitrate: Int) {
    LOW(R.string.playmusic_quality_low, 96),
    MEDIUM(R.string.playmusic_quality_medium, 160),
    HIGH(R.string.playmusic_quality_high, 256),
}

@Composable
internal fun MediaDownloadsScreen(
    navController: NavController,
    initialTrack: String?,
    initialTitle: String?,
    initialVideo: Boolean,
    batch: List<DownloadCandidate> = emptyList(),
) {
    val context = LocalContext.current
    val player = LocalPlayerConnection.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var video by remember { mutableStateOf(false) }
    var candidates by remember { mutableStateOf(emptyList<DownloadCandidate>()) }
    val initial = remember(initialTrack, initialTitle) {
        youtubeIdOrNull(initialTrack)?.let { DownloadCandidate(it, initialTitle?.takeIf(String::isNotBlank) ?: it) }
    }
    var selected by remember { mutableStateOf(initial) }
    var audioQuality by remember { mutableStateOf(SoundQuality.HIGH) }
    var mp3 by remember { mutableStateOf(true) }
    var videoOptions by remember { mutableStateOf(emptyMap<VideoFileFormat, List<Int>>()) }
    var videoFormat by remember { mutableStateOf(VideoFileFormat.MP4) }
    var videoHeight by remember { mutableStateOf<Int?>(null) }
    var files by remember { mutableStateOf(emptyList<File>()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    val progressFlow = remember { MutableStateFlow<MediaFileProgress?>(null) }
    val progress by progressFlow.collectAsState()
    var batchSummary by remember { mutableStateOf<Triple<Int, Int, Int>?>(null) }
    var exportingName by rememberSaveable { mutableStateOf<String?>(null) }

    suspend fun refreshFiles() {
        files = withContext(Dispatchers.IO) {
            MediaFileDownloads.directory(context).listFiles().orEmpty()
                .filter { it.isFile && MediaFileDownloads.mime(it) != "application/octet-stream" }
                .sortedByDescending { it.lastModified() }
        }
    }
    fun start(error: Int, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = error
            } finally {
                busy = false
                progressFlow.value = null
            }
        }
    }
    fun chooseVideo(candidate: DownloadCandidate) {
        video = true
        if (videoOptions.isNotEmpty()) return
        videoHeight = null
        videoOptions = emptyMap()
        start(R.string.playmusic_download_no_video) {
            videoOptions = MediaFileDownloads.videoOptions(candidate.id)
            videoFormat = videoOptions.keys.firstOrNull() ?: VideoFileFormat.MP4
            videoHeight = videoOptions[videoFormat]?.firstOrNull()
            if (videoHeight == null) message = R.string.playmusic_download_no_video
        }
    }
    LaunchedEffect(Unit) { refreshFiles() }
    LaunchedEffect(initial, initialVideo) {
        if (initialVideo && initial != null) chooseVideo(initial)
    }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val sourceName = exportingName
        exportingName = null
        val destination = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && sourceName != null && destination != null) {
            start(R.string.playmusic_export_file_failed) {
                progressFlow.value = MediaFileProgress(MediaFilePhase.Saving)
                withContext(Dispatchers.IO) {
                    val directory = MediaFileDownloads.directory(context)
                    val source = directory.resolve(sourceName)
                    check(source.parentFile == directory && source.isFile) { "Saved media file missing" }
                    val output = context.contentResolver.openOutputStream(destination, "w")
                        ?: error("Cannot open destination")
                    output.use { target -> source.inputStream().use { it.copyTo(target) } }
                }
                message = R.string.playmusic_export_file_done
            }
        }
    }

    SubSettingsScaffold(title = stringResource(R.string.playmusic_download_files), onBack = { navController.navigateUp() }) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (batch.isEmpty()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.playmusic_download_query)) },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(enabled = !busy && query.isNotBlank(), onClick = {
                        val input = query.trim()
                        selected = null
                        candidates = emptyList()
                        videoOptions = emptyMap()
                        videoHeight = null
                        start(R.string.playmusic_download_search_error) {
                            val id = youtubeVideoId(input)
                            candidates = if (id != null) {
                                val info = CatalogBackend.getMediaInfo(id).getOrThrow()
                                listOf(DownloadCandidate(id, info.title ?: id))
                            } else {
                                require(!input.contains("://"))
                                CatalogBackend.searchSummary(input).getOrThrow().summaries.flatMap { it.items }
                                    .filterIsInstance<SongItem>().distinctBy { it.id }.take(12)
                                    .map { DownloadCandidate(it.id, it.title) }
                            }
                            if (candidates.isEmpty()) message = R.string.playmusic_download_no_results
                        }
                }) { Text(stringResource(R.string.search)) }
                candidates.forEach { candidate ->
                    TextButton(enabled = !busy, onClick = {
                        selected = candidate
                        videoOptions = emptyMap()
                        videoHeight = null
                        message = null
                        video = false
                    }) { Text(candidate.title, fontWeight = if (candidate == selected) FontWeight.Bold else FontWeight.Normal) }
                }
            }
            if (batch.isNotEmpty()) {
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(R.string.playmusic_batch_title, batch.size), style = MaterialTheme.typography.titleLarge)
                        AudioQualityOptions(audioQuality, true, !busy) { audioQuality = it }
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                            onClick = {
                                batchSummary = Triple(0, batch.size, 0)
                                start(R.string.playmusic_download_error) {
                                    var failed = 0
                                    batch.forEachIndexed { index, track ->
                                        val success = try {
                                            progressFlow.value = MediaFileProgress(MediaFilePhase.Preparing)
                                            val file = MediaFileDownloads.audio(
                                                context, track.id, track.title, audioQuality.name,
                                                mp3Bitrate = audioQuality.bitrate,
                                                onProgress = { progressFlow.value = it },
                                            )
                                            progressFlow.value = MediaFileProgress(MediaFilePhase.Saving)
                                            MediaFileDownloads.publishToDevice(context, file)
                                            true
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            false
                                        }
                                        if (!success) failed++
                                        batchSummary = Triple(index + 1, batch.size, failed)
                                    }
                                    refreshFiles()
                                }
                            },
                        ) { Text(stringResource(R.string.playmusic_batch_download)) }
                        batchSummary?.let { (processed, total, failed) ->
                            Text(stringResource(R.string.playmusic_batch_progress, processed, total, failed))
                        }
                    }
                }
            }
            selected?.let { candidate ->
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(candidate.title, style = MaterialTheme.typography.titleLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = !video, enabled = !busy, onClick = {
                                video = false
                                message = null
                            }, label = { Text(stringResource(R.string.playmusic_download_audio)) })
                            FilterChip(selected = video, enabled = !busy, onClick = { chooseVideo(candidate) },
                                label = { Text(stringResource(R.string.playmusic_download_video)) })
                        }
                        if (video) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                videoOptions.keys.forEach { format ->
                                    FilterChip(
                                        selected = videoFormat == format,
                                        enabled = !busy,
                                        onClick = {
                                            videoFormat = format
                                            videoHeight = videoOptions[format]?.firstOrNull()
                                        },
                                        label = { Text(if (format == VideoFileFormat.MP4) "MP4" else "WebM") },
                                    )
                                }
                            }
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                videoOptions[videoFormat].orEmpty().forEach { height ->
                                    FilterChip(selected = videoHeight == height, enabled = !busy,
                                        onClick = { videoHeight = height }, label = { Text("${height}p") })
                                }
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = mp3, enabled = !busy, onClick = { mp3 = true },
                                    label = { Text(stringResource(R.string.playmusic_mp3)) })
                                FilterChip(selected = !mp3, enabled = !busy, onClick = { mp3 = false },
                                    label = { Text(stringResource(R.string.playmusic_original_format)) })
                            }
                            AudioQualityOptions(audioQuality, mp3, !busy) { audioQuality = it }
                        }
                        Button(modifier = Modifier.fillMaxWidth(), enabled = !busy && (!video || videoHeight != null), onClick = {
                            start(R.string.playmusic_download_error) {
                                val onProgress: (MediaFileProgress) -> Unit = { progressFlow.value = it }
                                val savedFile = if (video) {
                                    MediaFileDownloads.video(context, candidate.id, candidate.title, requireNotNull(videoHeight), videoFormat, onProgress)
                                } else {
                                    MediaFileDownloads.audio(
                                        context, candidate.id, candidate.title, audioQuality.name,
                                        mp3Bitrate = audioQuality.bitrate.takeIf { mp3 },
                                        onProgress = onProgress,
                                    )
                                }
                                refreshFiles()
                                progressFlow.value = MediaFileProgress(MediaFilePhase.Saving)
                                message = try {
                                    if (MediaFileDownloads.publishToDevice(context, savedFile)) {
                                        if (video) R.string.playmusic_saved_to_gallery else R.string.playmusic_saved_to_music
                                    } else R.string.playmusic_download_done
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    R.string.playmusic_publish_failed
                                }
                            }
                        }) { Text(stringResource(R.string.playmusic_download_action)) }
                    }
                }
            }
            if (busy) {
                val current = progress
                val percent = current?.percent
                current?.let {
                    val phaseText = stringResource(when (it.phase) {
                        MediaFilePhase.Preparing -> R.string.playmusic_file_preparing
                        MediaFilePhase.DownloadingAudio -> R.string.playmusic_file_downloading_audio
                        MediaFilePhase.DownloadingVideo -> R.string.playmusic_file_downloading_video
                        MediaFilePhase.EncodingMp3 -> R.string.playmusic_file_encoding_mp3
                        MediaFilePhase.Combining -> R.string.playmusic_file_combining
                        MediaFilePhase.Saving -> R.string.playmusic_file_saving
                    })
                    Text(if (percent == null) phaseText else stringResource(R.string.playmusic_file_progress, phaseText, percent))
                }
                if (percent == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            }
            message?.let { Text(stringResource(it)) }
            Text(stringResource(R.string.playmusic_saved_files), fontWeight = FontWeight.Bold)
            files.forEach { file ->
                Text(file.name)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (MediaFileDownloads.mime(file).startsWith("audio/")) {
                        TextButton(enabled = player != null, onClick = {
                            val metadata = MediaMetadata(
                                id = "LOCAL_FILE_${file.name}", title = file.nameWithoutExtension,
                                artists = emptyList(), duration = -1, localUri = Uri.fromFile(file).toString(),
                            )
                            player?.playQueue(ListQueue(items = listOf(metadata.toMediaItem())))
                        }) { Text(stringResource(R.string.playmusic_download_play)) }
                    }
                    TextButton(onClick = {
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.FileProvider", file)
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = MediaFileDownloads.mime(file)
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = ClipData.newRawUri(file.name, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(send, null))
                    }) { Text(stringResource(R.string.playmusic_download_share)) }
                    TextButton(enabled = !busy && exportingName == null, onClick = {
                        exportingName = file.name
                        exportPicker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = MediaFileDownloads.mime(file)
                            putExtra(Intent.EXTRA_TITLE, file.name)
                        })
                    }) { Text(stringResource(R.string.playmusic_export_file)) }
                }
            }
        }
    }
}

@Composable
private fun AudioQualityOptions(selected: SoundQuality, mp3: Boolean, enabled: Boolean, onSelect: (SoundQuality) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SoundQuality.entries.forEach { quality ->
            FilterChip(selected = selected == quality, enabled = enabled, onClick = { onSelect(quality) }, label = {
                Text(if (mp3) stringResource(R.string.playmusic_mp3_bitrate, quality.bitrate) else stringResource(quality.nameRes))
            })
        }
    }
}

private fun youtubeVideoId(text: String): String? {
    youtubeIdOrNull(text)?.let { return it }
    val uri = Uri.parse(text)
    if (uri.scheme !in setOf("https", "http")) return null
    val id = when (uri.host?.lowercase()) {
        "youtu.be" -> uri.pathSegments.firstOrNull()
        "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com" -> when {
            uri.path == "/watch" -> uri.getQueryParameter("v")
            uri.pathSegments.firstOrNull() in listOf("shorts", "live", "embed") -> uri.pathSegments.getOrNull(1)
            else -> null
        }
        else -> null
    }
    return youtubeIdOrNull(id)
}
