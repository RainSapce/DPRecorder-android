package quad_native;

import android.view.Surface;

/**
 * JNI 桥。包名 `quad_native` 与类名 `QuadNative` 是**硬约定**：
 * miniquad 的 Android 后端按 `Java_quad_1native_QuadNative_*` 导出符号
 * （见 prpr-miniquad/src/native/android.rs），改名会让 System.loadLibrary 后找不到实现。
 *
 * 方法分两组：
 * <ul>
 *   <li>miniquad 引擎回调（activityOn* / surfaceOn*）：渲染、输入、生命周期；</li>
 *   <li>DPS 引擎回调（libActivityOn* / set*）：数据目录、DPI、文件选择、重力感应。</li>
 * </ul>
 */
public final class QuadNative {
    private QuadNative() {}

    // ---- miniquad：Activity 生命周期 ----
    /**
     * 必须在**任何**其他调用之前执行：初始化 ndk-context（JNI VM + Activity 全局引用）
     * 与 rustls 的安卓证书校验器。引擎的 setDataPath / open_url 都依赖它。
     */
    public static native void initializeContext(Object activity);
    public static native void releaseContext();

    public static native void activityOnCreate(Object activity);
    public static native void activityOnResume();
    public static native void activityOnPause();
    public static native void activityOnDestroy();

    // ---- miniquad：Surface / 输入 ----
    public static native void surfaceOnSurfaceCreated(Surface surface);
    public static native void surfaceOnSurfaceDestroyed(Surface surface);
    public static native void surfaceOnSurfaceChanged(Surface surface, int width, int height);
    /**
     * 触摸事件。
     *
     * `time` 是毫秒级时间戳，**必须**与 Rust 侧 `judge::get_uptime()` 用同一个时钟
     * （安卓上那是 `CLOCK_MONOTONIC`，Java 侧对应 `System.nanoTime() / 1_000_000`）。
     * 判定拿它算「这根手指是谱面时间几秒按下去的」，传错基准会让所有按键的 `dt` 变成
     * 天文数字，于是 tap / hold / flick 一颗都判不中。
     */
    public static native void surfaceOnTouch(int id, int phase, float x, float y, long time);
    public static native void surfaceOnKeyDown(int keycode);
    public static native void surfaceOnKeyUp(int keycode);
    public static native void surfaceOnCharacter(int character);

    // ---- DPS：生命周期（游戏侧额外要暂停/恢复/失焦） ----
    public static native void libActivityOnPause();
    public static native void libActivityOnResume();
    public static native void libActivityOnWindowFocusChanged(boolean hasFocus);
    public static native void libActivityOnDestroy();

    // ---- DPS：运行环境 ----
    /** 用户可写根目录（一般是 context.getFilesDir()）。必须在 activityOnCreate 之前调。 */
    public static native void setDataPath(String path);
    /** 临时目录（一般是 context.getCacheDir()）。 */
    public static native void setTempDir(String path);
    /** 屏幕 DPI，引擎用来换算 UI 尺寸。 */
    public static native void setDpi(int dpi);

    // ---- DPS：文件导入 ----
    /** 用户选完文件后，把**已落盘**的绝对路径交给引擎。 */
    public static native void setChosenFile(String path);
    public static native void markImport();
    public static native void markImportRespack();
    /** 文本输入框的回填。 */
    public static native void setInputText(String text);

    // ---- DPS：传感器 ----
    public static native void updateGyroScope(float x, float y, float z, long timestampNanos);
    public static native void updateGravity(float roll, float pitch, float yaw);

    // ---- DPS：防沉迷回调（feature "aa" 才真正收发，这里保留符号） ----
    public static native void antiAddictionCallback(int code);
}
