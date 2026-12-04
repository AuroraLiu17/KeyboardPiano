package com.smartype.piano

import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs

/** Captures this app's playback mix. The input source is the projection, without a microphone. */
internal class PianoRecordingAudio(projection: MediaProjection, uid: Int, private val file: File) {
    private val capture = AudioPlaybackCaptureConfiguration.Builder(projection).addMatchingUid(uid).build()
    private val inputFormat = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
    private val input = AudioRecord.Builder().setAudioFormat(inputFormat)
        .setBufferSizeInBytes(maxOf(8192, AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT) * 2))
        .setAudioPlaybackCaptureConfig(capture).build()
    @Volatile private var stopping = false
    private var thread: Thread? = null
    private var failure: Throwable? = null
    private var offsetUs = 0L

    fun start(videoStartNs: Long) {
        input.startRecording()
        check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        offsetUs = ((System.nanoTime() - videoStartNs) / 1000).coerceAtLeast(0)
        thread = Thread({
            runCatching { encode() }.onFailure {
                failure = it
                Log.w(RECORDING_TAG, "Application audio capture failed", it)
            }
        }, "SmartypeRecordingAudio").apply { start() }
    }

    fun finish(): Long {
        stopping = true
        runCatching { input.stop() }
        try {
            thread?.join(3500)
            check(thread?.isAlive == false) { "Audio encoder did not finish" }
            failure?.let { throw IllegalStateException("Audio not ready", it) }
            check(file.length() > 0)
            return offsetUs
        } finally {
            input.release()
        }
    }

    private fun encode() {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, CHANNELS).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        }
        val info = MediaCodec.BufferInfo()
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        try {
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            try {
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                encoder.start()
                var frames = 0L
                var peak = 0
                var inputDone = false
                var outputDone = false
                var deadline = Long.MAX_VALUE
                while (!outputDone && System.nanoTime() < deadline) {
                    if (!inputDone) {
                        val index = encoder.dequeueInputBuffer(10_000)
                        if (index >= 0) {
                            val buffer = checkNotNull(encoder.getInputBuffer(index))
                            buffer.clear()
                            val pts = frames * 1_000_000L / RATE
                            val size = if (stopping) 0 else input.read(buffer, minOf(4096, buffer.capacity()), AudioRecord.READ_BLOCKING)
                            if (size > 0) {
                                val samples = buffer.duplicate().order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                                repeat(size / 2) { peak = maxOf(peak, abs(samples.get(it).toInt())) }
                                encoder.queueInputBuffer(index, 0, size, pts, 0)
                                frames += size / (CHANNELS * 2)
                            } else if (stopping) {
                                encoder.queueInputBuffer(index, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                                deadline = System.nanoTime() + 2_500_000_000L
                            } else {
                                check(size == 0) { "AudioRecord.read returned $size" }
                                encoder.queueInputBuffer(index, 0, 0, pts, 0)
                            }
                        }
                    }
                    when (val index = encoder.dequeueOutputBuffer(info, if (inputDone) 10_000 else 0)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            track = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                        }
                        in 0..Int.MAX_VALUE -> {
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                muxer.writeSampleData(track, checkNotNull(encoder.getOutputBuffer(index)), info)
                            }
                            outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            encoder.releaseOutputBuffer(index, false)
                        }
                    }
                }
                check(outputDone && frames > 0) { "No complete audio stream" }
                Log.i(RECORDING_TAG, "Application audio captured: $frames frames, peak=$peak")
            } finally {
                encoder.release()
            }
        } finally {
            try { if (track >= 0) muxer.stop() } finally { muxer.release() }
        }
    }

    private companion object {
        const val RATE = 48_000
        const val CHANNELS = 2
    }
}

internal fun muxPianoRecording(video: File, audio: File, output: File, offsetUs: Long, durationMs: Long) {
    val picture = MediaExtractor()
    val sound = MediaExtractor()
    var muxer: MediaMuxer? = null
    try {
        picture.setDataSource(video.absolutePath)
        sound.setDataSource(audio.absolutePath)
        picture.selectTrack(0)
        sound.selectTrack(0)
        val writer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer = writer
        val pictureTrack = writer.addTrack(picture.getTrackFormat(0))
        val soundTrack = writer.addTrack(sound.getTrackFormat(0))
        writer.start()
        val info = MediaCodec.BufferInfo()
        val buffer = ByteBuffer.allocateDirect(2 * 1024 * 1024)
        var audioSamples = 0
        while (true) {
            val pictureTime = picture.sampleTime
            val soundTime = sound.sampleTime.takeIf { it >= 0 }?.plus(offsetUs)
                ?.takeIf { it < durationMs * 1000 }
            if (pictureTime < 0 && soundTime == null) break
            val isSound = soundTime != null && (pictureTime < 0 || soundTime <= pictureTime)
            val source = if (isSound) sound else picture
            buffer.clear()
            val size = source.readSampleData(buffer, 0)
            check(size > 0)
            info.set(0, size, if (isSound) checkNotNull(soundTime) else pictureTime, source.sampleFlags)
            writer.writeSampleData(if (isSound) soundTrack else pictureTrack, buffer, info)
            if (isSound) audioSamples++
            source.advance()
        }
        check(audioSamples > 0)
        writer.stop()
    } finally {
        picture.release()
        sound.release()
        muxer?.release()
    }
}
