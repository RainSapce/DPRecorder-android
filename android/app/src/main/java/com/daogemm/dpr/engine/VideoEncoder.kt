package com.daogemm.dpr.engine

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/**
 * H.264 视频编码器：接收 NV12 帧 → MediaCodec 编码 → MediaMuxer 封装 MP4。
 *
 * 线程约定：[feedFrame] 从引擎的渲染线程回调，内部对编码器的访问是串行的
 * （导出本身是逐帧同步的，不会并发）。
 *
 * 输出**没有音轨**：MediaCodec 只编画面，音乐由导出收尾那一步用 ffmpeg 混进去
 * （见 `AudioMux`）。所以这里写的是临时文件，最终成品在 `ExportQueue` 里落地到相册。
 */
class VideoEncoder(
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val output: File,
    private val mime: String = MediaFormat.MIMETYPE_VIDEO_AVC,
    private val quality: Int = 28,
    /** 设置页里手动指定的编码器名称；留空则按 mime 自动选择。 */
    private val codecName: String = "",
) {
    companion object {
        private const val TAG = "VideoEncoder"

        /** 等编码器腾出输入缓冲的上限（毫秒）。超了才丢帧 —— 丢帧会让视频比音频短。 */
        private const val FEED_TIMEOUT_MS = 3_000
        /** 收尾等输入槽 / 等输出 EOS 的上限（毫秒）。 */
        private const val EOS_TIMEOUT_MS = 10_000
    }

    private var encoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var trackIndex = -1
    private var muxerStarted = false
    private var frameCount = 0L
    private var outputFrames = 0L
    private var droppedFrames = 0L
    /** 连续 PTS（微秒）：丢帧时不推进，后一帧补上空缺，成片不留时间空洞（R11）。 */
    private var nextPtsUs = 0L

    /** 本次导出因编码器超时丢弃的帧数（供界面提示）。 */
    val dropped: Long get() = droppedFrames

    /** configure 成功后确定的颜色格式：决定 [feedFrame] 往输入缓冲里怎么写。 */
    private var colorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible

    /** 实际用上的 mime —— 用户选的编码器不可用时会退回到 H.264。 */
    var usedMime: String = mime
        private set

    /** 平面布局时复用的两个半平面缓冲，避免每帧新建。 */
    private var uPlaneBuf: ByteArray? = null
    private var vPlaneBuf: ByteArray? = null
    /** NV12 → I420 的中间缓冲（只有编码器只吃平面格式时才用）。 */
    private var i420Buf: ByteArray? = null
    /** 输入 Image 的平面布局只打一次日志，避免每帧刷屏。 */
    private var layoutLogged = false
    /** Flexible 编码器在 getInputImage 失败时，兜底该灌 NV12 还是 I420。 */
    private var flexibleFallbackPlanar = false
    /** 半平面下 U/V 是否共享同一段内存（V 起点 = U + 1）；只探测一次。 */
    private var uvShared: Boolean? = null

    /** 启动编码器。失败抛异常。 */
    fun start() {
        val (codec, format) = openEncoder()
        encoder = codec
        output.parentFile?.mkdirs()
        muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        Log.i(
            TAG,
            "encoder started: ${width}x$height @${fps}fps mime=$usedMime color=$colorFormat -> ${output.absolutePath}",
        )
        Log.i(TAG, "format=$format")
    }

    /**
     * 选一个真能用的编码器并 configure 好。
     *
     * 踩过的坑：视频编码器的输入颜色格式**不是统一的**。以前一律写死
     * `COLOR_FormatYUV420Flexible`，遇到只支持 SemiPlanarPlanar（半平面）的 MPEG4 编码器，
     * `configure` 直接抛 `IllegalArgumentException`（native_configure 里那句空 message），
     * 表现就是「点渲染就崩」。所以这里按 `CodecCapabilities.colorFormats` 实际协商，
     * 并且用户手选的编码器（MPEG4 那种「不推荐」的）起不来时退回 H.264，
     * 而不是让整次导出失败。
     */
    private fun openEncoder(): Pair<MediaCodec, MediaFormat> {
        val candidates = buildList {
            add(mime to codecName)
            // 兜底：设置里选的编码器这台机器不认（MPEG4 很常见）就换 AVC
            if (mime != MediaFormat.MIMETYPE_VIDEO_AVC) add(MediaFormat.MIMETYPE_VIDEO_AVC to "")
        }
        var lastError: Throwable? = null
        for ((tryMime, tryName) in candidates) {
            val codec = runCatching {
                if (tryName.isNotBlank()) MediaCodec.createByCodecName(tryName)
                else MediaCodec.createEncoderByType(tryMime)
            }.onFailure {
                Log.w(TAG, "编码器 $tryName/$tryMime 创建失败", it)
                lastError = it
            }.getOrNull() ?: continue

            val fmt = pickColorFormat(codec, tryMime)
            if (fmt == null) {
                Log.w(TAG, "$tryMime 不支持任何 YUV420 颜色格式，跳过")
                codec.release()
                continue
            }
            val format = buildFormat(tryMime, fmt)
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                if (tryMime != mime) Log.w(TAG, "编码器 $mime 不可用，已退回 $tryMime")
                usedMime = tryMime
                colorFormat = fmt
                flexibleFallbackPlanar = fmt == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible &&
                    runCatching {
                        val supported = codec.codecInfo.getCapabilitiesForType(tryMime).colorFormats.toSet()
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar !in supported &&
                            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar in supported
                    }.getOrDefault(false)
                return codec to format
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "configure 失败（$tryMime color=$fmt），换下一个", e)
                lastError = e
                runCatching { codec.release() }
            }
        }
        throw IllegalStateException(
            "没有可用的视频编码器（试过 $mime${if (mime != MediaFormat.MIMETYPE_VIDEO_AVC) " / AVC" else ""}）",
            lastError,
        )
    }

    /** 这台编码器支持的 YUV420 布局里挑一个：Flexible → 半平面 → 平面。 */
    private fun pickColorFormat(codec: MediaCodec, mime: String): Int? = runCatching {
        val supported = codec.codecInfo.getCapabilitiesForType(mime).colorFormats.toSet()
        listOf(
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
        ).firstOrNull { it in supported }
    }.onFailure { Log.w(TAG, "读 $mime 的编码能力失败", it) }.getOrNull()

    private fun buildFormat(mime: String, color: Int): MediaFormat {
        // 质量参数沿用上游的「质量参数」：数值越小码率越高。
        val qFactor = when (quality) {
            in 0..25 -> 1.5f
            in 26..30 -> 1.0f
            in 31..37 -> 0.65f
            else -> 0.45f
        }
        val codecFactor = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) 0.6f else 1f
        val bitrate = (width * height * fps / 8f * qFactor * codecFactor).toInt().coerceAtLeast(1_000_000)
        return MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, color)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // Rust 侧 NV12 按 BT.601 全范围（Y/UV 0~255）生成，必须显式声明 full range，
            // 否则播放链按 limited 解释会抬高黑位、画面发灰（R13）。
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_FULL)
                // 色彩标准按 BT.601（值 1）、transfer 按 sRGB（值 3），与 Rust 侧公式一致。
                setInteger(MediaFormat.KEY_COLOR_STANDARD, 1)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, 3)
            }
        }
    }

    /**
     * 喂一帧 NV12 数据（`width * height * 3 / 2` 字节）：
     * Y 平面在前（`w*h`，行序自上而下），后面是交错的 UV（`w*h/2`，每行 `U,V,U,V...`）。
     *
     * [frameIndex] 是 0-based 帧号，PTS = `frameIndex / fps`。
     *
     * **不丢帧**：编码器一时没有空缓冲就在这里等（同时把已编好的输出抽走腾位置）。
     * 以前 `dequeueInputBuffer` 返回 -1 就直接 return false 把这一帧扔掉，PTS 又是按帧号算的，
     * 结果「掉帧 = 视频比音乐短」，导出越忙音画越不同步。
     */
    fun feedFrame(yuv: ByteArray, frameIndex: Int): Boolean {
        val enc = encoder ?: return false
        val ptsUs = nextPtsUs

        // dequeueInputBuffer 的参数是**微秒**，10_000 = 10ms（不是 10 秒）。
        // 用单调时钟计真实耗时，把 drainEncoder 的耗时也算进 3s 上限，避免循环计数偏差。
        val deadline = SystemClock.elapsedRealtime() + FEED_TIMEOUT_MS
        var inIdx = -1
        while (inIdx < 0) {
            inIdx = enc.dequeueInputBuffer(10_000)
            // 抽走已经编好的帧，编码器才有空位继续吃输入。
            drainEncoder(endOfStream = false)
            if (inIdx < 0 && SystemClock.elapsedRealtime() >= deadline) {
                droppedFrames++
                Log.w(TAG, "编码器 ${FEED_TIMEOUT_MS}ms 没腾出输入缓冲，丢掉第 $frameIndex 帧（累计 $droppedFrames）")
                return false
            }
        }
        nextPtsUs += 1_000_000L / fps

        // **必须**按协商出来的颜色格式写：以前一律假设是 Flexible，遇到只吃半平面 / 平面的
        // 编码器（MPEG4 常见）连 configure 都过不去；就算配上了，连续灌错布局也会得到
        // 「U/V 错位 + 行错位」——表现为整体发紫、绿紫残影，没被覆盖到的缓冲尾巴还会留上一帧。
        //
        // 整段套 runCatching：这个回调是从 Rust 经 JNI 进来的，**任何** Java 异常穿出 JNI 边界
        // 都会被 ART 判成 JNI DETECTED ERROR 并 SIGABRT（应用直接闪退）。所以这里宁可吞掉一次
        // 写入失败、退回整块灌入，也不能让异常冒出去。
        val written = runCatching {
            when (colorFormat) {
                // 半平面（NV12）：源数据本身就是这个布局，整块灌即可
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar ->
                    putContiguous(enc, inIdx, yuv)

                // 平面（I420）：Y 在前，U、V 各自一整块，先把交错的行拆开
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar ->
                    putContiguous(enc, inIdx, toI420(yuv))

                // Flexible：真实布局由编码器决定（多数还是 NV12，但每行可能有 stride 填充），
                // 只有 Image 才问得到 rowStride/pixelStride
                else -> {
                    val image = runCatching { enc.getInputImage(inIdx) }.getOrNull()
                    if (image != null) {
                        writeFrame(image, yuv, width, height)
                        yuv.size
                    } else {
                        putContiguous(enc, inIdx, yuv)
                    }
                }
            }
        }.onFailure {
            Log.e(TAG, "第 $frameIndex 帧写入编码器失败，退回整块灌入", it)
        }.getOrElse {
            // 兜底也必须按协商后的颜色格式选布局：Flexible 若实际只吃 I420，
            // 把 NV12 整块灌进去会导致 U/V 错位、成片发紫绿。
            runCatching { putContiguous(enc, inIdx, fallbackBytes(yuv)) }.getOrDefault(0)
        }
        enc.queueInputBuffer(inIdx, 0, written, ptsUs, 0)
        frameCount++
        drainEncoder(endOfStream = false)
        return true
    }

    /** 写完所有帧后调用，刷新编码器尾部并封口（循环等到真正的输出 EOS，避免截断尾帧）。 */
    fun finish() {
        val enc = encoder ?: return
        val eosDeadline = SystemClock.elapsedRealtime() + EOS_TIMEOUT_MS
        // 送一个空 EOS 帧：一时拿不到输入槽就继续 drain 腾位置，直到超时。
        var inIdx = -1
        while (inIdx < 0 && SystemClock.elapsedRealtime() < eosDeadline) {
            inIdx = enc.dequeueInputBuffer(20_000)
            if (inIdx < 0) drainEncoder(endOfStream = false)
        }
        if (inIdx >= 0) {
            enc.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        } else {
            Log.w(TAG, "送 EOS 超时，编码器无可用输入缓冲")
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
        Log.i(TAG, "encoder finished: input=$frameCount output=$outputFrames dropped=$droppedFrames")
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

    /**
     * 把一帧 NV12 按编码器实际要求的布局写进输入 [Image]。
     *
     * 关键是不能假设 `rowStride == width`（编码器为了对齐常把每行补到 16/32/64 字节），
     * 也不能假设 U/V 一定各自独立成块。两种常见布局都要覆盖：
     *
     *  - **半平面 NV12**（`pixelStride == 2`）：U、V 交错在同一块内存里。源里那行交叉字节
     *    整行拷进 U 平面即可（U 落在偶数位、V 落在奇数位）。
     *  - **平面 I420**（`pixelStride == 1`）：U、V 各自一块，先把交错的行拆成两行再整行拷。
     *
     * **别再碰 limit 的坑**：`getInputImage()` 返回的 plane buffer，limit 常常比 capacity 小
     * —— 半平面那一对色度平面其实是同一段内存的两个视图（V 的 buffer 起点比 U 大 1 字节），
     * 所以 U 的 limit 会被写成 `size - 1`。整行 640 字节地写完最后一行，正好越过 limit 一个
     * 字节，`ByteBuffer.put` 抛 BufferOverflowException；这个回调是从 Rust 经 JNI 进来的，
     * 异常穿出去 ART 直接 SIGABRT。行数/字节数都按 capacity 截断，越界最多少写一行，
     * 绝不抛异常。
     */
    private fun writeFrame(image: Image, nv12: ByteArray, width: Int, height: Int) {
        val planes = image.planes
        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]
        val uvW = width / 2
        val uvH = height / 2
        val ySize = width * height
        val uvSize = uvW * uvH

        if (!layoutLogged) {
            layoutLogged = true
            Log.i(
                TAG,
                "input image ${image.width}x${image.height} crop=${image.cropRect} | " +
                    "Y(rs=${yPlane.rowStride},ps=${yPlane.pixelStride},cap=${yPlane.buffer.capacity()},lim=${yPlane.buffer.limit()}) " +
                    "U(rs=${uPlane.rowStride},ps=${uPlane.pixelStride},cap=${uPlane.buffer.capacity()},lim=${uPlane.buffer.limit()}) " +
                    "V(rs=${vPlane.rowStride},ps=${vPlane.pixelStride},cap=${vPlane.buffer.capacity()},lim=${vPlane.buffer.limit()}) " +
                    "sameUV=${uPlane.buffer === vPlane.buffer}",
            )
        }

        // image 的高度可能比请求的 height 大（编码器按宏块对齐补边），
        // 多出来的行没数据可写，写的时候一律按两者取小。
        val yRows = minOf(height, image.height)
        val yBytes = minOf(width, image.width)
        val uvRows = minOf(uvH, image.height / 2)

        val semiPlanar = uPlane.pixelStride == 2 && vPlane.pixelStride == 2
        val sharedUv = if (semiPlanar) {
            uvShared ?: detectSharedUv(uPlane, vPlane).also { uvShared = it }
        } else false

        // ── 快路径：紧凑 NV12 整块灌 ──
        //
        // 条件是「目标行宽正好等于帧宽」+「已探测确认 U/V 共享半平面内存」+「Y 与 UV
        // 各自独立的 buffer」。这时三块内存就是紧凑 NV12 的原样切片，一次 `put` 就够。
        // 走下面那段通用逻辑的话，1080p 每帧要调 1620 次 `ByteBuffer.put`（每次都有
        // JNI 跳转与边界检查），白白吃掉几毫秒 —— 而 1080/1920 这些常见尺寸本来就是
        // 16 的倍数，绝大多数编码器都落在这一档。
        if (yRows == height && yBytes == width && yPlane.rowStride == width &&
            uvRows == uvH && semiPlanar && sharedUv && uPlane.rowStride == width &&
            yPlane.buffer !== uPlane.buffer
        ) {
            putWhole(yPlane, nv12, 0, ySize)
            putWhole(uPlane, nv12, ySize, nv12.size - ySize)
            return
        }

        // ── Y ──
        writeRows(yPlane, 0, yRows, nv12, 0, width, yBytes)

        // ── U / V ──
        if (semiPlanar) {
            // 半平面：源行本身就是 `U,V,U,V…`，整行搬进 U 平面即可。
            writeRows(uPlane, 0, uvRows, nv12, ySize, width, width)

            // V 与 U 共享内存（V = U+1）时，写 U 已顺带把 V 写好；
            // 若 U/V 是各自独立分配的 buffer，必须按 pixelStride=2 把每行的奇数位
            // 单独写进 V 平面，否则 V 会保留旧帧/全零。
            if (!sharedUv) {
                if (vPlaneBuf?.size != width * uvH) vPlaneBuf = ByteArray(width * uvH)
                val vArea = vPlaneBuf!!
                for (row in 0 until uvRows) {
                    val src = ySize + row * width
                    val dst = row * width
                    for (c in 0 until uvW) {
                        val s = src + c * 2 + 1
                        if (s >= nv12.size) break
                        // 偶数位放 V 采样，奇数位是 pixelStride=2 的填充（保持 0）。
                        vArea[dst + c * 2] = nv12[s]
                    }
                }
                writeRows(vPlane, 0, uvRows, vArea, 0, width, width)
            }
        } else {
            // 平面：先把交错的 UV 拆成两块连续平面，再整块搬。
            if (uPlaneBuf?.size != uvSize || vPlaneBuf?.size != width * uvH) {
                uPlaneBuf = ByteArray(uvSize)
                vPlaneBuf = ByteArray(width * uvH)
            }
            val uArea = uPlaneBuf!!
            val vArea = vPlaneBuf!!
            var src = ySize
            for (i in 0 until uvSize) {
                if (src + 1 >= nv12.size) break
                uArea[i] = nv12[src]
                vArea[i] = nv12[src + 1]
                src += 2
            }
            writeRows(uPlane, 0, uvRows, uArea, 0, uvW, uvW)
            writeRows(vPlane, 0, uvRows, vArea, 0, uvW, uvW)
        }
        // 输入 Image 由编码器持有，按 CTS（EncodeDecodeTest）的做法不 close。
    }

    /**
     * 按 [plane] 自己的 `rowStride` 把 [src] 的第 0..[rows]-1 行写进去，每行 [rowBytes] 字节。
     *
     * 三件事一起兜住：
     *  1. limit 放开到 capacity —— Image 的 plane buffer 默认 limit 会少一个字节（见 [writeFrame]）。
     *  2. 目标行越过 capacity 就停，不写。
     *  3. 每行长度再按「剩余容量」「源剩余长度」双重截断。
     */
    private fun writeRows(
        plane: Image.Plane,
        firstRow: Int,
        rows: Int,
        src: ByteArray,
        srcOffset: Int,
        srcRowStride: Int,
        rowBytes: Int,
    ) {
        val buf: ByteBuffer = plane.buffer
        val cap = buf.capacity()
        if (buf.limit() < cap) runCatching { buf.limit(cap) }
        val dstRowStride = plane.rowStride
        for (row in 0 until rows) {
            val dst = (firstRow + row) * dstRowStride
            if (dst >= cap) return
            val srcPos = srcOffset + row * srcRowStride
            if (srcPos >= src.size) return
            val n = minOf(rowBytes, cap - dst, src.size - srcPos)
            if (n <= 0) continue
            buf.position(dst)
            buf.put(src, srcPos, n)
        }
    }

    /**
     * 把 [src] 从 [srcOffset] 起的 [len] 字节一次性写进 [plane] 的起点。
     *
     * 只在「平面就是紧凑切片」时才可用（见 [writeFrame] 的快路径）；
     * limit 那个少一个字节的坑照样要处理，所以先 limit 放开到 capacity 再算长度。
     */
    private fun putWhole(plane: Image.Plane, src: ByteArray, srcOffset: Int, len: Int) {
        val buf = plane.buffer
        val cap = buf.capacity()
        if (buf.limit() < cap) runCatching { buf.limit(cap) }
        val n = minOf(len, cap, src.size - srcOffset)
        if (n <= 0) return
        buf.position(0)
        buf.put(src, srcOffset, n)
    }

    /** 兜底整块灌入时，按协商后的真实颜色格式准备字节布局。 */
    private fun fallbackBytes(yuv: ByteArray): ByteArray =
        if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar ||
            (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible && flexibleFallbackPlanar)
        ) toI420(yuv) else yuv

    /**
     * 探测半平面下 U/V 是否共享同一段底层内存（V 起点 = U + 1）。
     *
     * 不能靠 `uPlane.buffer === vPlane.buffer` 判断：Android 常把同一块内存以两个
     * `position` 不同的 ByteBuffer 视图交出来（对象不同却共享内存）。这里只改 U 的
     * 头两个字节后读 V[0]：若读到 U[1] 的标记，说明 V 是 U+1 的别名；紧接着整帧 UV
     * 会被完整覆盖，探测写入不会影响成片。
     */
    private fun detectSharedUv(uPlane: Image.Plane, vPlane: Image.Plane): Boolean {
        val u = uPlane.buffer
        val v = vPlane.buffer
        if (u === v) return true
        if (u.capacity() < 2 || v.capacity() < 1) return false
        return runCatching {
            u.limit(u.capacity())
            v.limit(v.capacity())
            u.put(0, 0x5A.toByte())
            u.put(1, 0xA5.toByte())
            v.get(0) == 0xA5.toByte()
        }.getOrDefault(false)
    }

    /** 整块连续字节写进输入缓冲，返回实际写入的字节数（缓冲比帧小时会被截断）。 */
    private fun putContiguous(enc: MediaCodec, index: Int, bytes: ByteArray): Int {
        val buf = enc.getInputBuffer(index) ?: return 0
        buf.clear()
        val n = minOf(bytes.size, buf.capacity())
        buf.put(bytes, 0, n)
        return n
    }

    /**
     * NV12（Y + 交错 UV）→ I420（Y 平面 + U 平面 + V 平面）。
     *
     * 只有「编码器只支持 `COLOR_FormatYUV420Planar`」时才走这条路（少见，老 MPEG4 编码器）。
     * 中间缓冲复用，避免每帧分配 1080p 的 3MB。
     */
    private fun toI420(nv12: ByteArray): ByteArray {
        val ySize = width * height
        val uvSize = (width / 2) * (height / 2)
        val out = i420Buf?.takeIf { it.size == nv12.size } ?: ByteArray(nv12.size).also { i420Buf = it }
        nv12.copyInto(out, 0, 0, ySize)
        var src = ySize
        var dst = ySize
        val uEnd = ySize + uvSize
        while (dst < uEnd) {
            out[dst++] = nv12[src]
            src += 2
        }
        src = ySize + 1
        val vEnd = ySize + uvSize * 2
        while (dst < vEnd) {
            out[dst++] = nv12[src]
            src += 2
        }
        return out
    }

    private fun drainEncoder(endOfStream: Boolean) {
        val enc = encoder ?: return
        val info = MediaCodec.BufferInfo()
        val deadline = SystemClock.elapsedRealtime() + EOS_TIMEOUT_MS
        var sawOutputEos = false
        while (true) {
            val outIdx = enc.dequeueOutputBuffer(info, if (endOfStream) 20_000 else 0)
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val newFormat = enc.outputFormat
                    trackIndex = muxer!!.addTrack(newFormat)
                    muxer!!.start()
                    muxerStarted = true
                    Log.i(TAG, "muxer started, track=$trackIndex format=$newFormat")
                }
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                    // 一直排到真正收到 BUFFER_FLAG_END_OF_STREAM 或明确超时（R07）。
                    if (SystemClock.elapsedRealtime() >= deadline) {
                        Log.w(TAG, "等待编码器输出 EOS 超时")
                        break
                    }
                }
                outIdx >= 0 -> {
                    val outBuf = enc.getOutputBuffer(outIdx)
                    if (outBuf != null) {
                        if (info.size > 0 && muxerStarted) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            muxer!!.writeSampleData(trackIndex, outBuf, info)
                            outputFrames++
                        }
                        enc.releaseOutputBuffer(outIdx, false)
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        sawOutputEos = true
                        break
                    }
                }
                else -> {
                    // INFO_OUTPUT_BUFFERS_CHANGED 等：非 EOS 结束条件，继续排。
                    if (!endOfStream && SystemClock.elapsedRealtime() >= deadline) break
                }
            }
        }
        if (endOfStream && !sawOutputEos) {
            Log.w(TAG, "finish 时未收到输出 EOS，尾部帧可能不完整")
        }
    }
}
