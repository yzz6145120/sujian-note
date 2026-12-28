# tools/ · 本地编译依赖（全部不入库）

`android/build_apk.sh` 需要的二进制/工具链，均可从阿里云 Maven 镜像或 DevEco Studio 获取，重新下载到下列位置即可：

| 路径 | 来源 | 说明 |
|---|---|---|
| `dl/android-all.jar` | `https://maven.aliyun.com/repository/public/org/robolectric/android-all/15-robolectric-12650502/android-all-15-robolectric-12650502.jar`（约 184 MB） | 编译 classpath、D8 `--lib`、`aapt2 link -I` 的框架资源 |
| `dl/r8.jar` | `https://maven.aliyun.com/repository/google/com/android/tools/r8/8.13.25/r8-8.13.25.jar` | 内含 `com.android.tools.r8.D8`（D8 8.13.25） |
| `dl/apksig.jar` | `https://maven.aliyun.com/repository/google/com/android/tools/build/apksig/8.13.25/apksig-8.13.25.jar` | `com.android.apksig.ApkSigner`（v2/v3 签名）与 `ApkVerifier` |
| `dl/ort-android.aar` | `com.microsoft.onnxruntime:onnxruntime-android:1.18.0`（约 24 MB；阿里云 `https://maven.aliyun.com/repository/public/com/microsoft/onnxruntime/onnxruntime-android/1.18.0/onnxruntime-android-1.18.0.aar`，或 Maven Central 同路径）。`build_apk.sh` 缺失时会自动尝试下载；脚本只用其中的 `classes.jar` 和 `jni/arm64-v8a/*.so`（手写识别本地推理） |
| `dl/aapt2.jar` | `https://maven.aliyun.com/repository/google/com/android/tools/build/aapt2/8.13.25-14304508/aapt2-8.13.25-14304508-windows.jar` | 仅用于解压出 `aapt2.exe` |
| `bt/aapt2.exe` | 从 `dl/aapt2.jar` 解压 | aapt2 2.20-14304508（Windows x64） |
| JDK | DevEco Studio 自带 JBR：`/d/APP/DevEco Studio/jbr/bin` | `javac 25.0.2`（`-source 8 -target 8`）、`java`、`keytool`；可用环境变量 `JBR` 覆盖路径 |

`pack_apk.py`、`SignApk.java`、`VerifyApk.java` 是本仓库自带的源码（会入库）：

- `pack_apk.py <base.apk> <classes.dex> <out.apk> [jni_dir]`：把 `classes.dex`（和可选的 `lib/<abi>/*.so`）追加进 aapt2 link 产物；`resources.arsc` 保持 STORED 并写 `0xD935` 对齐 extra 使其数据偏移 4 字节对齐（zipalign 等价），`.so` 保持 STORED 且页对齐（4096），并自检打印各条目偏移。
- `SignApk.java`：调用 `ApkSigner.Builder` 签发 v2 + v3 两个签名块（不启用 v1）。
- `VerifyApk.java`：调用 `ApkVerifier` 校验输出。

> 当前环境使用的 aapt2 / D8 / apksig 来自同一套 build-tools 8.13.25 系构件，与上述坐标版本一致；若镜像路径变动，按版本号替换即可。
