package com.daogemm.dpr.engine

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.FileDescriptor

/**
 * H.264 视频编码器：接收 I420 帧 → MediaCodec 编码 → MediaMuxer 封装 MP4。
 *
 * 线程约定：[feedFrame] 从引擎的渲染线程回调，内部对编码器的访问是串行的
 * （导出本身是逐帧同步的，不会并发）。
 */
class VideoEncoder(
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val outputFd: java.io.FileDescriptor,
    private val mime: String = MediaFormat.MIMETYPE_VIDEO_AVC,
    private val quality: Int = 28,
    /** 设置页里手动指定的编码器名称；留空则按 mime 自动选择。 */
    private val codecName: String = "",
) {
    companion object {
        private const val TAG = "VideoEncoder"
    }

    private var encoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var trackIndex = -1
    private var muxerStarted = false
    private var frameCount = 0L

    /** 启动编码器。失败抛异常。 */
    fun start() {
        // 质量参数沿用上游的「质量参数」：数值越小码率越高。
        val qFactor = when (quality) {
            in 0..25 -> 1.5f
            in 26..30 -> 1.0f
            in 31..37 -> 0.65f
            else -> 0.45f
        }
        val codecFactor = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) 0.6f else 1f
        val bitrate = (width * height * fps / 8f * qFactor * codecFactor).toInt().coerceAtLeast(1_000_000)
        val format = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = if (codecName.isNotBlank()) {
            runCatching { MediaCodec.createByCodecName(codecName) }
                .onFailure { Log.w(TAG, "指定编码器 $codecName 不可用，改用系统默认", it) }
                .getOrNull()
        } else null
        encoder = (codec ?: MediaCodec.createEncoderByType(mime)).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
        muxer = MediaMuxer(outputFd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        Log.i(TAG, "encoder started: ${width}x$height @${fps}fps")
    }

    /**
     * 喂一帧 I420 数据（`width * height * 3 / 2` 字节，行序自上而下）。
     * [frameIndex] 是 0-based 帧号，PTS = `frameIndex / fps`。
     * 返回 `true` 表示正常，`false` 表示编码器已满（调用方应重试或跳过）。
     */
    fun feedFrame(yuv: ByteArray, frameIndex: Int): Boolean {
        val enc = encoder ?: return false
        val ptsUs = frameIndex * 1_000_000L / fps
        // 输入
        val inIdx = enc.dequeueInputBuffer(10_000)
        if (inIdx < 0) return false
        val inBuf = enc.getInputBuffer(inIdx) ?: return false
        inBuf.clear()
        inBuf.put(yuv, 0, minOf(yuv.size, inBuf.capacity()))
        enc.queueInputBuffer(inIdx, 0, yuv.size, ptsUs, 0)
        frameCount++
        drainEncoder(endOfStream = false)
        return true
    }

    /** 写完所有帧后调用，刷新编码器尾部并封口。 */
    fun finish() {
        val enc = encoder ?: return
        // 送一个空 EOS 帧
        val inIdx = enc.dequeueInputBuffer(50_000)
        if (inIdx >= 0) {
            enc.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        }
        drainEncoder(endOfStream = true)
        try {
            enc.stop()
        } catch (_: Exception) {}
        enc.release()
        encoder = null
        try {
            if (muxerStarted) muxer?.stop()
        } catch (_: Exception) {}
        muxer?.release()
        muxer = null
        Log.i(TAG, "encoder finished: $frameCount frames")
    }

    /** 出错 / 取消时释放资源，可能写出不完整文件。 */
    fun release() {
        try {
            encoder?.stop()
        } catch (_: Exception) {}
        encoder?.release()
        encoder = null
        try {
            if (muxerStarted) muxer?.stop()
        } catch (_: Exception) {}
        muxer?.release()
        muxer = null
    }

    private fun drainEncoder(endOfStream: Boolean) {
        val enc = encoder ?: return
        val info = MediaCodec.BufferInfo()
        while (true) {
            val outIdx = enc.dequeueOutputBuffer(info, if (endOfStream) 50_000 else 0)
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val newFormat = enc.outputFormat
                    trackIndex = muxer!!.addTrack(newFormat)
                    muxer!!.start()
                    muxerStarted = true
                    Log.i(TAG, "muxer started, track=$trackIndex format=$newFormat")
                }
                outIdx >= 0 -> {
                    val outBuf = enc.getOutputBuffer(outIdx) ?: break
                    if (info.size > 0 && muxerStarted) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        muxer!!.writeSampleData(trackIndex, outBuf, info)
                    }
                    enc.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
                else -> break
            }
        }
    }
}
