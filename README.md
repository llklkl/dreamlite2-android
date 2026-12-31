# 绘光 · DreamLite2

在 Android 手机上用一句话生成图片或修改照片。无需登录，模型就绪后即可离线创作。提示词、照片和生成结果都留在设备上。

**[下载最新版 APK][apk]**　·　[下载模型包（1.39 GB）][model]　·　[版本说明][releases]　·　[APK 校验文件][checksum]　·　[应用截图](#应用截图)

| 文生图 · 雪山湖泊 | 单图编辑 · 改成水彩 |
| :---: | :---: |
| ![晨光照亮雪峰和薄雾笼罩的湖面](docs/images/lake.png) | ![同一片湖泊和雪峰，转为带纸张纹理的水彩画](docs/images/lake-watercolor.png) |
| 日出时分，宁静的高山湖泊，远处是连绵的雪峰，湖面飘着薄雾，电影感风光摄影 | 将这张照片改成细腻的水彩画，保留原有构图，突出水彩纸的纹理 |

这组 512 × 512 的本地推理示例使用了应用内置的中文提示词。先选「文生图」→「雪山湖泊」→「生成图片」，再点「继续编辑」→「改成水彩」→「开始编辑」。

## 安装与首次使用

需要 **Android 10 或更高版本**，支持 `arm64-v8a` 和 `x86_64`。建议预留至少 **1.6 GB** 可用存储。APK 不含模型，安装后看到「模型未下载」时，任选一种方式即可。

- **在线下载**　连接 Wi-Fi，点「下载模型」。如果网络中断，再点一次可尝试断点续传。
- **从文件导入**　如果手机无法连接 Hugging Face，可用能访问该站的电脑[下载模型包][model]，把 `DreamLite2-android-model-v1.bin` 原样传到手机，点「从文件导入模型包 (.bin)」。无需解压。导入时原文件和应用内的模型各占约 1.39 GB。

看到「本地就绪」后，开启飞行模式也能使用。

## 应用截图

| 下载与导入模型 | 文生图结果 | 单图编辑结果 |
| :---: | :---: | :---: |
| [![模型未下载时的在线下载和本地文件导入入口](docs/images/app-setup.png)](docs/images/app-setup.png) | [![文生图页面的生成结果及继续编辑、保存到相册按钮](docs/images/app-generate.png)](docs/images/app-generate.png) | [![单图编辑页面的参考图与编辑结果](docs/images/app-edit.png)](docs/images/app-edit.png) |

点击截图可查看原图。截图来自 Robolectric 的 Android 15 原生图形模式，模型在本地实际运行。界面中的耗时仅反映测试环境的表现。

## 生成、编辑与保存

- **生成图片**　支持中文、英文和中英混合提示词，无需在线翻译。建议先用 512 × 512 生成第一张图，也可选 768 × 768 或 1024 × 1024。固定「随机种子」和画布尺寸便于比较提示词的效果。
- **编辑照片**　在「单图编辑」中点「选择照片」，输入想改动的内容，例如「把杯子的颜色改成蓝色」，再点「开始编辑」。画面会居中裁切为正方形，原照片不变。
- **保存作品**　点「保存到相册」，图片以 PNG 格式保存在 `Pictures/Huiguang`。想保留修改前后的两张图，请先保存第一张，再点「继续编辑」。

### 推理方式

文生图和单图编辑默认使用「GPU 优先」。在「随机种子」下方的「推理方式」中可切换为「仅 CPU」，绘光会记住选择。两种方式共用现有模型，无需重新下载或转换。

启用 WebGPU 时，部分运算仍可能由 CPU 完成。如果 GPU 不可用，绘光会自动改用 CPU。若 GPU 推理中途出现可恢复的错误，绘光会保留原输入和随机种子，用 CPU 从头重试一次。可在结果图下方查看本次推理方式和总耗时。

## 后台任务与更新

下载或导入模型、生成或编辑图片、下载更新包时，可以切换应用或锁屏。展开通知可查看进度或取消任务，点通知即可返回绘光。通知不显示照片和提示词。Android 13 及以上版本需要允许[发送通知](https://developer.android.com/develop/ui/compose/notifications/notification-permission)才能在通知栏查看进度，拒绝后任务仍可运行。

**仅手动检查更新。** 点顶部「检查更新」才会查询 GitHub Releases。发现新版后点「下载更新」，绘光会核对 SHA-256、包名、版本和签名，通过后将 APK 保存到系统「下载」目录。

保存作品后，点「打开下载目录」，按提示的文件名找到 APK 并点击安装。若无法打开目录，可手动进入文件管理器的「下载」。选「稍后」也会保留文件。绘光无需申请「安装未知应用」权限，部分设备会要求为文件管理器[允许来自此来源的应用](https://support.google.com/pixelphone/answer/7391672?hl=zh-Hans)。

## 常见问题

**为什么生成较慢，或任务在后台中断？**

设备温度、可用内存和画布尺寸都会影响耗时。可在同一台手机上固定提示词、参考图、画布尺寸和随机种子，对比「GPU 优先」与「仅 CPU」的耗时。内存不足时请关闭其他应用，改用 512 × 512。

前台服务每次最多持有 CPU 唤醒锁 1 小时，释放后任务仍可继续。强行停止应用、系统回收进程或达到[后台运行时限](https://developer.android.com/develop/background-work/services/fgs/timeout)都可能中断任务。若页面已销毁，进程存活时会为后台完成的任务保留结果最多 30 分钟，请及时返回保存。

**为什么模型导入失败？**

绘光只接受上方链接对应的完整 `.bin` 文件。原始 `.safetensors` 权重或单个 ONNX 文件无法直接导入。请检查文件大小、校验值和剩余存储空间。

**更新后需要重新下载模型吗？**

从 GitHub 发布的同包名、同签名版本覆盖升级，模型会保留。旧版包名以 `.test` 结尾，与新版可并存，但需在新版中重新导入或下载。若安装了同包名、不同签名的本地构建，需先卸载才可切换。**卸载或清除应用数据会删除应用内模型**，请先备份模型包和作品。

## 模型来源与许可

原模型为字节跳动的 [DreamLite2 Mobile](https://huggingface.co/ByteDance/DreamLite2)，采用 [CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/deed.zh-hans)，**仅限非商业使用**。绘光实际加载的是 [Tommyksjw82 转换的社区 8 位 ONNX 模型](https://huggingface.co/Tommyksjw82/DreamLite2-mobile-android-onnx)。模型包格式与接口参考 [DreamLite Studio](https://github.com/bear2u/Dreamlite-mobile-app-test)。

<details>
<summary>核对模型包、APK 与签名</summary>

模型包为 DLPK v1，共 1,390,271,833 字节。以下命令可在下载目录中分别核验模型包、[APK][apk] 和签名。请将 [APK 校验文件][checksum] 与 APK 放在同一目录。

```sh
sha256sum DreamLite2-android-model-v1.bin
sha256sum -c dreamlite2.apk.sha256
apksigner verify --print-certs dreamlite2.apk
```

- 模型包 SHA-256 为 `8a7da587c4c95395c82dd8d9e7e7351f09a3ad00658ffa8179cacf7eef9c9903`。
- GitHub 发布版的签名证书 SHA-256 为 `185fc5d59eff79fbe825ede9c5bec2c07ff4b98f8fcd07a27a88e148cd113afe`。

</details>

<details>
<summary>开发、测试与发布</summary>

绘光使用 Java、Android 原生界面和 ONNX Runtime Android 1.32.0，包名为 `com.llklkl.dreamlite`。运行时许可与第三方声明见 [licenses](licenses/)。

### 构建与测试

使用 JDK 17 和 Android SDK 35，在仓库根目录运行以下命令。

```sh
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

- [Robolectric 测试](app/src/test/java/com/llklkl/dreamlite/)覆盖创作界面、任务通知、取消、后台重连和更新流程。
- 独立 JVM 测试覆盖 [GitHub 更新](tests/ReleaseClientTest.java)、[模型导入与断点续传](tests/ModelStoreTest.java)、[分词与截断](tests/DreamTokenizerTest.java)。
- [推理测试](tests/run-pipeline.sh)在桌面 JVM 上生成红杯子，再把杯子改成蓝色。将 `ORT_JAR` 和 `JSON_JAR` 分别指向桌面版 ONNX Runtime 1.32.0 和 org.json 的 JAR，执行 `DREAMLITE_PROMPT_LANG=zh ./tests/run-pipeline.sh /path/to/model /tmp/huiguang 512`。第一个参数是解包后的模型目录，去掉环境变量即可测试英文。

### 签名与发布

在 Linux 上配置 `JAVA_HOME` 和 `ANDROID_HOME`，安装 Build Tools 35.0.0、curl、zip、unzip 和 OpenSSL，运行 [`./scripts/build-apk.sh`](scripts/build-apk.sh) 可生成 `dist/dreamlite2.apk`。脚本自动下载并校验 ONNX Runtime Android，也可用 `ORT_AAR` 指向本地 AAR。首次构建生成的本地密钥默认保存在 `.signing/`，请妥善备份。

[GitHub Actions](.github/workflows/build-apk.yml) 仅在推送 Git 标签时构建并发布。使用递增的 `v主版本.次版本.修订号` 带注释标签，注释只写本次更新内容。显示版本号取自标签，内部版本号为工作流运行编号加 2。重跑同一次构建不会替换已完整发布的附件。构建产物另存于 Actions，保留 30 天。

发布版使用独立的固定密钥。Actions Secrets 中的 `DREAMLITE_CI_KEYSTORE_BASE64` 保存 Base64 编码的 PKCS#12 密钥库，别名为 `dreamlite`，`DREAMLITE_CI_KEYSTORE_PASSWORD` 保存密码。密钥缺失或证书指纹不匹配时会停止发布。

</details>

[apk]: https://github.com/llklkl/dreamlite2-android/releases/latest/download/dreamlite2.apk
[model]: https://huggingface.co/Tommyksjw82/DreamLite2-mobile-android-onnx/resolve/69849c5be0a12639c27c268583a8a4fed799a6c1/DreamLite2-android-model-v1.bin
[releases]: https://github.com/llklkl/dreamlite2-android/releases
[checksum]: https://github.com/llklkl/dreamlite2-android/releases/latest/download/dreamlite2.apk.sha256
