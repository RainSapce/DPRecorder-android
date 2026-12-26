package com.daogemm.dpr.engine

import android.media.Image
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.Closeable

/**
 * 谱面背景视频的解码器（MediaCodec + MediaExtractor）。
 *
 * 取代原来的 `prpr-avc::Video`（libavformat + libavcodec）。对外只暴露一件东西：
 * 「给我 [targetUs] 这一刻的画面」，输出紧凑的 **I420** 平面数据，正好对上引擎
 * `core/video.rs` 里那三个 Y / U / V 纹理与它的 YUV→RGB shader —— 渲染侧不用改。
 *
 * 用 `getOutputImage` 而不是自己按 `KEY_COLOR_FORMAT` 拆 buffer：不同厂商给的是
 * planar / semi-planar / tiled 各种排布，`Image` 会把 rowStride / pixelStride 规整好，
 * 是唯一在所有机器上都成立的读法。
 *
 * 只在渲染线程上被调用（Rust 那边每帧一次），不是线程安全的。
 */
class VideoDecoder(path: String) : Closeable {

    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private var trackIndex = -1

    var width = 0
        private set
    var height = 0
        private set

    /** 色彩空间：0 = BT.601，1 = BT.709，2 = BT.2020。Rust shader 按它选转换矩阵（R21）。 */
    private var colorSpaceId = 0

    /** true = full range (0..255)，false = limited / video range (16..235)。 */
    private var fullRangeFlag = false

    /** 供 Rust 通过 JNI 读取（方法名与签名固定）。 */
    fun getColorSpace(): Int = colorSpaceId

    /** 供 Rust 通过 JNI 读取：1 = full range，0 = limited。 */
    fun getColorRange(): Int = if (fullRangeFlag) 1 else 0

    /** 视频总时长，微秒。 */
    var durationUs = 0L
        private set

    /** 复用同一块输出缓冲：每帧新建一个 ByteArray 会让 GC 在游玩时频繁停顿。 */
    private var packed = ByteArray(0)

    /** 输入侧是否已经送完（EOS）。 */
    private var inputDone = false

    /** 最近一次解出来的帧时间戳（微秒），-1 表示还没有帧。 */
    var lastPts = -1L
        private set

    private val bufferInfo = MediaCodec.BufferInfo()

    init {
        extractor.setDataSource(path)
        trackIndex = (0 until extractor.trackCount).firstOrNull { i ->
            extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: -1

        require(trackIndex >= 0) { "没有视频轨：$path" }
        extractor.selectTrack(trackIndex)

        val format = extractor.getTrackFormat(trackIndex)
        width = format.getInteger(MediaFormat.KEY_WIDTH)
        height = format.getInteger(MediaFormat.KEY_HEIGHT)
        syncColor(format)
        durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
            format.getLong(MediaFormat.KEY_DURATION)
        } else {
            0L
        }

        val mime = format.getString(MediaFormat.KEY_MIME) ?: error("视频轨没有 mime")
        codec = MediaCodec.createDecoderByType(mime).apply {
            configure(format, null, null, 0)
            start()
        }
        packed = ByteArray(width * height * 3 / 2)
    }

    /**
     * 定位到 [targetUs] 附近的同步帧。
     *
     * `SEEK_TO_PREVIOUS_SYNC` 之后要往前丢掉若干帧才能对到目标时刻，所以解码器要 flush ——
     * 否则会先在旧位置上吐出几帧。
     */
    fun seekTo(targetUs: Long) {
        val t = targetUs.coerceAtLeast(0)
        extractor.seekTo(t, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        codec?.flush()
        inputDone = false
        lastPts = -1
    }

    /**
     * 解出 `pts >= targetUs` 的第一帧并返回 I420 数据；没有更多帧时返回 `null`。
     *
     * 调用方（Rust）每帧一次。时间往回跳时必须先 [seekTo]，否则这里会一直往前推。
     */
    fun nextFrame(targetUs: Long): ByteArray? {
        val codec = this.codec ?: return null

        var eosDeadline = 0L
        while (true) {
            // 已经有一帧且不早于目标：直接给。画面静止时不必重复解码。
            if (lastPts >= targetUs) return packed

            // 送输入
            if (!inputDone) {
                val inIndex = codec.dequeueInputBuffer(0)
                if (inIndex >= 0) {
                    val buf = codec.getInputBuffer(inIndex) ?: return null
                    val size = extractor.readSampleData(buf, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                        // 输入 EOS 后继续排空输出，不能一次 TRY_AGAIN_LATER 就停（R12）。
                        eosDeadline = android.os.SystemClock.elapsedRealtime() + 500L
                    } else {
                        val pts = extractor.sampleTime
                        codec.queueInputBuffer(inIndex, 0, size, pts, 0)
                        extractor.advance()
                    }
                }
            }

            // 取输出
            val outIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
            when {
                outIndex >= 0 -> {
                    val eos = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (bufferInfo.size > 0) {
                        val image = codec.getOutputImage(outIndex)
                        if (image != null) {
                            packI420(image)
                            lastPts = bufferInfo.presentationTimeUs
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (lastPts >= targetUs) return packed
                    } else {
                        codec.releaseOutputBuffer(outIndex, false)
                    }
                    if (eos) return packed.takeIf { lastPts >= 0 }
                }

                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    // 输入结束后仍可能有解码器排队的尾帧，只按明确超时收尾。
                    if (inputDone && android.os.SystemClock.elapsedRealtime() >= eosDeadline) {
                        return packed.takeIf { lastPts >= 0 }
                    }
                }

                // 输出格式变化：`getOutputImage` 会自动跟着新格式走，但分辨率与色彩元数据
                // 要同步给 Rust（R21），否则仍按旧尺寸切平面 / 按旧矩阵出色。
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val f = codec.outputFormat
                    syncSize(f.getInteger(MediaFormat.KEY_WIDTH), f.getInteger(MediaFormat.KEY_HEIGHT))
                    syncColor(f)
                }
            }
        }
    }

    private fun syncSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (w == width && h == height && packed.size == w * h * 3 / 2) return
        width = w
        height = h
        packed = ByteArray(w * h * 3 / 2)
    }

    /** 优先读容器里的色彩元数据；没声明时按分辨率推断（720p+ 一般是 BT.709）。 */
    private fun syncColor(format: MediaFormat) {
        val std = if (format.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
            format.getInteger(MediaFormat.KEY_COLOR_STANDARD)
        } else -1
        colorSpaceId = when (std) {
            MediaFormat.COLOR_STANDARD_BT2020 -> 2
            MediaFormat.COLOR_STANDARD_BT709 -> 1
            MediaFormat.COLOR_STANDARD_BT601,
            MediaFormat.COLOR_STANDARD_BT470BG,
            MediaFormat.COLOR_STANDARD_SMPTE170M,
            MediaFormat.COLOR_STANDARD_SMPTE240M -> 0
            else -> if (width >= 1280 || height >= 720) 1 else 0
        }
        fullRangeFlag = if (format.containsKey(MediaFormat.KEY_COLOR_RANGE)) {
            format.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
        } else false
    }

    /** 把 `Image` 的三个平面按行拷成紧凑 I420（去掉 rowStride 的 padding）。 */
    private fun packI420(image: Image) {
        val w = image.width
        val h = image.height
        syncSize(w, h)

        var offset = 0
        // Y
        val yPlane = image.planes[0]
        copyPlane(yPlane.buffer, yPlane.rowStride, yPlane.pixelStride, w, h, packed, offset)
        offset += w * h
        // U
        val uPlane = image.planes[1]
        copyPlane(uPlane.buffer, uPlane.rowStride, uPlane.pixelStride, w / 2, h / 2, packed, offset)
        offset += w * h / 4
        // V
        val vPlane = image.planes[2]
        copyPlane(vPlane.buffer, vPlane.rowStride, vPlane.pixelStride, w / 2, h / 2, packed, offset)
    }

    private fun copyPlane(
        src: java.nio.ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
        width: Int,
        height: Int,
        dst: ByteArray,
        dstOffset: Int,
    ) {
        var out = dstOffset
        for (row in 0 until height) {
            var idx = row * rowStride
            if (pixelStride == 1) {
                src.position(idx)
                src.get(dst, out, width)
                out += width
            } else {
                for (col in 0 until width) {
                    dst[out++] = src.get(idx + col * pixelStride)
                }
            }
        }
    }

    override fun close() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { extractor.release() }
    }

    companion object {
        /** Rust 侧用它判断「这个文件到底有没有视频」，避免为一个纯音频谱面建解码器。 */
        @JvmStatic
        fun hasVideoTrack(path: String): Boolean = runCatching {
            val e = MediaExtractor()
            try {
                e.setDataSource(path)
                (0 until e.trackCount).any { i ->
                    e.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                }
            } finally {
                e.release()
            }
        }.getOrDefault(false)
    }
}
