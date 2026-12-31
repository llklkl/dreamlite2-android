# 绘光 · DreamLite2

**[下载最新版 APK](https://github.com/llklkl/dreamlite2-android/releases/latest/download/dreamlite2.apk)** · [SHA-256 校验文件](https://github.com/llklkl/dreamlite2-android/releases/latest/download/dreamlite2.apk.sha256) · [全部版本](https://github.com/llklkl/dreamlite2-android/releases)

安卓离线文生图与单图编辑应用。模型下载一次后，提示词、照片和生成结果都在设备上处理。应用没有账号、远程推理接口或分析服务。

## 安装和使用

1. 在 Android 10 或以上的 64 位设备上[下载并安装 APK](https://github.com/llklkl/dreamlite2-android/releases/latest/download/dreamlite2.apk)。支持 arm64-v8a 和 x86_64。首次建议预留至少 1.6 GB 可用存储，生成时另需足够的运行内存。
2. 看到「模型未下载」时，可通过 Wi-Fi 下载约 1.39 GB 的模型，或选择从文件导入。也可以在电脑上[下载同一模型包](https://huggingface.co/Tommyksjw82/DreamLite2-mobile-android-onnx/resolve/69849c5be0a12639c27c268583a8a4fed799a6c1/DreamLite2-android-model-v1.bin)，传到手机后在应用里导入原始 `.bin` 文件，无需解压。导入时原文件和应用内的模型会各占一份空间。
3. 模型就绪后可开启飞行模式。选择「文生图」，从 512 × 512 开始，试试「一只橘猫坐在雪地里」。
4. 选择「单图编辑」，选取本地照片，描述想要的改动。例如，选一张杯子的照片，输入「把杯子的颜色改成蓝色」。输入照片会居中裁切为正方形，原文件保持不变。也可以对上一次结果点「继续编辑」。点「保存到相册」会在 `Pictures/Huiguang` 生成 PNG。

从 1.0.1 起，支持直接输入中文、英文或中英混合提示词。应用把原文交给模型，无需翻译服务。社区转换版的说明推荐使用英文，实测简单中文也能生成和编辑图片。复杂提示词效果不佳时，可简化描述或改用英文。

大尺寸更耗时，内存不足时请切回 512 × 512。推理在 CPU 上运行，实际速度取决于设备和温度。卸载应用或清除应用数据会移除应用内的模型。

## 后台运行和通知

下载或导入模型、生成或编辑图片、下载应用更新包时，绘光会启动 Android 前台服务。切换应用或锁屏后，展开通知即可查看进度、取消任务，点通知可回到绘光。通知不会显示提示词或照片。任务结束后，绘光会移除进度通知并释放唤醒锁。

Android 13 及以上版本请允许绘光发送通知。如果拒绝，任务仍可运行，但通知栏不会显示进度。可在系统设置的应用通知中重新开启。[Android 通知权限说明](https://developer.android.com/develop/ui/compose/notifications/notification-permission)

每次任务的 CPU 唤醒锁最多持有 1 小时，释放后任务仍可继续。强行停止应用、系统回收进程或触发[后台运行时限](https://developer.android.com/develop/background-work/services/fgs/timeout)仍可能中断任务。重新进入后，可点「下载模型」尝试断点续传。若页面已销毁，绘光会在进程存活期间为后台完成的任务保留结果最多 30 分钟。请及时返回并保存图片。

## 手动检查更新

点顶部的「检查更新」后，绘光才会访问 GitHub Releases。应用不会在启动、回到前台或后台定时检查。

1. 发现新版后点「下载更新」。绘光会校验 APK 的 SHA-256、包名、版本和签名，通过后保存到系统「下载」目录。
2. 先保存作品，再点「打开下载目录」，按提示的文件名找到 APK，点它并按照系统提示安装。如果设备无法直接打开下载列表，可在文件管理器中进入「下载」（Download）。选择「稍后」也会保留文件。
3. 绘光无需申请安装应用或管理所有文件的权限。部分手机会要求为打开 APK 的文件管理器[允许来自此来源的应用](https://support.google.com/pixelphone/answer/7391672?hl=zh-Hans)。安装完成后可自行删除下载的 APK。

从 v1.0.3 起，GitHub 发布的包名为 `com.llklkl.dreamlite`，沿用固定 CI 签名。后续版本可覆盖安装并保留模型。

- **从 v1.0.1 或 v1.0.2 的 GitHub 版本迁移时**，旧包名以 `.test` 结尾，新旧应用可以并存。请在新应用中重新导入或下载模型，确认可用后再决定是否卸载旧应用。
- **如果已安装同包名的本地构建版本**，签名不同时 Android 会拒绝覆盖安装。请先保留外部模型包和需要的文件，再卸载旧应用，安装 GitHub 版本。

## 模型和依赖

- 原模型为字节跳动的 [DreamLite2 Mobile](https://huggingface.co/ByteDance/DreamLite2)，采用 [CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/deed.zh-hans)，仅限非商业使用。
- 运行时下载 [Tommyksjw82 的社区 8 位 ONNX 转换版](https://huggingface.co/Tommyksjw82/DreamLite2-mobile-android-onnx)。模型权重未包含在 APK 和 Git 仓库中。模型包为 DLPK v1，大小为 1,390,271,833 字节，SHA-256 为 `8a7da587c4c95395c82dd8d9e7e7351f09a3ad00658ffa8179cacf7eef9c9903`。
- 模型文件格式与接口参考 [DreamLite Studio 的公开说明](https://github.com/bear2u/Dreamlite-mobile-app-test)。应用使用 Java、Android 原生界面和 ONNX Runtime Android 1.32.0。ONNX Runtime 许可及第三方声明见 [licenses](licenses/)。

## 开发

包名为 `com.llklkl.dreamlite`。使用 JDK 17 和 Android SDK 35，在仓库目录下运行 `./gradlew :app:assembleDebug` 可构建调试包。安装不同签名的同包名 APK 前请注意，卸载旧版本会清除应用数据。

### 通过 GitHub Actions 发布

[工作流](https://github.com/llklkl/dreamlite2-android/actions/workflows/build-apk.yml) 仅在推送 Git 标签时构建并自动创建对应的 [GitHub Release](https://github.com/llklkl/dreamlite2-android/releases)。普通分支推送和拉取请求不触发构建。CI 从标签去掉开头的 `v` 得到显示版本号，使用工作流运行编号加 2 作为 Android 内部版本号。重跑同一次构建时内部版本号不变。请用递增的 `v主版本.次版本.修订号` 标签发布，方便应用比较版本。

在要构建的提交上创建并推送带注释的标签。工作流会把标签注释用作 Release 正文，请只写本次更新内容。

```sh
git tag -a v1.0.6 -m "本次更新内容"
git push origin v1.0.6
```

发布成功后，Release 附件包含 `dreamlite2.apk` 和 `dreamlite2.apk.sha256`。将两者下载到同一目录，运行 `sha256sum -c dreamlite2.apk.sha256` 即可核验。

同一标签的 Release 已发布且两个附件齐全时，重新运行工作流会保留原附件。每次构建的产物另存于 Actions 的 Artifacts 区，保留 30 天。

GitHub 发布的 APK 使用独立的 CI 密钥。仓库的 Actions Secrets 分别保存 Base64 编码的 PKCS#12 密钥库（`DREAMLITE_CI_KEYSTORE_BASE64`，别名 `dreamlite`）和密码（`DREAMLITE_CI_KEYSTORE_PASSWORD`）。密钥缺失或签名证书指纹不匹配时，工作流停止发布。请单独备份密钥库和密码，避免更换签名导致用户无法覆盖升级。

可通过 `apksigner verify --print-certs dreamlite2.apk` 查看证书。固定 CI 证书的 SHA-256 指纹为 `185fc5d59eff79fbe825ede9c5bec2c07ff4b98f8fcd07a27a88e148cd113afe`。

### 构建签名安装包

本次交付使用 [scripts/build-apk.sh](scripts/build-apk.sh)。Linux 环境需准备 JDK 17 或更高版本、Android SDK Platform 35、Build Tools 35.0.0、curl、zip、unzip 和 OpenSSL。配置好 `JAVA_HOME` 和 `ANDROID_HOME` 后在项目根目录执行：

```sh
./scripts/build-apk.sh
(cd dist && sha256sum -c dreamlite2.apk.sha256)
```

脚本会从 Maven Central 下载并校验 ONNX Runtime Android。也可用 `ORT_AAR` 指向已有的 1.32.0 AAR。首次构建生成本地签名密钥，默认保存在 `.signing/`，后续构建会复用。请私密备份该目录，覆盖升级需要同一密钥。签名材料和 `dist/` 下的交付文件均不纳入版本控制。

### 验证

- [SmokeTest](app/src/test/java/com/llklkl/dreamlite/SmokeTest.java) 在 Robolectric 的 Android 15 环境中检查首次启动、文件选择、输入校验、草稿恢复、错误处理和取消。可使用 `./gradlew :app:testDebugUnitTest` 运行。
- [ManualUpdateTest](app/src/test/java/com/llklkl/dreamlite/ManualUpdateTest.java) 随上述命令运行，检查手动查询、取消下载、重试、签名比对、保存更新包和打开下载列表。
- [TaskServiceTest](app/src/test/java/com/llklkl/dreamlite/TaskServiceTest.java) 检查前台服务、通知权限、进度、取消操作、后台任务重连及唤醒锁释放。
- [ReleaseClientTest](tests/ReleaseClientTest.java) 使用 JDK 11 和 org.json 模拟 GitHub 响应，覆盖版本比较、限流、重定向及下载校验。
- [ModelStoreTest](tests/ModelStoreTest.java) 使用原始模型包测试中断、恢复、校验失败、导入和离线重启。HTTP 交互由测试模拟。
- [DreamTokenizerTest](tests/DreamTokenizerTest.java) 使用解包目录中的真实词表及模板验证分词和超长截断。
- [tests/run-pipeline.sh](tests/run-pipeline.sh) 在桌面 JVM 上调用应用的推理代码，生成一只红杯子，再以第一张图为输入将杯子改为蓝色。需要将 `ORT_JAR` 和 `JSON_JAR` 分别指向桌面版 ONNX Runtime 1.32.0 和 org.json 的 JAR，参数为解包后的模型目录、结果目录和边长。使用 `DREAMLITE_PROMPT_LANG=zh ./tests/run-pipeline.sh /path/to/model /tmp/huiguang 512` 测试中文，去掉环境变量则测试英文。该测试不经过 Android 的图片选择器或相册。
