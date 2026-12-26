package com.daogemm.dpr.engine

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 给导出的**无声视频**配回声音。
 *
 * 为什么不在编码时就塞音轨：MediaCodec 那条路要自己解音乐（ogg/vorbis、mp3、m4a…）再编 aac，
 * 等于把 ffmpeg 干的事重写一遍；而 ffmpeg 本来就在包里。这里视频是 stream copy（`-c:v copy`），
 * 只重编音频，1080p 一分钟的片子通常两三秒就收工。
 *
 * 两条音轨都要混：
 * * **音乐** —— 谱面里的 `music.ogg/mp3`，按 `startSec` 裁（视频第 0 秒对应文件第几秒）；
 * * **打击音** —— 引擎在开渲前按谱面音头离线合成的一条 wav（`Cmd::Export` 的 `sfx_wav`）。
 *   导出是静音渲染，引擎自己不出声，所以这条轨只能事后混进去；少了它成片就没有「点击音」。
 *
 * **包里的 ffmpeg 是 3.3.2**（见 [Ffmpeg]）。滤镜命令必须按它写，不能按现在的文档抄 ——
 * 3.3 不认 `amix` 的 `normalize`，遇到未知选项是直接报错退出、不是忽略。
 */
object AudioMux {

    private const val TAG = "AudioMux"

    /**
     * 把音乐与打击音混进 [video]，写到 [out]。
     *
     * @param sfx 引擎合成的打击音轨（wav，时间轴与画面完全对齐）。null / 空文件表示只要音乐。
     * @param startSec 视频第 0 秒对应音乐里的第几秒（引擎的谱面 offset）。
     *                 正数 = 从头裁掉这么多；负数（谱面 offset 为负）= 先用静音垫住。
     * @param durationSec 视频时长；音频按它裁齐，短了补静音（不能反过来把视频截断）。
     * @param volume 音乐音量（设置页「音乐音量」，和播放时听到的一致）。打击音的音量引擎
     *               已经按「音效音量」压过了，这里不再乘一次。
     * @param onWarning 音轨降级时回调可读的中文警告，界面必须告知用户，不能静默报成功（R17）。
     * @return `null` 表示成功，否则是能显示给用户的错误文本。
     */
    fun mux(
        context: Context,
        video: File,
        music: File?,
        startSec: Double,
        durationSec: Double,
        volume: Float,
        out: File,
        sfx: File? = null,
        onWarning: ((String) -> Unit)? = null,
    ): String? {
        if (!video.isFile || video.length() == 0L) return "视频文件是空的"
        val musicFile = music?.takeIf { it.isFile }
        val sfxFile = sfx?.takeIf { it.isFile && it.length() > 44 }
        // 两样都没有：直接把无声视频搬过去，不要因为「没声音」让整条导出白跑。
        if (musicFile == null && sfxFile == null) {
            val msg = "谱面没有可用音轨，输出为无声视频"
            Log.w(TAG, "$msg（music=${music?.absolutePath}, sfx=${sfx?.absolutePath}）")
            onWarning?.invoke(msg)
            return copy(video, out)
        }
        // 用 Android 原生 MediaCodec / MediaMuxer 混音（APK 里没有打包 ffmpeg 二进制，
        // Ffmpeg.ensure 会 FileNotFoundException，导致导出收尾失败）。
        // 依次退让：完整混音 → 只混音乐 → 只混打击音，任何一条成功就用它。
        val order = mutableListOf<Pair<File?, File?>>()
        if (musicFile != null && sfxFile != null) order += musicFile to sfxFile
        if (musicFile != null) order += musicFile to null
        if (sfxFile != null) order += null to sfxFile

        var last = ""
        for ((index, pair) in order.withIndex()) {
            val (m, s) = pair
            val err = AudioMuxMedia.mux(video, m, s, startSec, durationSec, volume, out)
            if (err == null) {
                Log.i(TAG, "mux ok: music=${m?.name ?: "-"} sfx=${s?.name ?: "-"}")
                if (index > 0) {
                    val missing = if (s == null) "打击音" else "背景音乐"
                    onWarning?.invoke("混音降级：$missing 混入失败，成片缺少该音轨（$last）")
                }
                return null
            }
            last = err
            Log.e(TAG, "mux(music=${m?.name ?: "-"}, sfx=${s?.name ?: "-"}) failed: $err")
            out.delete()
        }
        // 音频出了问题不该让整条导出失败：退回无声视频，但必须明确警告（R17）。
        Log.e(TAG, "所有混音组合都失败（$last），退回无声视频")
        onWarning?.invoke("所有音轨混入失败，成片为无声视频：$last")
        return copy(video, out)
    }

    /** 跑一次 ffmpeg。`music` / `sfx` 传 null 表示这一轨不参与。 */
    private fun muxOnce(
        ffmpeg: String,
        video: File,
        music: File?,
        sfx: File?,
        startSec: Double,
        durationSec: Double,
        volume: Float,
        out: File,
    ): String? {
        val args = mutableListOf<String>()
        args += listOf("-i", video.absolutePath)

        var next = 1
        var musicIdx = -1
        var sfxIdx = -1
        if (music != null) {
            // 正偏移是「从音乐中间开始」，负偏移是「音乐比画面晚」—— 后者交给 adelay 垫静音。
            if (startSec > 0.001) args += listOf("-ss", fmt(startSec))
            args += listOf("-i", music.absolutePath)
            musicIdx = next++
        }
        if (sfx != null) {
            // 打击音的时间轴已经和画面完全对齐，不能 seek。
            args += listOf("-i", sfx.absolutePath)
            sfxIdx = next++
        }

        val chains = mutableListOf<String>()
        val heads = mutableListOf<String>()
        val tracks = (if (musicIdx >= 0) 1 else 0) + (if (sfxIdx >= 0) 1 else 0)
        // 只有一条轨时不用 amix，直接给这条链起名 `[a]`。
        fun tail(name: String) = if (tracks == 1) "[a]" else "[$name]"

        if (musicIdx >= 0) {
            val parts = mutableListOf<String>()
            if (startSec < 0) {
                val leadMs = (-startSec * 1000).toLong()
                parts += "adelay=$leadMs|$leadMs"
            }
            if (volume <= 0.001f) parts += "volume=0"
            else if (volume < 0.999f) parts += "volume=${fmt(volume.toDouble())}"
            parts += "apad" // 音乐比画面短时补静音，配合 -t 裁齐
            chains += "[$musicIdx:a]${parts.joinToString(",")}${tail("am")}"
            heads += "[am]"
        }
        if (sfxIdx >= 0) {
            chains += "[$sfxIdx:a]apad${tail("as")}"
            heads += "[as]"
        }
        val label = if (tracks == 1) {
            chains[0]
        } else {
            // 3.3.2 的 amix **没有** `normalize` 选项（那是 4.1 才加的）。写成
            // `amix=...:normalize=0` 这台 ffmpeg 会直接报 `Option 'normalize' not found`
            // 并退出，整条混音失败 —— 成片就是「画面正常但一点声音都没有」。
            // 3.3 的 amix 固定把每路乘 1/输入数，所以后面补一个 `volume=N` 就把音量还原，
            // 效果等价于新版 ffmpeg 的 `normalize=0`。
            chains.joinToString(";") +
                ";${heads.joinToString("")}amix=inputs=${heads.size}:duration=longest,volume=${heads.size}[a]"
        }

        args += listOf("-map", "0:v:0", "-map", "[a]")
        args += listOf("-c:v", "copy")
        args += listOf("-c:a", "aac", "-b:a", "320k")
        args += listOf("-filter_complex", label)
        if (durationSec > 0.05) {
            // apad 是无限长的，不截会一直写下去。音频按视频长度裁齐。
            args += listOf("-t", fmt(durationSec))
        } else {
            // 引擎没把时长报上来（老版本 / 解析失败）：至少别写成无限长，
            // 让输出跟着视频流自然结束。
            args += listOf("-shortest")
        }
        args += listOf("-movflags", "+faststart")
        args += listOf("-f", "mp4", out.absolutePath)

        Log.i(TAG, "mux: ${args.joinToString(" ")}")
        return Ffmpeg.run(ffmpeg, args)
    }

    private fun copy(from: File, to: File): String? = runCatching {
        from.inputStream().use { input ->
            to.outputStream().buffered().use { output -> input.copyTo(output) }
        }
        null
    }.getOrElse { "写不出成品：${it.message ?: it.javaClass.simpleName}" }

    /** 固定 3 位小数：ffmpeg 认小数点，别让本地化格式插个逗号进来。 */
    private fun fmt(v: Double): String = String.format(java.util.Locale.US, "%.3f", v)
}
