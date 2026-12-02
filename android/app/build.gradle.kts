// DPRecorder —— Android 宿主模块。
//
// 分工：
//   * Rust（crate `dps-android`）编出 libdps_engine.so，负责**引擎**：谱面解析、判定、
//     GL 渲染，以及谱面内那套原版 HUD（分数/连击/曲名/难度/进度条/暂停按钮）。
//   * Kotlin + Compose 负责**外围界面**：首页、选歌、设置、结算、加载遮罩。
//
// 两边通过两套 JNI 相连：miniquad 的窗口/触摸（quad_native.QuadNative）与
// 我们自己的引擎控制面（com.daogemm.dpr.engine.NativeEngine）。
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.daogemm.dpr"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.daogemm.dpr"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.2.8"

        // 引擎侧的 NDK 工具链与（阶段 2 完成前的）FFmpeg 静态库都只按 aarch64 准备。
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    // 引擎启动时调 `set_pc_assets_folder("assets")`，macroquad 的 load_file 会把
    // "assets/" 前缀拼在前面，所以 APK 里必须是 `assets/assets/...` 这一层。
    sourceSets["main"].assets.srcDirs("src/main/assets")

    androidResources {
        // miniquad 读 APK 内资源用的是 `AAssetManager_open(..., AASSET_MODE_BUFFER)`，
        // 这个模式**打不开被 deflate 压缩过的资源** —— 直接返回 null，Rust 侧拿到
        // AndroidAssetLoadingError。aapt2 默认只对 png / ogg 这类不压缩，ttf / toml /
        // frag / yml 全会被压掉，于是引擎一启动就「加载 font.ttf 失败」→ 主循环退出 →
        // miniquad 顺手 finish() 掉 Activity：表现就是“点开闪一下就回桌面”。
        noCompress += listOf(
            "ttf", "otf", "yml", "yaml", "json", "toml", "txt",
            "frag", "vert", "glsl", "bin",
        )
    }

    buildFeatures {
        compose = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // 引擎是静态链接的 Rust，Java 侧不混淆；真要开混淆时要保留
            // quad_native.QuadNative 与 engine.NativeEngine 的 native 方法名。
            //
            // 用 debug 签名：这个包只是自用/分发测试，没有商店发布流程；
            // 不配签名的话 `assembleRelease` 出来的是 unsigned APK，装不上。
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    val composeBom = platform("androidx.compose:compose-bom:2025.01.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.ui:ui-tooling-preview")
}

/**
 * 把仓库根的 `assets/` 原样铺到 APK 的 assets 根。
 *
 * **不要**再套一层 `assets/assets/`：这个 miniquad 版本的 `fs::load_file` 在 Android 上
 * 走 `load_file_android`，**原样**把路径交给 `AAssetManager_open`，不做任何前缀拼接
 * （`assets_folder` 只在桌面端生效）。引擎里写的是 `load_file("font.ttf")`，所以 APK 里
 * 必须正好是 `assets/font.ttf`。多套一层就会得到 `AndroidAssetLoadingError`，
 * 接着主循环退出、miniquad `finish()` 掉 Activity —— 表现为“闪一下就退出”。
 *
 * 用 `Sync` 而不是 `Copy`：目标目录是纯生成物，改名后要能把旧的 `assets/assets/` 清掉。
 */
val syncEngineAssets by tasks.registering(Sync::class) {
    val repoAssets = rootProject.projectDir.parentFile.resolve("assets")
    from(repoAssets)
    into(layout.projectDirectory.dir("src/main/assets"))
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
}

tasks.named("preBuild") {
    dependsOn(syncEngineAssets)
}
