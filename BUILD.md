# 构建说明

## 依赖

- aarch64 环境（本包在 Android 平板的 Ubuntu 24.04 proot 中构建；其他架构需修改交叉编译器）
- g++（静态链接）
- JDK `javac` 和 `java`
- Android SDK platform 的 `android.jar`（本包用 android-34）
- Android build-tools 的 `dx`（需要 d8 时自行替换命令）
- `apktool`、`zipalign`、`apksigner`、`python3`
- 当前路径默认值写在 `build.sh` 顶部，可用环境变量覆盖：
  - `ANDROID_JAR`（默认 `/usr/lib/android-sdk/platforms/android-34/android.jar`）
  - `DX`（默认 `/usr/lib/android-sdk/build-tools/debian/dx`）
  - `APKTOOL`、`ZIPALIGN`、`APKSIGNER`
  - `KEYSTORE`、`KEY_ALIAS`、`KEY_PASS`

## 构建

在包目录下：

```bash
bash build.sh
```

输出：`dist/QSH广角_2.6.8_双模式版.apk`

流程：

1. 用 `source/native/probe.cpp` 编译静态 aarch64 的 `qsh_fovd`（检测 + 双模式写入）。
2. 编译 `source/android/src/com/qsh/fov/*.java`，用 `dx` 生成 `classes.dex`。
3. 用 apktool 解码 `source/base/QSH_2.6.apk`，把版本改成 `versionCode 25 / versionName 2.6.8`，重新构建底座。
4. `source/tools/repack.py` 替换 `classes.dex`、`assets/qsh_fovd`、`assets/common.js`、`assets/panel.html`。
5. `zipalign` + `apksigner` 签名（默认使用 `source/signing/qsh_test.keystore`）。
6. `apksigner verify` 验证。

## 说明

- `source/android/assets/qsh_fovd` 是已编译的 native 程序，方便直接查看；`build.sh` 会用 `source/native/probe.cpp` 重新编译并覆盖。
- 仓库不随附原版底座 APK。请自行准备原版 QSH广角 2.6 APK，放到 `source/base/QSH_2.6.apk` 后再执行 `bash build.sh`（`build.sh` 已带缺失检查）。
- `source/signing/qsh_test.keystore` 是测试签名：alias=`qsh`，storepass/keypass=`qshpass`。如果不想公开私钥，删除它并换成自己的签名；换了签名后覆盖安装会失败，需要先卸载旧版。
- apktool 在缺少内置 aapt 时会打印降级警告并改用系统 aapt，通常仍能构建成功。
- 本源码不包含任何个人日志或设备数据。
