# DPRecorder Android CLI

对齐桌面端 `DPR/src-tauri/src/cli.rs` 的命令行渲染入口：**不需要 Magisk，也不改系统分区**。
`dpr` 只是一个 POSIX sh 脚本，通过 `am broadcast` 把谱面交给已安装的 DPRecorder 应用，
复用应用内的导出队列（验谱面 → 离屏渲染 → 编码 → 混音 → 落盘）。

> **权限前提**：`am broadcast` 需要 `adb shell` 或 root 权限；普通 Termux 应用 UID 无此权限，
> 直接运行会报权限错误（R27）。另外 Android 10+ 限制后台 Activity 启动，进程被杀后
> 请先手动打开一次 DPRecorder，再执行命令。

## 安装（任选一种）

1. **adb shell / 已 root 但没装 Magisk（无需改系统分区）**

   ```sh
   unzip DPRecorder-cli.zip -d /data/local/tmp/dpr-cli
   sh /data/local/tmp/dpr-cli/install.sh --local
   export PATH=/data/local/bin:$PATH
   dpr --help
   ```

   也可以不安装，直接 `sh /data/local/tmp/dpr-cli/dpr --render --input ...` 运行。

2. **Magisk / KernelSU / APatch（可选）**

   刷入 `DPRecorder-cli-magisk.zip`（由本目录 `cli/build.sh` 打包，元数据在 `cli/magisk/`），
   模块会把同一个 `cli/dpr` 挂载到 `/system/bin/dpr`，全局可直接调用 `dpr`，重启后依然生效。

首次使用请在 DPRecorder 应用内授予「所有文件访问权限」；CLI 会从
`/sdcard/DPRecorder/out/.dpr-cli/token` 读取应用生成的随机 token 做鉴权。

## 用法

```sh
dpr --render --input /sdcard/charts/xxx.pez --output /sdcard/DPRecorder/out --fps 120
dpr --batch /sdcard/charts --resolution 1920x1080 --skip-existing
dpr --watch /sdcard/charts --json
```

`--config` / `--preset` / `--quality` / `--codec` / `--timeout` 等选项见 `dpr --help`。
退出码：`0` 成功，`1` 失败，`2` 参数错误，`3` 因 `--skip-existing` 跳过。

卸载：`sh install.sh` 同目录的 `sh uninstall.sh`；Magisk 模块在 Magisk 里直接移除。

## 目录结构

```
cli/
  dpr                  # 唯一的 CLI 脚本（通用 zip 与 Magisk 模块共用）
  install.sh / uninstall.sh  # 无需 root 的安装 / 卸载脚本
  build.sh / zip.py    # 打包通用 zip 与 Magisk 模块 zip
  magisk/              # 仅 Magisk 模块元数据（module.prop、post-fs-data.sh、uninstall.sh）
  dist/                # 构建产物（git 忽略）
```
