package com.daogemm.dpr

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.window.embedding.RuleController
import androidx.window.embedding.SplitAttributes
import androidx.window.embedding.SplitPairFilter
import androidx.window.embedding.SplitPairRule
import androidx.window.embedding.SplitRule

/**
 * 「左 1/4 主界面 + 右 3/4 编辑器」的双 Activity 分屏。
 *
 * 用 Activity Embedding：`MainActivity` 是 primary（占 1/4），`EditorActivity` 是 secondary
 * （占 3/4）。API 33+ 由系统窗口管理器完成；API 26~32 由 AndroidX 在**应用进程内**模拟
 * （两个 Activity 各自一个 ActivityStack，仍然各走各的生命周期），所以不用开系统分屏，
 * 也不受电视系统分屏不可用的影响。
 *
 * 三个容易踩的点：
 *  1. `SplitPairFilter` 必须**两边都写全限定 ComponentName**，只给 secondary 的话规则
 *     不会命中（表现为「编辑器全屏盖上来，主界面没了」）。
 *  2. `SplitAttributes.SplitType.ratio(r)` 里的 `r` 是 **primary 占父容器的比例**，
 *     所以要 1/4 就传 0.25（传 0.75 会变成主界面占大头）。允许范围 0.15~0.85。
 *  3. 规则要在 Activity **STARTED 之后**才注册得上，放到 `onCreate` 里某些机型会被后端
 *     拒掉，所以统一在 `onStart` 调（重复调用是幂等的，规则按 equals 去重）。
 */
object SplitLayout {

    private const val TAG = "DPRecorder"

    /** Editor 占 3/4，Main 占 1/4。 */
    const val PRIMARY_RATIO = 0.25f

    private var registered = false

    /** 幂等注册。嵌入不受支持时什么都不做 —— EditorActivity 会退化成整屏打开，不会崩。 */
    fun register(context: Context) {
        if (registered) return
        runCatching {
            val primary = ComponentName(context, MainActivity::class.java)
            val secondary = ComponentName(context, EditorActivity::class.java)

            val attrs = SplitAttributes.Builder()
                .setSplitType(SplitAttributes.SplitType.ratio(PRIMARY_RATIO))
                .setLayoutDirection(SplitAttributes.LayoutDirection.LOCALE)
                .build()

            val rule = SplitPairRule.Builder(setOf(SplitPairFilter(primary, secondary, null)))
                .setDefaultSplitAttributes(attrs)
                // 关掉编辑器，主界面留着；关掉主界面，编辑器跟着关（否则会留一个空壳窗口）
                .setFinishPrimaryWithSecondary(SplitRule.FinishBehavior.NEVER)
                .setFinishSecondaryWithPrimary(SplitRule.FinishBehavior.ALWAYS)
                // 同一份草稿反复点开时复用栈顶，不要叠一串 EditorActivity
                .setClearTop(true)
                .setTag("dpr-editor")
                .build()

            RuleController.getInstance(context).addRule(rule)
            registered = true
            Log.i(TAG, "embedding rule registered (primary=${PRIMARY_RATIO})")
        }.onFailure {
            Log.w(TAG, "embedding rule 注册失败，编辑器将整屏打开: ${it.message}")
        }
    }
}
