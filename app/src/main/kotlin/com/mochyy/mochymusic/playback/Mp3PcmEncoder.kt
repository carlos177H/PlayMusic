package com.mochyy.mochymusic.playback

import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import java.io.Closeable
import java.io.OutputStream
import java.nio.ShortBuffer

/** Writes MP3 frames from Android's 16-bit interleaved PCM. */
internal class Mp3PcmEncoder(
    val sampleRate: Int,
    val channels: Int,
    bitrate: Int,
    private val output: OutputStream,
) : Closeable {
    private val lame = Lame()
    private val flags: de.sciss.jump3r.mp3.LameGlobalFlags
    private val left = IntArray(1152)
    private val right = IntArray(left.size)
    private val encoded = ByteArray(16 * 1024)

    init {
        require(channels in 1..2) { "Unsupported channel count" }
        val gain = GainAnalysis()
        val bits = BitStream()
        val presets = Presets()
        val privateQuantize = QuantizePVT()
        val quantize = Quantize()
        val tags = VBRTag()
        val version = Version()
        val id3 = ID3Tag()
        val reservoir = Reservoir()
        val takehiro = Takehiro()
        val mpg = MPGLib()
        val decoder = Interface()
        val common = Common()
        lame.setModules(gain, bits, presets, privateQuantize, quantize, tags, version, id3, mpg)
        bits.setModules(gain, mpg, version, tags)
        id3.setModules(bits, version)
        presets.setModules(lame)
        quantize.setModules(bits, reservoir, privateQuantize, takehiro)
        privateQuantize.setModules(takehiro, reservoir, lame.enc.psy)
        reservoir.setModules(bits)
        takehiro.setModules(privateQuantize)
        tags.setModules(lame, bits, version)
        mpg.setModules(decoder, common)
        decoder.setModules(tags, common)
        flags = lame.lame_init()
        flags.num_channels = channels
        flags.in_samplerate = sampleRate
        flags.brate = bitrate
        flags.mode = if (channels == 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
        flags.quality = 3
        flags.bWriteVbrTag = false
        flags.write_id3tag_automatic = false
        check(lame.lame_init_params(flags) == 0) { "Could not initialize MP3 encoder" }
    }

    fun write(pcm: ShortBuffer) {
        while (pcm.remaining() >= channels) {
            val frames = minOf(left.size, pcm.remaining() / channels)
            for (i in 0 until frames) {
                left[i] = pcm.get().toInt() shl 16
                right[i] = if (channels == 2) pcm.get().toInt() shl 16 else left[i]
            }
            writeEncoded(lame.lame_encode_buffer_int(flags, left, right, frames, encoded, 0, encoded.size))
        }
    }

    fun finish() = writeEncoded(lame.lame_encode_flush(flags, encoded, 0, encoded.size))

    override fun close() {
        lame.lame_close(flags)
    }

    private fun writeEncoded(size: Int) {
        check(size >= 0) { "MP3 encoding failed ($size)" }
        if (size > 0) output.write(encoded, 0, size)
    }
}
