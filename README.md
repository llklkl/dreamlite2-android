# 绘光 · DreamLite2

**[下载最新测试版 APK](https://github.com/llklkl/dreamlite2-android/releases/latest/download/dreamlite2.apk)** · [SHA-256 校验文件](https://github.com/llklkl/dreamlite2-android/releases/latest/download/dreamlite2.apk.sha256) · [全部版本](https://github.com/llklkl/dreamlite2-android/releases)

安卓离线文生图与单图编辑应用。模型下载一次后，提示词、照片和生成结果都在设备上处理。应用没有账号、远程推理接口或分析服务。

## 安装和使用

「绘光测试版」使用独立包名 `com.llklkl.dreamlite.test`，可与本地构建的「绘光」并存，模型数据各自独立。**每次云端构建都使用新签名，安装新版前需卸载旧测试版。** 卸载会清除应用内的模型，建议保留模型包以便重新导入。

1. 在 Android 10 或以上的 64 位设备上[下载并安装 APK](https://github.com/llklkl/dreamlite2-android/releases/latest/download/dreamlite2.apk)。支持 arm64-v8a 和 x86_64。首次建议预留至少 1.6 GB 可用存储，生成时另需足够的运行内存。
2. 打开应用，通过 Wi-Fi 下载约 1.39 GB 的模型。也可以在电脑上[下载同一模型包](https://huggingface.co/Tommyksjw82/DreamLite2-mobile-android-onnx/resolve/69849c5be0a12639c27c268583a8a4fed799a6c1/DreamLite2-android-model-v1.bin)，传到手机后在应用里导入原始 `.bin` 文件，无需解压。导入时原文件和应用内的模型会各占一份空间。
3. 模型就绪后可开启飞行模式。选择「文生图」，从 512 × 512 开始，试试「一只橘猫坐在雪地里」。
4. 选择「单图编辑」，选取本地照片，描述想要的改动。例如，选一张杯子的照片，输入「把杯子的颜色改成蓝色」。输入照片会居中裁切为正方形，原文件保持不变。也可以对上一次结果点「继续编辑」。点「保存到相册」会在 `Pictures/Huiguang` 生成 PNG。

从 1.0.1 起，支持直接输入中文、英文或中英混合提示词。应用把原文交给模型，无需翻译服务。社区转换版的说明推荐使用英文，实测简单中文也能生成和编辑图片。复杂提示词效果不佳时，可简化描述或改用英文。

大尺寸更耗时，内存不足时请切回 512 × 512。推理在 CPU 上运行，实际速度取决于设备和温度。卸载应用或清除应用数据会移除应用内的模型。

## 模型和依赖

- 原模型为字节跳动的 [DreamLite2 Mobile](https://huggingface.co/ByteDance/DreamLite2)，采用 [CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/deed.zh-hans)，仅限非商业使用。
- 运行时下载 [Tommyksjw82 的社区 8 位 ONNX 转换版](https://huggingface.co/Tommyksjw82/DreamLite2-mobile-android-onnx)。模型权重未包含在 APK 和 Git 仓库中。模型包为 DLPK v1，大小为 1,390,271,833 字节，SHA-256 为 `8a7da587c4c95395c82dd8d9e7e7351f09a3ad00658ffa8179cacf7eef9c9903`。
- 模型文件格式与接口参考 [DreamLite Studio 的公开说明](https://github.com/bear2u/Dreamlite-mobile-app-test)。应用使用 Java、Android 原生界面和 ONNX Runtime Android 1.32.0。ONNX Runtime 许可及第三方声明见 [licenses](licenses/)。

## 开发

包名为 `com.llklkl.dreamlite`。使用 JDK 17 和 Android SDK 35，在仓库目录下运行 `./gradlew :app:assembleDebug` 可构建调试包。安装不同签名的同包名 APK 前请注意，卸载旧版本会清除应用数据。

### 通过 GitHub Actions 发布测试版

[工作流](https://github.com/llklkl/dreamlite2-android/actions/workflows/build-apk.yml) 仅在推送 Git 标签时构建测试版并自动创建对应的 [GitHub Release](https://github.com/llklkl/dreamlite2-android/releases)。普通分支推送和拉取请求不触发构建。标签名不改变应用内的版本号，发新版前请先同步更新 `app/build.gradle` 和 `scripts/build-apk.sh` 中的版本号。

在要构建的提交上创建并推送新标签，例如：

```sh
git tag v1.0.2
git push origin v1.0.2
```

发布成功后，Release 附件包含 `dreamlite2.apk` 和 `dreamlite2.apk.sha256`。将两者下载到同一目录，运行 `sha256sum -c dreamlite2.apk.sha256` 即可核验。

同一标签的 Release 已发布且两个附件齐全时，重新运行工作流会保留原附件。每次构建的产物另存于 Actions 的 Artifacts 区，保留 30 天。云端签名密钥在临时运行器上生成，不读取本地签名材料。

### 构建签名安装包

本次交付使用 [scripts/build-apk.sh](scripts/build-apk.sh)。Linux 环境需准备 JDK 17 或更高版本、Android SDK Platform 35、Build Tools 35.0.0、curl、zip、unzip 和 OpenSSL。配置好 `JAVA_HOME` 和 `ANDROID_HOME` 后在项目根目录执行：

```sh
./scripts/build-apk.sh
(cd dist && sha256sum -c dreamlite2.apk.sha256)
```

脚本会从 Maven Central 下载并校验 ONNX Runtime Android。也可用 `ORT_AAR` 指向已有的 1.32.0 AAR。首次构建生成本地签名密钥，默认保存在 `.signing/`，后续构建会复用。请私密备份该目录，覆盖升级需要同一密钥。签名材料和 `dist/` 下的交付文件均不纳入版本控制。

### 验证

- [SmokeTest](app/src/test/java/com/llklkl/dreamlite/SmokeTest.java) 在 Robolectric 的 Android 15 环境中检查首次启动、文件选择、输入校验、草稿恢复、错误处理和取消。可使用 `./gradlew :app:testDebugUnitTest` 运行。
- [ModelStoreTest](tests/ModelStoreTest.java) 使用原始模型包测试中断、恢复、校验失败、导入和离线重启。HTTP 交互由测试模拟。
- [DreamTokenizerTest](tests/DreamTokenizerTest.java) 使用解包目录中的真实词表及模板验证分词和超长截断。
- [tests/run-pipeline.sh](tests/run-pipeline.sh) 在桌面 JVM 上调用应用的推理代码，生成一只红杯子，再以第一张图为输入将杯子改为蓝色。需要将 `ORT_JAR` 和 `JSON_JAR` 分别指向桌面版 ONNX Runtime 1.32.0 和 org.json 的 JAR，参数为解包后的模型目录、结果目录和边长。使用 `DREAMLITE_PROMPT_LANG=zh ./tests/run-pipeline.sh /path/to/model /tmp/huiguang 512` 测试中文，去掉环境变量则测试英文。该测试不经过 Android 的图片选择器或相册。
