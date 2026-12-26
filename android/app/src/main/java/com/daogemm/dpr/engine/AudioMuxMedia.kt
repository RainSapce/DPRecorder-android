package com.daogemm.dpr.engine

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 用 Android 原生 MediaCodec / MediaMuxer 给无声视频配回声音，替代缺失的 ffmpeg 子进程。
 *
 * 视频轨是 MediaCodec 已经编好的 H.264，这里 [MediaExtractor] 读出来直接 [MediaMuxer.writeSampleData]
 * 流拷贝（不解码、不重编）；音频轨解码成 PCM 后混音，再用 MediaCodec 编成 AAC 写进同一个 MP4。
 */
object AudioMuxMedia {
    private const val TAG = "AudioMuxMedia"
    private const val RATE = 48000
    private const val CHANNELS = 2
    private const val AAC_FRAME = 1024
    private const val TIMEOUT = 20_000L
    /** 解码 / 编码连续无进展超过这个时长就判故障，避免损坏音频永久卡住混音（R06）。 */
    private const val STALL_TIMEOUT_MS = 15_000L

    /** 解码出来的一段 PCM（交错、float、[-1,1]）。 */
    private class Pcm(val data: FloatArray, val rate: Int, val channels: Int)

    /**
     * 原始 float 分块扩容缓冲。
     *
     * 不能用 `MutableList<Float>`：Kotlin/JVM 上它会把每个采样装箱成独立 `Float` 对象，
     * 5 分钟立体声 48kHz ≈ 2880 万次装箱（≈690MB），长谱面导出必 OOM。
     */
    private class PcmBuilder(initialCapacity: Int) {
        private var data = FloatArray(initialCapacity.coerceIn(1024, 32_000_000))
        var size: Int = 0
            private set

        fun append(src: FloatArray, count: Int = src.size) {
            if (count <= 0) return
            val need = size + count
            if (need > data.size) {
                var cap = data.size
                while (cap < need) {
                    val next = if (cap <= (Int.MAX_VALUE - 8) / 2) cap * 2 else Int.MAX_VALUE - 8
                    if (next == cap) throw OutOfMemoryError("PCM 缓冲超过数组上限")
                    cap = next
                }
                data = data.copyOf(cap)
            }
            System.arraycopy(src, 0, data, size, count)
            size = need
        }

        fun toFloatArray(): FloatArray =
            if (size == data.size) data else data.copyOf(size)
    }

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
        val mix = FloatArray(totalFrames * CHANNELS)

        // 音乐：正偏移 seek 到对应位置；负偏移前面补静音。
        if (music != null && music.isFile) {
            val seekUs = if (startSec > 0) (startSec * 1_000_000).toLong() else 0L
            val leadFrames = if (startSec < 0) (-startSec * RATE).roundToInt() else 0
            val decoded = decodeAudio(music, seekUs, durationSec) ?: throw IllegalStateException("音乐解码失败")
            val pcm = resample(decoded, RATE, CHANNELS)
            val gain = volume.coerceIn(0f, 1f)
            val n = min(pcm.size, max(0, totalFrames - leadFrames) * CHANNELS)
            for (i in 0 until n) mix[leadFrames * CHANNELS + i] += pcm[i] * gain
        }
        // 打击音：时间轴与画面完全对齐，不 seek，从第 0 帧开始铺。
        if (sfx != null && sfx.isFile && sfx.length() > 44) {
            val decoded = decodeAudio(sfx, 0L, durationSec) ?: throw IllegalStateException("打击音解码失败")
            val pcm = resample(decoded, RATE, CHANNELS)
            val n = min(pcm.size, mix.size)
            for (i in 0 until n) mix[i] += pcm[i]
        }

        // 视频流拷贝 + AAC 音频写进同一个 MP4。
        muxVideoAndAudio(video, mix, out)
        Log.i(TAG, "mux ok: music=${music?.name ?: "-"} sfx=${sfx?.name ?: "-"} frames=$totalFrames")
        null
    }.getOrElse {
        Log.e(TAG, "mux failed: ${it.stackTraceToString()}")
        out.delete()
        "混音失败（MediaCodec）：${it.message ?: it.javaClass.simpleName}"
    }

    /** 用 MediaCodec 把 [file] 的音频轨解成 48kHz/立体声 float PCM。 */
    private fun decodeAudio(file: File, seekUs: Long, durationUs: Double): Pcm? {
        val extractor = MediaExtractor()
        val codecInfo = findAudioTrack(extractor, file) ?: run {
            extractor.release()
            return null
        }
        val (track, format) = codecInfo
        val mime = format.getString(MediaFormat.KEY_MIME) ?: run {
            extractor.release()
            return null
        }
        val srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val srcCh = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var codec: MediaCodec? = null
        try {
            extractor.selectTrack(track)
            if (seekUs > 0) extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val dec = MediaCodec.createDecoderByType(mime)
            codec = dec
            dec.configure(format, null, null, 0)
            dec.start()
            // 按目标时长预估初始容量，减少扩容拷贝；同时保持原始 float 不装箱。
            val estimateFrames = if (durationUs > 0 && durationUs < 3600.0) {
                (durationUs * srcRate).toLong() + 4096L
            } else 16384L
            val out = PcmBuilder((estimateFrames * srcCh).coerceIn(1024L, 32_000_000L).toInt())
            val info = MediaCodec.BufferInfo()
            var inputEof = false
            var sawOutputFormat = false
            var enc = MediaCodec.INFO_TRY_AGAIN_LATER
            var rate = srcRate
            var ch = srcCh
            // seek 后解码器可能吐出早于目标点的样本：以请求的 seekUs 为零点并丢弃更早样本（R14）。
            val basePts = seekUs
            val limitUs = if (durationUs > 0) (durationUs * 1_000_000).toLong() else Long.MAX_VALUE
            var lastProgress = android.os.SystemClock.elapsedRealtime()

            while (true) {
                var progressed = false
                if (!inputEof) {
                    val idx = dec.dequeueInputBuffer(TIMEOUT)
                    if (idx >= 0) {
                        val buf = dec.getInputBuffer(idx) ?: break
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            dec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEof = true
                        } else {
                            val pts = extractor.sampleTime
                            dec.queueInputBuffer(idx, 0, size, pts, 0)
                            extractor.advance()
                        }
                        progressed = true
                    }
                }
                when (val o = dec.dequeueOutputBuffer(info, TIMEOUT)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = dec.outputFormat
                        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE, rate)
                        ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT, ch)
                        enc = f.getInteger(MediaFormat.KEY_PCM_ENCODING, enc)
                        sawOutputFormat = true
                        progressed = true
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> {}
                    else -> if (o >= 0) {
                        val buf = dec.getOutputBuffer(o)
                        if (buf != null && info.size > 0 && sawOutputFormat) {
                            if (info.presentationTimeUs >= basePts &&
                                info.presentationTimeUs - basePts <= limitUs
                            ) {
                                buf.position(info.offset)
                                buf.limit(info.offset + info.size)
                                out.append(toFloat(buf, enc))
                            }
                        }
                        val eof = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        dec.releaseOutputBuffer(o, false)
                        progressed = true
                        if (eof) break
                    }
                }
                if (!progressed && android.os.SystemClock.elapsedRealtime() - lastProgress > STALL_TIMEOUT_MS) {
                    throw IllegalStateException("音频解码无进展超时：${file.name}")
                }
                if (progressed) lastProgress = android.os.SystemClock.elapsedRealtime()
            }
            dec.stop()
            dec.release()
            codec = null
            return Pcm(out.toFloatArray(), rate, ch)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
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
            android.media.AudioFormat.ENCODING_PCM_FLOAT -> FloatArray(n / 4) { buf.float }
            android.media.AudioFormat.ENCODING_PCM_8BIT -> FloatArray(n) { (buf.get().toInt() - 128) / 128f }
            else -> FloatArray(n / 2) { buf.short / 32768f } // 16bit（默认）
        }
    }

    /** 线性插值重采样到 48kHz / 立体声。 */
    private fun resample(src: Pcm, dstRate: Int, dstCh: Int): FloatArray {
        if (src.data.isEmpty() || src.rate <= 0 || src.channels <= 0) return FloatArray(0)
        if (src.rate == dstRate && src.channels == dstCh) return src.data
        val srcFrames = src.data.size / src.channels
        val ratio = src.rate.toDouble() / dstRate
        val dstFrames = max(1, (srcFrames / ratio).roundToInt())
        val out = FloatArray(dstFrames * dstCh)
        for (i in 0 until dstFrames) {
            val pos = i * ratio
            val f0 = min(pos.toInt(), srcFrames - 1)
            val f1 = min(f0 + 1, srcFrames - 1)
            val frac = (pos - f0).toFloat()
            for (c in 0 until dstCh) {
                val sc = min(c, src.channels - 1)
                val a = src.data[f0 * src.channels + sc]
                val b = src.data[f1 * src.channels + sc]
                out[i * dstCh + c] = a + (b - a) * frac
            }
        }
        return out
    }

    /** 视频流拷贝 + 把混好的 PCM 编成 AAC，一起写进 MP4。 */
    private fun muxVideoAndAudio(video: File, mix: FloatArray, out: File) {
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
            var pos = 0
            var pts = 0L
            var inputDone = false
            var aTrack = -1

            // 先让编码器吐出 INFO_OUTPUT_FORMAT_CHANGED（含设备实际需要的 csd-0），
            // 再用这个格式 addTrack，避免部分设备音轨兼容性差（R15）。
            var lastProgress = android.os.SystemClock.elapsedRealtime()
            var primed = false
            while (!primed) {
                var progressed = false
                if (!inputDone) {
                    val (np, npts, ndone) = feedAacInput(encoder, mix, pos, pts)
                    if (np != pos || ndone) progressed = true
                    pos = np
                    pts = npts
                    inputDone = ndone
                }
                when (val o = encoder.dequeueOutputBuffer(info, TIMEOUT)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        aTrack = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                        primed = true
                        progressed = true
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> {}
                    else -> if (o >= 0) {
                        encoder.releaseOutputBuffer(o, false)
                        progressed = true
                    }
                }
                if (!primed) {
                    if (!progressed && android.os.SystemClock.elapsedRealtime() - lastProgress > STALL_TIMEOUT_MS) {
                        throw IllegalStateException("AAC 编码器初始化超时")
                    }
                    if (progressed) lastProgress = android.os.SystemClock.elapsedRealtime()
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

            // 音频：float PCM -> 16bit -> AAC 编码。
            lastProgress = android.os.SystemClock.elapsedRealtime()
            var gotEos = false
            while (!gotEos) {
                var progressed = false
                if (!inputDone) {
                    val (np, npts, ndone) = feedAacInput(encoder, mix, pos, pts)
                    progressed = np != pos || ndone
                    pos = np
                    pts = npts
                    inputDone = ndone
                }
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
                if (!progressed && android.os.SystemClock.elapsedRealtime() - lastProgress > STALL_TIMEOUT_MS) {
                    throw IllegalStateException("AAC 编码无进展超时")
                }
                if (progressed) lastProgress = android.os.SystemClock.elapsedRealtime()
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

    /** 往 AAC 编码器送一帧输入，返回新的 (pos, pts, inputDone)。 */
    private fun feedAacInput(
        enc: MediaCodec,
        mix: FloatArray,
        pos: Int,
        pts: Long,
    ): Triple<Int, Long, Boolean> {
        val idx = enc.dequeueInputBuffer(TIMEOUT)
        if (idx < 0) return Triple(pos, pts, false)
        val buf = enc.getInputBuffer(idx) ?: return Triple(pos, pts, false)
        buf.clear()
        return if (pos < mix.size) {
            val frames = min(AAC_FRAME, (mix.size - pos) / CHANNELS)
            buf.order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames * CHANNELS) {
                buf.putShort((mix[pos + i].coerceIn(-1f, 1f) * 32767).toInt().toShort())
            }
            enc.queueInputBuffer(idx, 0, frames * CHANNELS * 2, pts, 0)
            Triple(pos + frames * CHANNELS, pts + frames * 1_000_000L / RATE, false)
        } else {
            enc.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            Triple(pos, pts, true)
        }
    }
}
