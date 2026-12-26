package com.daogemm.dpr.engine

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import android.util.Log
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Arrays
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * 用 Android 原生 MediaCodec / MediaMuxer 给无声视频配回声音，替代缺失的 ffmpeg 子进程。
 *
 * 视频轨是 MediaCodec 已经编好的 H.264，这里 [MediaExtractor] 读出来直接 [MediaMuxer.writeSampleData]
 * 流拷贝（不解码、不重编）；音频轨边解码、边线性插值重采样到 48 kHz / 立体声、边混入
 * 固定 1024 帧的小块并立刻送 AAC 编码器，**不保留整段 PCM**（R05）。
 *
 * 峰值内存约为「两条音轨各一个解码块 + 8 KiB 混音块 + 编码器缓冲」，与谱面时长无关。
 */
object AudioMuxMedia {
    private const val TAG = "AudioMuxMedia"
    private const val RATE = 48000
    private const val CHANNELS = 2
    private const val AAC_FRAME = 1024
    private const val TIMEOUT = 20_000L
    /** 解码 / 编码连续无进展超过这个时长就判故障，避免损坏音频永久卡住混音（R06）。 */
    private const val STALL_TIMEOUT_MS = 15_000L

    /**
     * 把音乐与打击音混进 [video]，写到 [out]。返回 null 表示成功。
     *
     * @param startSec 视频第 0 秒对应音乐里的第几秒；正数从音乐中间裁，负数前面补静音。
     * @param durationSec 视频时长；音频按它裁齐，短了补静音。
     * @param volume 音乐音量；打击音已经按音效音量处理过，不再乘。
     */
    fun mux(
        video: File,
        music: File?,
        sfx: File?,
        startSec: Double,
        durationSec: Double,
        volume: Float,
        out: File,
    ): String? = runCatching {
        val totalFrames = max(1, (durationSec * RATE).roundToInt())
        val seekUs = if (startSec > 0) (startSec * 1_000_000).toLong() else 0L
        val leadFrames = if (startSec < 0) (-startSec * RATE).roundToInt() else 0
        val limitUs = (totalFrames * 1_000_000L) / RATE

        val musicStream = music?.takeIf { it.isFile }?.let {
            AudioStream(it, seekUs, leadFrames, limitUs, volume.coerceIn(0f, 1f))
        }
        val sfxStream = sfx?.takeIf { it.isFile && it.length() > 44 }?.let {
            AudioStream(it, 0L, 0, limitUs, 1f)
        }
        try {
            muxVideoAndAudio(video, musicStream, sfxStream, totalFrames, out)
        } finally {
            runCatching { musicStream?.close() }
            runCatching { sfxStream?.close() }
        }
        Log.i(TAG, "mux ok: music=${music?.name ?: "-"} sfx=${sfx?.name ?: "-"} frames=$totalFrames")
        null
    }.getOrElse {
        Log.e(TAG, "mux failed: ${it.stackTraceToString()}")
        out.delete()
        "混音失败（MediaCodec）：${it.message ?: it.javaClass.simpleName}"
    }

    /**
     * 单条音轨的流式解码 + 插值重采样器。
     *
     * 只缓存最近一个解码输出块（通常几十 KiB）。`fill()` 按**目标时间轴帧号**生成
     * 48 kHz / 双声道 float 并直接累加到混音块：
     *  * 目标帧 `g` 对应源时间 `(g - leadFrames) / RATE`；
     *  * 音乐正偏移时通过 extractor.seekTo 定位，再以 seekUs 为基准丢弃更早样本（R14）；
     *  * 负偏移由 `leadFrames` 在目标时间轴前置静音实现；
     *  * 音频短于视频或出现解码空洞时补静音。
     */
    private class AudioStream(
        private val file: File,
        private val seekUs: Long,
        private val leadFrames: Int,
        private val limitUs: Long,
        private val gain: Float,
    ) : Closeable {
        private val extractor = MediaExtractor()
        private var codec: MediaCodec? = null
        private var srcRate = 48000
        private var srcCh = CHANNELS
        private var encoding = MediaCodec.INFO_TRY_AGAIN_LATER // 默认 16bit PCM
        private var sawOutputFormat = false
        private var inputEof = false
        private var eos = false

        /** 当前解码块，交错 PCM（float / 16bit 已归一化）。 */
        private var buf = FloatArray(0)
        /** [buf] 首帧在源采样率时间轴上的绝对帧号。 */
        private var bufStartFrame = -1L
        private var bufFrames = 0

        private val info = MediaCodec.BufferInfo()

        init {
            val (track, format) = findAudioTrack(extractor, file)
                ?: throw IllegalStateException("音频里没有音轨：${file.name}")
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalStateException("音频轨没有 mime：${file.name}")
            srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            srcCh = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            try {
                extractor.selectTrack(track)
                if (seekUs > 0) extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val dec = MediaCodec.createDecoderByType(mime)
                codec = dec
                dec.configure(format, null, null, 0)
                dec.start()
            } catch (err: Exception) {
                close()
                throw err
            }
        }

        /** 把 [frames] 帧混入 [out] 的 [outOffset] 起（累加，不覆盖已有轨道）。 */
        fun fill(targetFrame: Int, out: FloatArray, outOffset: Int, frames: Int) {
            var written = 0
            while (written < frames) {
                val g = targetFrame + written
                val dst = outOffset + written * CHANNELS
                if (g < leadFrames) {
                    written++
                    continue
                }
                val tUs = ((g - leadFrames).toLong() * 1_000_000L) / RATE
                if (tUs >= limitUs || eos) break
                val srcPos = tUs * srcRate / 1_000_000.0
                val f0 = floor(srcPos).toLong()
                val frac = (srcPos - f0).toFloat()
                if (!ensureCovers(f0, f0 + 1)) {
                    written++
                    continue
                }
                val base = (f0 - bufStartFrame).toInt() * srcCh
                val hasNext = f0 + 1 < bufStartFrame + bufFrames
                for (c in 0 until CHANNELS) {
                    val sc = min(c, srcCh - 1)
                    val a = buf[base + sc]
                    val b = if (hasNext && base + srcCh + sc < buf.size) buf[base + srcCh + sc] else a
                    out[dst + c] += (a + (b - a) * frac) * gain
                }
                written++
            }
        }

        /** 确保解码缓冲覆盖源帧 [from, to]；追不上或已到末尾返回 false（该帧补静音）。 */
        private fun ensureCovers(from: Long, to: Long): Boolean {
            if (bufStartFrame < 0 && !pump()) return false
            while (!eos && bufStartFrame >= 0 && to >= bufStartFrame + bufFrames) {
                if (!pump()) break
            }
            return !eos && bufStartFrame >= 0 && from >= bufStartFrame && to < bufStartFrame + bufFrames
        }

        /** 拉出下一个有效解码块；返回 false 表示流结束。 */
        private fun pump(): Boolean {
            val dec = codec ?: return false
            var lastProgress = SystemClock.elapsedRealtime()
            while (true) {
                var progressed = false
                if (!inputEof) {
                    val idx = dec.dequeueInputBuffer(TIMEOUT)
                    if (idx >= 0) {
                        val input = dec.getInputBuffer(idx) ?: return false
                        val size = extractor.readSampleData(input, 0)
                        if (size < 0) {
                            dec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEof = true
                        } else {
                            dec.queueInputBuffer(idx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                        progressed = true
                    }
                }
                when (val o = dec.dequeueOutputBuffer(info, TIMEOUT)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = dec.outputFormat
                        srcRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE, srcRate)
                        srcCh = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT, srcCh)
                        encoding = f.getInteger(MediaFormat.KEY_PCM_ENCODING, encoding)
                        sawOutputFormat = true
                        progressed = true
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> {}
                    else -> if (o >= 0) {
                        val output = dec.getOutputBuffer(o)
                        var gotChunk = false
                        val eof = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        // seek 到关键帧后，解码器仍可能吐出早于 seekUs 的样本，直接丢掉（R14）。
                        if (output != null && info.size > 0 && sawOutputFormat &&
                            info.presentationTimeUs >= seekUs
                        ) {
                            output.position(info.offset)
                            output.limit(info.offset + info.size)
                            val pcm = toFloat(output, encoding)
                            if (pcm.isNotEmpty() && srcCh > 0 && srcRate > 0) {
                                buf = pcm
                                bufFrames = pcm.size / srcCh
                                bufStartFrame = (info.presentationTimeUs * srcRate / 1_000_000.0).roundToLong()
                                gotChunk = true
                            }
                        }
                        dec.releaseOutputBuffer(o, false)
                        progressed = true
                        if (eof) eos = true
                        if (gotChunk) return true
                        if (eof) return false
                    }
                }
                if (!progressed && SystemClock.elapsedRealtime() - lastProgress > STALL_TIMEOUT_MS) {
                    throw IllegalStateException("音频解码无进展超时：${file.name}")
                }
                if (progressed) lastProgress = SystemClock.elapsedRealtime()
            }
        }

        override fun close() {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            codec = null
            runCatching { extractor.release() }
        }
    }

    /** 找第一个音频轨，返回 (轨号, 格式)。 */
    private fun findAudioTrack(extractor: MediaExtractor, file: File): Pair<Int, MediaFormat>? {
        extractor.setDataSource(file.absolutePath)
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) return i to f
        }
        return null
    }

    /** 把解码缓冲区里的 PCM（16bit / float / 8bit）转成交错 float。 */
    private fun toFloat(buf: ByteBuffer, encoding: Int): FloatArray {
        buf.order(ByteOrder.LITTLE_ENDIAN)
        val n = buf.remaining()
        return when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> FloatArray(n / 4) { buf.float }
            AudioFormat.ENCODING_PCM_8BIT -> FloatArray(n) { (buf.get().toInt() - 128) / 128f }
            else -> FloatArray(n / 2) { buf.short / 32768f } // 16bit（默认）
        }
    }

    /** 视频流拷贝 + 把流式混出的 PCM 编成 AAC，一起写进 MP4。 */
    private fun muxVideoAndAudio(
        video: File,
        music: AudioStream?,
        sfx: AudioStream?,
        totalFrames: Int,
        out: File,
    ) {
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val vExtractor = MediaExtractor()
        var enc: MediaCodec? = null
        var muxerStarted = false
        try {
            vExtractor.setDataSource(video.absolutePath)
            var vTrack = -1
            var vSrcTrack = -1
            var vMaxBuf = 2_000_000
            for (i in 0 until vExtractor.trackCount) {
                val f = vExtractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    vSrcTrack = i
                    vMaxBuf = f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2_000_000)
                    vTrack = muxer.addTrack(f)
                    break
                }
            }
            if (vTrack < 0) throw IllegalStateException("视频里没有视频轨")

            val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, CHANNELS)
            af.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            af.setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            enc = encoder
            encoder.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            val info = MediaCodec.BufferInfo()
            val chunk = FloatArray(AAC_FRAME * CHANNELS)

            var pos = 0
            var inputDone = false
            var aTrack = -1
            var lastProgress = SystemClock.elapsedRealtime()

            /** 送一帧 AAC 输入（混音就在这一步逐块完成）。 */
            fun feedNext(): Boolean {
                if (inputDone) return false
                val idx = encoder.dequeueInputBuffer(TIMEOUT)
                if (idx < 0) return false
                val buf = encoder.getInputBuffer(idx) ?: return false
                buf.clear()
                if (pos < totalFrames) {
                    val frames = min(AAC_FRAME, totalFrames - pos)
                    val samples = frames * CHANNELS
                    Arrays.fill(chunk, 0, samples, 0f)
                    music?.fill(pos, chunk, 0, frames)
                    sfx?.fill(pos, chunk, 0, frames)
                    buf.order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until samples) {
                        buf.putShort((chunk[i].coerceIn(-1f, 1f) * 32767).toInt().toShort())
                    }
                    encoder.queueInputBuffer(idx, 0, samples * 2, pos * 1_000_000L / RATE, 0)
                    pos += frames
                } else {
                    encoder.queueInputBuffer(idx, 0, 0, pos * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                }
                return true
            }

            fun drainOnce(): Boolean {
                var progressed = false
                when (val o = encoder.dequeueOutputBuffer(info, TIMEOUT)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        // 先协商设备实际输出格式（含 csd-0）再 addTrack / start（R15）。
                        if (!muxerStarted) {
                            aTrack = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        progressed = true
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> {}
                    else -> if (o >= 0) {
                        val buf = encoder.getOutputBuffer(o)
                        if (buf != null && info.size > 0 && muxerStarted) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            muxer.writeSampleData(aTrack, buf, info)
                        }
                        encoder.releaseOutputBuffer(o, false)
                        progressed = true
                    }
                }
                return progressed
            }

            // 先让编码器吐出输出格式，muxer 启动后才能写视频样本。
            var primed = false
            while (!primed) {
                var progressed = feedNext()
                if (drainOnce()) {
                    progressed = true
                    primed = muxerStarted
                }
                if (!primed) {
                    if (!progressed && SystemClock.elapsedRealtime() - lastProgress > STALL_TIMEOUT_MS) {
                        throw IllegalStateException("AAC 编码器初始化超时")
                    }
                    if (progressed) lastProgress = SystemClock.elapsedRealtime()
                }
            }

            // 视频：直接流拷贝；按输入实际帧大小动态扩容，避免高码率大帧被截断（R16）。
            val vInfo = MediaCodec.BufferInfo()
            vExtractor.selectTrack(vSrcTrack)
            var maxBuf = vMaxBuf.coerceAtLeast(262_144)
            var vBuf = ByteBuffer.allocateDirect(maxBuf)
            while (true) {
                val size = vExtractor.readSampleData(vBuf, 0)
                if (size < 0) break
                if (size >= vBuf.capacity()) {
                    maxBuf = maxOf(maxBuf * 2, size * 2)
                    vBuf = ByteBuffer.allocateDirect(maxBuf)
                    continue
                }
                vInfo.offset = 0
                vInfo.size = size
                vInfo.presentationTimeUs = vExtractor.sampleTime
                vInfo.flags = vExtractor.sampleFlags
                muxer.writeSampleData(vTrack, vBuf, vInfo)
                vExtractor.advance()
            }

            // 音频：继续逐块混音 + 编码，直到编码器吐出 EOS。
            lastProgress = SystemClock.elapsedRealtime()
            var gotEos = false
            while (!gotEos) {
                var progressed = feedNext()
                when (val o = encoder.dequeueOutputBuffer(info, TIMEOUT)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> {}
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> progressed = true
                    else -> if (o >= 0) {
                        val buf = encoder.getOutputBuffer(o)
                        if (buf != null && info.size > 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            muxer.writeSampleData(aTrack, buf, info)
                        }
                        val eof = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        encoder.releaseOutputBuffer(o, false)
                        progressed = true
                        if (eof) gotEos = true
                    }
                }
                if (!progressed && SystemClock.elapsedRealtime() - lastProgress > STALL_TIMEOUT_MS) {
                    throw IllegalStateException("AAC 编码无进展超时")
                }
                if (progressed) lastProgress = SystemClock.elapsedRealtime()
            }
            encoder.stop()
            enc = null
        } finally {
            runCatching { enc?.stop() }
            runCatching { enc?.release() }
            vExtractor.release()
            if (muxerStarted) muxer.stop()
            muxer.release()
        }
    }
}
