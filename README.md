# QSH广角 2.6.8 双模式版

基于 **QSH广角 2.6** 修改的本地广角工具，面向 Android 版《和平精英》**1.39.13**。本包内含最终 APK 与完整可重建源码，无偿分享。

> **下载**：[Releases 安装包](https://github.com/xin3590/QSH-FOV/releases) ｜ **仓库**：<https://github.com/xin3590/QSH-FOV>

## 功能

“范围”页新增 **广角写入方式**：

- **仅第三人称**（默认）：只在当前相机模式为第三人称（PCM_Normal=0、PCM_Near=1）时，写本地 `PlayerCameraManager` 的实时 FOV；第一人称（PCM_FPP=4）、开镜/瞄准（PCM_Aim=2）、跳伞/飞机（PCM_Plane=3）不写。
- **旧版全局**：原来的共享 `PlayerCameraManager` 写法，所有视角一起变。下面的“下限 / 上限”是它的触发范围，只对旧版全局生效。
- “写入”开关仍在“广角”页。
- “检测”保留：在日志页扫描本地角色相机候选，输出 `qsh_fov_detect.csv`。

配置格式：

```text
mode fov gmin gmax scheme
```

- `mode`：bit0=写入，bit1=检测
- `fov`：目标 FOV
- `gmin/gmax`：旧版全局的触发范围
- `scheme`：0=仅第三人称，1=旧版全局
- 旧的四字段配置会自动按 `scheme=0` 读取。

## 安装与使用

1. 环境：Android、root、悬浮窗权限，游戏版本 **和平精英 1.39.13**。
2. 包名 `com.qsh.fov`。本包签名与原版 QSH 不同，**安装前先卸载原版**；如果此前装过同签名的检测版/第三人称版，可以直接覆盖。
3. 重装后 root 管理器（Magisk / KernelSU / APatch）里的授权可能失效，需要给 `com.qsh.fov` 重新允许；也可以在打开软件时处理 su 弹窗。
4. 打开软件 → “广角”页设置 FOV → “范围”页选择“仅第三人称”或“旧版全局” → 打开“写入”。
5. 仅第三人称：第三人称变广，第一人称/开镜保持原样；旧版全局：所有视角一起变。
6. 需要检测时：日志页点“检测”，等 3 秒看状态，再关闭或点“导出日志”；导出文件在 `Download/DSH-Go/qsh_fov_detect.csv`。

## 包内容

```text
apk/QSH广角_2.6.8_双模式版.apk      最终安装包（versionCode 25）
source/android/                      Java 源码、AndroidManifest、assets（panel.html / common.js）
source/native/probe.cpp             native 检测/写入守护进程源码
source/base/QSH_2.6.apk             原版底座（需自备，不随仓库分发；把原版 QSH广角 2.6 APK 放到该路径）
source/signing/qsh_test.keystore    本包使用的测试签名（alias=qsh，密码=qshpass）
source/tools/repack.py              APK 重打包工具
build.sh                            一键构建脚本
BUILD.md                            构建详细说明
分享帖.md                            发帖草稿
声明.txt                             分享/版权说明
```

## 源码构建

见 `BUILD.md`；一条命令：

```bash
bash build.sh
```

需要 aarch64 构建环境、静态 g++、JDK、Android SDK（android.jar）、dx、apktool、zipalign、apksigner。默认工具路径在 `build.sh` 顶部，可用环境变量覆盖。

## 说明

- 修改部分（Java 逻辑、面板 HTML/JS、native 检测程序、相机模式门控、双模式整合、构建脚本）无偿分享，禁止倒卖。详见 [声明.txt](声明.txt)。
- 原版 QSH广角 2.6 与《和平精英》的版权归原作者/厂商所有；原版底座 APK 不随本仓库分发。
- 游戏版本更新后偏移可能变化；源码里附带检测功能，可重新定位。使用本工具需要 root，并会通过 su 启动本地守护进程。
