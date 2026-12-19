package com.mochyy.mochymusic.playback

import android.content.Context
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.net.Uri
import androidx.media3.datasource.FileDataSource
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.media.MediaFormat
import android.media.MediaCodec
import com.mochyy.mochymusic.backend.CatalogBackend
import com.mochyy.mochymusic.module.catalog.BackendVideoFormat
import com.mochyy.mochymusic.playback.audio.StreamPcmDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

internal enum class MediaFilePhase { Preparing, DownloadingAudio, DownloadingVideo, EncodingMp3, Combining, Saving }

internal data class MediaFileProgress(val phase: MediaFilePhase, val percent: Int? = null)

internal object MediaFileDownloads {
    private val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.MINUTES).build()
    private val unsafeFilename = Regex("[^\\p{L}\\p{N} ._()-]")

    fun directory(context: Context) = context.filesDir.resolve("media_downloads")

    suspend fun publishToDevice(context: Context, file: File): Boolean = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext false
        val mediaType = mime(file)
        val video = mediaType.startsWith("video/")
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val collection = if (video) MediaStore.Video.Media.getContentUri(volume)
            else MediaStore.Audio.Media.getContentUri(volume)
        val folder = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_MUSIC
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mediaType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/PlayMusic")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("Cannot create media entry")
        var published = false
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("Cannot write media entry")
            output.use { target ->
                file.inputStream().use { input ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        target.write(buffer, 0, count)
                    }
                }
            }
            ensureActive()
            val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(uri, ready, null, null) != 1) throw IOException("Cannot publish media entry")
            published = true
            true
        } finally {
            if (!published) runCatching { resolver.delete(uri, null, null) }
        }
    }

    fun mime(file: File): String = when (file.extension) {
        "mp4" -> "video/mp4"
        "m4a" -> "audio/mp4"
        "aac" -> "audio/aac"
        "webm" -> if (file.nameWithoutExtension.endsWith(".video")) "video/webm" else "audio/webm"
        "ogg" -> "audio/ogg"
        "flac" -> "audio/flac"
        "mp3" -> "audio/mpeg"
        else -> "application/octet-stream"
    }

    suspend fun videoOptions(id: String): Map<VideoFileFormat, List<Int>> {
        val streams = CatalogBackend.resolveVideoStreams(id).getOrThrow()
        return VideoFileFormat.entries.mapNotNull { container ->
            val heights = streams.formats.filter { it.isSupportedVideo(container) }
                .map { it.height }.distinct().sortedDescending()
            if (heights.isEmpty()) null else container to heights
        }.toMap()
    }

    suspend fun audio(
        context: Context, id: String, title: String, quality: String, mp3Bitrate: Int? = null,
        onProgress: (MediaFileProgress) -> Unit,
    ): File {
        onProgress(MediaFileProgress(MediaFilePhase.Preparing))
        val source = CatalogBackend.resolveAudioStream(id, quality = quality).getOrThrow()
        if (mp3Bitrate != null) {
            return writeFile(context, title, "mp3") { output ->
                val input = File.createTempFile("mp3-source-", ".media", context.cacheDir)
                try {
                    copyStream(source.streamUrl, source.headers, input, MediaFilePhase.DownloadingAudio, onProgress)
                    onProgress(MediaFileProgress(MediaFilePhase.EncodingMp3))
                    output.outputStream().buffered().use { bytes ->
                        var encoder: Mp3PcmEncoder? = null
                        var durationUs = 0L
                        var lastPercent = -1
                        try {
                            val outcome = StreamPcmDecoder.decode(
                                FileDataSource.Factory(), Uri.fromFile(input), id, Long.MAX_VALUE,
                                onDuration = { durationUs = it },
                            ) { pcm, channels, sampleRate, timeUs ->
                                val active = encoder ?: Mp3PcmEncoder(sampleRate, channels, mp3Bitrate, bytes)
                                    .also { encoder = it }
                                check(active.sampleRate == sampleRate && active.channels == channels)
                                active.write(pcm)
                                if (durationUs > 0) {
                                    val percent = percentComplete(timeUs, durationUs).coerceAtMost(99)
                                    if (percent > lastPercent) {
                                        lastPercent = percent
                                        onProgress(MediaFileProgress(MediaFilePhase.EncodingMp3, percent))
                                    }
                                }
                            }
                            check(outcome.reachedEnd && encoder != null) { "Could not decode the audio" }
                            encoder?.finish()
                        } finally {
                            encoder?.close()
                        }
                    }
                } finally {
                    input.delete()
                }
                require(MediaExtractor().useSource(output) { it.track("audio/mpeg") >= 0 }) { "MP3 track unavailable" }
            }
        }
        val extension = when (source.mimeType.substringBefore(';').trim()) {
            "audio/mp4" -> "m4a"
            "audio/aac" -> "aac"
            "audio/webm" -> "webm"
            "audio/ogg" -> "ogg"
            "audio/flac" -> "flac"
            "audio/mpeg" -> "mp3"
            else -> throw IOException("Unsupported audio file format")
        }
        return writeFile(context, title, extension) { output ->
            copyStream(source.streamUrl, source.headers, output, MediaFilePhase.DownloadingAudio, onProgress)
            require(MediaExtractor().useSource(output) { it.track("audio/") >= 0 }) { "Audio track unavailable" }
        }
    }

    suspend fun video(
        context: Context, id: String, title: String, height: Int, container: VideoFileFormat,
        onProgress: (MediaFileProgress) -> Unit,
    ): File {
        onProgress(MediaFileProgress(MediaFilePhase.Preparing))
        val streams = CatalogBackend.resolveVideoStreams(id).getOrThrow()
        val format = streams.formats.filter { it.height == height && it.isSupportedVideo(container) }
            .maxByOrNull { it.bitrate } ?: throw IOException("Video quality is no longer available")
        return writeFile(context, title, container.extension, video = true) { output ->
            val picture = File.createTempFile("video-", ".${container.extension}", context.cacheDir)
            try {
                copyStream(format.url, streams.headers, picture, MediaFilePhase.DownloadingVideo, onProgress)
                val hasAudio = MediaExtractor().useSource(picture) { extractor -> extractor.track("audio/") >= 0 }
                if (hasAudio) {
                    onProgress(MediaFileProgress(MediaFilePhase.Saving))
                    picture.copyTo(output, overwrite = true)
                } else {
                    val sound = File.createTempFile("audio-", ".media", context.cacheDir)
                    try {
                        val paired = streams.audioFormat?.takeIf { it.mimeType.startsWith(container.audioMime) }
                        if (paired != null) {
                            copyStream(paired.url, streams.headers, sound, MediaFilePhase.DownloadingAudio, onProgress)
                        } else {
                            val audio = CatalogBackend.resolveAudioStream(
                                id, quality = "HIGH", preferMp4 = container == VideoFileFormat.MP4,
                            ).getOrThrow()
                            require(audio.mimeType.startsWith(container.audioMime)) { "Compatible audio track unavailable" }
                            copyStream(audio.streamUrl, audio.headers, sound, MediaFilePhase.DownloadingAudio, onProgress)
                        }
                        onProgress(MediaFileProgress(MediaFilePhase.Combining))
                        mux(picture, sound, output, container.muxerFormat)
                    } finally {
                        sound.delete()
                    }
                }
            } finally {
                picture.delete()
            }
        }
    }

    private suspend fun writeFile(context: Context, title: String, extension: String, video: Boolean = false, write: suspend (File) -> Unit): File =
        withContext(Dispatchers.IO) {
            val folder = directory(context)
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create download folder")
            val stem = title.replace(unsafeFilename, "_").trim(' ', '.').take(85).ifBlank { "PlayMusic" }
            val temp = File.createTempFile("download-", ".part", folder)
            try {
                write(temp)
                ensureActive()
                synchronized(this@MediaFileDownloads) {
                    val suffix = if (video && extension == "webm") ".video.webm" else ".$extension"
                    val target = generateSequence(1) { it + 1 }
                        .map { if (it == 1) folder.resolve("$stem$suffix") else folder.resolve("$stem ($it)$suffix") }
                        .first { !it.exists() }
                    if (!temp.renameTo(target)) throw IOException("Could not save download")
                    target
                }
            } finally {
                temp.delete()
            }
        }

    private suspend fun copyStream(
        url: String, headers: Map<String, String>, file: File, phase: MediaFilePhase,
        onProgress: (MediaFileProgress) -> Unit,
    ) {
        require(url.startsWith("https://", ignoreCase = true)) { "Only HTTPS media streams are supported" }
        onProgress(MediaFileProgress(phase))
        val request = Request.Builder().url(url).apply {
            headers.forEach { (key, value) ->
                if (!key.equals("Range", ignoreCase = true)) header(key, value)
            }
        }.build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful || response.code == 206) throw IOException("Download failed (HTTP ${response.code})")
            val body = response.body ?: throw IOException("Empty response")
            val length = body.contentLength()
            var received = 0L
            var lastPercent = -1
            body.byteStream().use { input ->
                file.outputStream().buffered().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        received += count
                        if (length > 0) {
                            val percent = percentComplete(received, length)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(MediaFileProgress(phase, percent))
                            }
                        }
                    }
                }
            }
            if (received == 0L || (length >= 0 && received != length)) {
                throw IOException("Incomplete media file")
            }
        }
    }

    private fun percentComplete(done: Long, total: Long): Int =
        (done.toDouble() / total * 100).toInt().coerceIn(0, 100)

    private fun BackendVideoFormat.isSupportedVideo(container: VideoFileFormat): Boolean {
        if (isAudioOnly || height <= 0 || !mimeType.startsWith("video/${container.extension}")) return false
        return container == VideoFileFormat.MP4 ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && ("vp8" in mimeType || "vp9" in mimeType || "vp09" in mimeType))
    }

    private inline fun <T> MediaExtractor.useSource(file: File, block: (MediaExtractor) -> T): T =
        try {
            setDataSource(file.path)
            block(this)
        } finally {
            release()
        }

    private fun MediaExtractor.track(type: String): Int = (0 until trackCount).firstOrNull {
        getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(type) == true
    } ?: -1

    private suspend fun mux(picture: File, sound: File, output: File, muxerFormat: Int) {
        MediaExtractor().useSource(picture) { video ->
            MediaExtractor().useSource(sound) { audio ->
                val videoTrack = video.track("video/")
                val audioTrack = audio.track("audio/")
                require(videoTrack >= 0 && audioTrack >= 0) { "Required media tracks unavailable" }
                video.selectTrack(videoTrack)
                audio.selectTrack(audioTrack)
                val muxer = MediaMuxer(output.path, muxerFormat)
                try {
                    val outVideo = muxer.addTrack(video.getTrackFormat(videoTrack))
                    val outAudio = muxer.addTrack(audio.getTrackFormat(audioTrack))
                    muxer.start()
                    val info = MediaCodec.BufferInfo()
                    val buffer = ByteBuffer.allocateDirect(8 * 1024 * 1024)
                    while (video.sampleTime >= 0 || audio.sampleTime >= 0) {
                        coroutineContext.ensureActive()
                        val useVideo = video.sampleTime >= 0 && (audio.sampleTime < 0 || video.sampleTime <= audio.sampleTime)
                        val source = if (useVideo) video else audio
                        buffer.clear()
                        val size = source.readSampleData(buffer, 0)
                        if (size < 0) break
                        val sync = if (source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        info.set(0, size, source.sampleTime, sync)
                        muxer.writeSampleData(if (useVideo) outVideo else outAudio, buffer, info)
                        source.advance()
                    }
                    muxer.stop()
                } finally {
                    muxer.release()
                }
            }
        }
    }
}

internal enum class VideoFileFormat(val extension: String, val audioMime: String, val muxerFormat: Int) {
    MP4("mp4", "audio/mp4", MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4),
    WEBM("webm", "audio/webm", MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM),
}
