// 顶层构建：只声明插件版本，具体配置在 app/ 里。
plugins {
    id("com.android.application") version "8.11.1" apply false
    // 界面改用 Compose 之后，Kotlin 与 Compose 编译器插件都是必需项。
    // 2.1.0 起 Compose 编译器随 Kotlin 一起发布，版本号与 Kotlin 对齐。
    id("org.jetbrains.kotlin.android") version "2.1.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.0" apply false
}
