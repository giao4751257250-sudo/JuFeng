<p align="center">
  <img src="branding/Android-color.png" width="96" alt="聚峰山形图标">
</p>

# 聚峰 · 离线相册整理

在手机上按日期、星期和内容找图，核对连拍与重复副本。适用于 **Android 13 及以上的 ARM64 手机**。图像标签与中文文字识别模型随安装包提供，第一次打开也能离线使用。聚峰没有联网权限。

[下载 1.2.1 安装包](https://github.com/giao4751257250-sudo/JuFeng/releases/download/v1.2.1/JuFeng-1.2.1-arm64-v8a.apk) · [版本说明与校验文件](https://github.com/giao4751257250-sudo/JuFeng/releases/tag/v1.2.1) · [验证记录](VERIFICATION.md) · [构建说明](#本地打包)

| 时间线 | 星期多选 | 内容分类 | 重复组 |
| --- | --- | --- | --- |
| ![时间线](screenshots/time-view.png) | ![本周末](screenshots/week-picker.png) | ![内容分类](screenshots/ai-classification.png) | ![重复组](screenshots/duplicate-groups.png) |

截图取自模拟器，使用合成图片和虚构文档。

## 安装与首次打开

1. 在手机上下载 `JuFeng-1.2.1-arm64-v8a.apk`，核对来源和版本，使用系统安装器打开。源码压缩包用于开发，不能直接安装。
2. 首次使用点[「授予照片权限」](screenshots/permission.png)。Android 14 及以上可只选部分照片。仅试用时，可选用[16 张合成图](https://github.com/giao4751257250-sudo/JuFeng/releases/download/v1.2.1/JuFeng-test-images.zip)。Android 13 如需严格限定样本，建议使用模拟器或下方的独立验收包。
3. 系统已授予完整权限时，应用会要求再次确认整理范围。只想整理部分图片，可先在系统设置中修改聚峰的照片权限，回到应用点[「整理已授权照片」](screenshots/limited.png)。[部分照片授权说明](https://developer.android.com/about/versions/14/changes/partial-photo-video-access)

> **已装个人验收版的用户请保留原应用。** 公开版是 `com.localalbum.jufeng`，验收版是 `com.localalbum`。两者可同时安装，桌面名称相同，授权、索引和隔离记录各自保存。公开版无法接管旧版的恢复记录。请在原应用内先恢复隔离项，避免卸载或清除数据导致记录丢失。

## 整理方式

- **查找** 支持按日期区间和星期多选，时间与分类视图共享条件。筛选只查询本地索引，无需再次识别照片。
- **分类** 内置 ML Kit 图像标签与中文文字识别。结合文本布局区分普通截图、聊天记录、票据和文档，支持手动纠正。
- **查重** 以 SHA-256 核对可读取的文件内容，用 dHash 检索视觉相似图。自动删除预览只选完全重复副本，保留每种内容至少一张。
- **隐私** 不申请联网、位置或通讯录权限。识别文字和行框不写入数据库。系统相册和其他应用的同步设置由用户自己管理。
- **清理** 不确定时先隔离。隔离会移动原文件，无法节省空间。系统确认删除后可能无法撤销，请逐张核对。

## 手机操作

### 按星期找照片

在「按时间」或「AI 内容分类」顶部点[「按日期或星期查找」](screenshots/date-search.png)。已筛选时点当前日期或星期可以修改。周一至周日支持多选，再点一次取消选中。七天全选或都不选都表示不限星期。

| 想看什么 | 选择后点「查找」 |
| --- | --- |
| 所有周六 | 点「重置」再选「周六」，日期留空 |
| 每个周末 | 点「重置」再点「选周末」，会同时选中周六和周日 |
| [本周六和周日](screenshots/week-picker.png) | 点「本周」和「选周末」 |
| 上周整周 | 星期选「不限」，日期选「上周」 |
| 某月的每个周一和周五 | 点「重置」，选「周一」「周五」，输入当月第一天和最后一天 |

- 本周和上周按本地日历的周一到周日计算，近 7 天则从今天往前数。日期与星期同时设置时，两者都符合的照片才显示。单选某一天且星期冲突时，应用会提示那天实际是周几。
- 「不限」清除星期，保留日期。「不限日期」清除日期，保留星期。「重置」清空草稿，点「取消」放弃本次修改。返回[结果页](screenshots/week-results.png)可点「清除筛选」。时间与[分类页](screenshots/week-topics.png)共享条件，排序不改变条件。[没有匹配照片](screenshots/weekday-empty.png)时也可直接清除筛选。重复组和隔离目录不会按星期缩小范围。
- 查找使用本地索引，不重新解码照片或调用识别模型。需要复查资料时，先用星期和日期缩小范围，再点「重新区分」。

### 其他操作

- **按日期查找** 星期选「不限」。例如输入 `20260308`，结束日期留空，就能找到 2026 年 3 月 8 日当天的照片。也接受粘贴 `2026-03-08`、`2026/3/8` 或 `2026年3月8日`。输入结束日期时，结果包含首尾两天。「近 7 天」和「近 30 天」包含今天。点「清除日期」恢复全部已授权照片。
- **按时间** 点右上的「最新在前」可切换「最早在前」，同日内也按时间排序。按本地拍摄日分组。无可用拍摄时间时用媒体入库时间。首次识别显示进度，点「暂停扫描」保留已完成结果，点「继续扫描」恢复。
- **只看主分类** 默认打开。普通截图、聊天记录、票据和结构化文档各归一处，优先采用手动分类。关掉开关可以查看重叠的内容标签。资料类在分类首页只展示图标，不显示聊天和账单正文。
- **[重新区分](screenshots/recheck.png)** 旧版不保存 OCR 正文，无法直接追溯全部误判。先进入「AI 内容分类」，可选日期缩小范围，再点「截图与资料」右侧的「重新区分」，确认后复查当前筛选内的普通截图、聊天记录与票据。手动分类不会被覆盖。若之前已暂停扫描，此操作会继续未完成的扫描。
- **AI 内容分类** 先看 4 类截图与资料，再看 8 类人物与生活。只显示有照片的类别。点封面查看 [分类详情](screenshots/topic.png)，顶部横向切换。点原图可「调整分类」或「恢复自动分类」，只改这一张的本地索引。系统保留同一媒体编号且文件内容一致时，改名也能沿用你的分类。关闭「只看主分类」后，自拍也可以在人像中出现，票据也可归入文档。待识别、识别失败和其他分开显示。
- **重复组** 「完全重复」依据系统可读内容的 SHA-256。系统可能隐藏拍摄位置等元数据，同一画面仍可能有不同的定位信息。「视觉相似」仅供筛选。用「仅老旧高相似组」选超过 3、6 或 12 个日历月的整组。点图片进入[组内对照](screenshots/compare.png)，双击或双指放大，拖动查看细节，用「上一张」「下一张」保留倍率切换。逐张勾选或点「勾选其他照片，保留推荐图」。[每批最多 100 张](screenshots/selection.png)，每组至少留一张。要改保留哪张，先取消另一张的勾选。在 [确认窗口](screenshots/confirm.png) 再看一遍缩略图。
- **一键删除副本** 在「重复组」未手动勾选时，点「一键删除副本」。自动方案只在当前重复组筛选结果中选择完全重复的副本，跳过不同压缩版本、仅视觉相似的连拍图和有手动分类的照片。每种相同内容保留至少一张，每批最多 100 张。按[保留和删除清单](screenshots/copy-review.png)核对文件名、目录和日期，有疑问请取消并改用手动勾选或隔离。「继续删除」之后还有系统确认。聚峰不申请定位权限，系统隐藏的原始位置信息可能不同。
- **扫描过程中** 在重复组中可先看已识别出的完全重复图，暂停或完成后才能进行清理。
- **隔离** 优先用「一键移入隔离」。系统批准后原文件移到 `Pictures/LocalAlbumQuarantine/随机子目录/`。保留在同一存储卷，不转码。隔离不释放空间，其他相册及手机上已启用同步的软件仍可能看到它。这里没有加密或自动清空功能。
- **恢复** 进入「隔离」，勾选后点「恢复原目录」。恢复需要完整照片权限以检查同名文件。若存在同名文件、位置变化或摘要不符，会停止对应操作。1.0 隔离记录没有内容摘要，须先恢复、扫描，才能通过应用发起删除。**恢复完前不要卸载、清除应用数据或手动移动隔离目录。**
- **删除** 先看应用内确认，再由系统处理。系统确认后可能永久删除，聚峰无法撤销。无法确定时请取消。系统接收申请以后，其他应用仍可能更改文件，请勿在确认过程中同时编辑或清理同一组。[Android MediaStore 删除确认](https://developer.android.com/reference/android/provider/MediaStore#createDeleteRequest(android.content.ContentResolver,%20java.util.Collection%3Candroid.net.Uri%3E))

## 项目目录

```text
JuFeng/
├── app/
│   ├── build.gradle.kts、proguard-rules.pro
│   ├── schemas/com.localalbum.data.AlbumDatabase/     # 1、2、3 版 Room 结构
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── java/com/localalbum/
│       │   │   ├── AlbumApp.kt、MainActivity.kt
│       │   │   ├── data/         # 相册读取、权限范围、索引与迁移
│       │   │   ├── analysis/     # 日期与星期索引、ML Kit、分类、dHash 和分组
│       │   │   ├── scan/         # WorkManager、增量任务与进度
│       │   │   ├── safety/       # 选中项核验、隔离、恢复、系统确认
│       │   │   └── ui/           # 星期多选、时间线、分类、预览、重复组
│       │   ├── assets/licenses/  # 随包字体许可
│       │   └── res/              # 山景题图、题字、图标与备份排除规则
│       ├── test/                 # 单元测试
│       ├── androidTest/          # 合成样本和测试清单
│       ├── androidTestDebug/     # 仅模拟器运行的集成与性能测试
│       ├── phoneCheck/           # 独立验收应用，移除相册读取权限
│       └── androidTestPhoneCheck/ # 真机专用测试，只操作本次生成的图片
├── gradle/wrapper/、gradlew、gradlew.bat
├── branding/、screenshots/
├── benchmark.csv                # 1.1.0 与 1.2.0 历史扫描计时
└── VERIFICATION.md
```

## 本地打包

使用 JDK 17、Android SDK Platform 35、Build Tools 35.0.0、Platform-Tools 和项目附带的 Gradle 8.11.1 Wrapper。以下示例适用于 macOS。首次构建需要下载依赖，缓存齐全后可以加 `--offline`。Windows 请使用 `gradlew.bat`。

```sh
git clone https://github.com/giao4751257250-sudo/JuFeng.git
cd JuFeng
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/build-tools/35.0.0:$PATH"
./gradlew --max-workers=1 :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
```

- 公开版的构建产物在 `app/build/outputs/apk/release/app-release-unsigned.apk`。自行分发前需使用自己的[发布签名](https://developer.android.com/studio/publish/app-signing)。请将密钥和口令保存在仓库外。自行签名构建无法覆盖下载页的官方签名版本。
- 仅在测试环境运行 `./gradlew --max-workers=1 :app:assembleAcceptance` 可生成验收版。此版本关闭调试，使用本机调试证书，包名为 `com.localalbum`。请勿将验收包作为公开安装包。
- 支持 `arm64-v8a`，最低 API 33，目标 API 35。题字使用 [LXGW WenKai Lite](https://github.com/lxgw/LxgwWenKai-Lite/tree/91467e916d828a925d7dff05da649e89355976d8) 的裁剪版 Jufeng Title，随包附上[字体许可](app/src/main/assets/licenses/WenKai-OFL.txt)。另见[图标与合成素材说明](branding/README.md)。

### 通过 USB 安装公开版

在同一目录下载发布页的 APK、测试图 ZIP 和 `SHA256SUMS.txt`。运行第一条命令核对文件，再在手机上确认本机的 USB 调试授权。将下方的 `SERIAL` 换成目标设备号。安装只使用 APK 文件。

```sh
shasum -a 256 -c SHA256SUMS.txt
adb devices
adb -s SERIAL install -r JuFeng-1.2.1-arm64-v8a.apk
```

如果签名冲突，请保留原应用并检查来源。不要为了安装新包而卸载持有隔离记录的旧版。测试结束后可关闭 USB 调试。

## 只用合成图的 USB 验收

手机测试的构建参数会选用支持 API 37 的 AndroidX 测试组件，首次构建可能需要从官方仓库下载。真机专用验收包名为 `com.localalbum.phonecheck`。构建时移除相册读取权限，配套测试 APK 也没有照片或网络权限。模拟器上自动点系统框的测试类不会编入这一对 APK。仅在这两个临时包都未安装的设备使用。手机若显示「聚峰验收」及其配套测试安装请求，核对后由用户手动允许。验收过程无需同意照片、通讯录、定位、无障碍或设备管理权限。安装后点「完成」。运行时保持手机解锁、亮屏，等验收界面自动完成。若息屏后电脑端超时，先解锁并回到「聚峰验收」让它完成回收。核对本轮已结束、无残留样本后再重试，避免同时启动两轮。

```sh
./gradlew --max-workers=1 -PverifyPhone=true :app:assemblePhoneCheck :app:assemblePhoneCheckAndroidTest :app:lintPhoneCheck
adb -s SERIAL install app/build/outputs/apk/phoneCheck/app-phoneCheck.apk
adb -s SERIAL install app/build/outputs/apk/androidTest/phoneCheck/app-phoneCheck-androidTest.apk
adb -s SERIAL shell am instrument -w -r -e class com.localalbum.IsolatedPhoneTest -e ownSamples true com.localalbum.phonecheck.test/androidx.test.runner.AndroidJUnitRunner
```

测试独立生成 14 张图片并新增 1 张，用本次创建者、随机目录、媒体 URI、名称和摘要校验，验证分类、日期筛选、星期与自然周、多选取消、排序、主分类切换、查重、增量、放大对照、保留图保护，以及取消一键删除、隔离和手动删除。不会确认系统删除或处理已有图片。只回收本次生成且校验一致的 15 张样本。系统照片应用若已设置自动备份，测试期间可自行开启飞行模式并关闭 Wi-Fi。聚峰不改动手机联网设置。若验收日志出现 `cleanup=15/15` 和 `OK (1 test)`，可卸载刚安装的两个测试包。

```sh
adb -s SERIAL uninstall com.localalbum.phonecheck.test
adb -s SERIAL uninstall com.localalbum.phonecheck
```

若中途中断，未通过核验的项目会留在本轮 `Pictures/JuFengProof_…/`，请勿用通配符批量删除。普通用户不需安装自动测试 APK。发布页的 `JuFeng-test-images.zip` 是供手动验收的同主题样本，可只在专用模拟器或系统「部分照片」权限中使用。压缩包内有 16 张图。编号 09、10、11、15 分别为票据、聊天记录、文档、普通截图。编号 02 和 13 是完全重复的橙子，03 和 14 是压缩不同的猫。测试时关闭老旧筛选，避免新导入样本被过滤。
