# Notes Android 开发与故障定位

适用于 v0.4.0。只想在手机上写笔记时，直接阅读[使用指南](GITHUB_SYNC.md)。本页介绍从新检出开始构建、选择测试和定位问题的方法。

## 从空目录开始

以下命令适用于 macOS 或 Linux。准备 Git、JDK 17 或 21、Node.js 22 或更高版本。先运行不依赖设备的检查。

```sh
git clone https://github.com/weepwood/Notes-Android.git
cd Notes-Android
git status --short --branch
node --test auth-service/*.test.mjs
./scripts/test-core.sh
```

默认检出 main。复现正式版本时，先在干净的检出目录运行 `git switch --detach v0.4.0`。核心测试使用 Gradle Wrapper 提供的 Kotlin 编译器和 JUnit，首次运行可能下载 Gradle 和 jsoup。通过时可看到 Node 测试失败数为零、JUnit 输出 `OK` 和测试数量。此时尚未运行设备测试。

## 安装调试版

在 Android Studio 中打开含 `settings.gradle.kts` 的项目根目录。命令行构建需要 Android SDK 35、Build Tools 35.0.0 和 platform-tools。设置 `ANDROID_HOME` 或在根目录的 `local.properties` 中填写本机的 `sdk.dir`。已有 SDK 路径异常时，按 [android-env.sh](../scripts/android-env.sh) 中的查找顺序检查环境变量和本机配置。

```sh
. ./scripts/android-env.sh
java -version
./gradlew --version
./scripts/build-android.sh :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
adb devices
```

确认目标模拟器在线后，将示例序列号换成实际值。

```sh
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
```

启动 **Notes Test**，新建本机 Markdown 库，离线保存一条合成文本。退出再打开，核对标题和正文。调试版包名为 `com.weepwood.yuquecapture.debug`，正式版为 `com.weepwood.yuquecapture`，数据互相隔离。默认构建无需部署授权服务。若需验证网页授权，请按[服务配置](../auth-service/README.md)成对配置公开参数。

## 按现象定位

以下源码位于 [Kotlin 主目录](../app/src/main/java/com/weepwood/yuquecapture/)及其 [github 子目录](../app/src/main/java/com/weepwood/yuquecapture/github/)。

| 现象 | 先核对 | 代码入口 |
| --- | --- | --- |
| 离线保存后找不到记录 | 包名、当前库、草稿和已保存状态 | 小记的 DraftJournal、Store，Markdown 的 GitEditing、GitStore |
| 语雀创建请求超时 | 查远端是否已有记录，再核对待确认队列，避免重复创建 | SyncPolicy、SyncDrain、CreateReceipt、ReconcileActivity |
| 手机保存后电脑看不到 | 核对私有仓库、默认分支、待发批次与远端提交 | GitPlan、GitSync、GitCommits、GitWorker |
| 电脑和手机改了同一篇 | 先保留两版，检查共同基线和恢复记录 | GitPlan、GitHistoryActivity、GitDetailActivity |
| Markdown 链接无法打开 | 检查源文件路径、相对路径和目标是否在库内 | GitReading、GitMarkdown |
| 导出文件无法恢复 | 区分小记备份和 Markdown 导出，先回读验证，保留旧文件 | BackupCodec、ArchiveWrite、GitArchive、GitTransfer |

## 验证改动

- **数据模型或合并规则**。运行核心测试，再按[可靠性规则](RELIABILITY.md)核对异常分支。
- **SQLite、后台任务或进程重启**。在可丢弃的测试模拟器上运行下方第一条命令。脚本会安装调试包并强制停止调试进程，避免使用存有未备份笔记的环境。
- **网页授权**。第二条命令使用本机测试服务和模拟授权。真实账号授权与跨设备同步需要单独验收。

```sh
ANDROID_SERIAL=emulator-5554 ./scripts/test-android.sh
ANDROID_SERIAL=emulator-5554 ./scripts/test-github-login.sh
```

完整验收条件见[测试计划](TEST_PLAN.md)。[构建工作流](../.github/workflows/android.yml)列出 main、PR 和发布标签对应的任务。普通 main 推送运行构建检查，正式签名发布由版本标签触发。

## 换机或清理开发目录前

源码仓库、手机应用数据和个人笔记仓库分别保存。重新克隆只能恢复已推送的源码与文档。先检查本地状态，再对需要保留的数据单独备份。

```sh
git fetch origin
git status --short --branch --untracked-files=all
git branch -vv
git log --oneline --branches --not --remotes=origin
git worktree list
git stash list
git ls-files --others --ignored --exclude-standard
```

核对本地分支和标签在远端的实际指向。即使工作区干净，也要检查未跟踪文件、忽略项、其他工作树和密钥的保管位置。构建缓存可以重建，私有配置与正式签名材料应在仓库外妥善保管。清除手机数据前按[备份说明](GITHUB_SYNC.md#备份隐私与退出)验证导出或远端内容。提交问题时使用合成文本，移除令牌、回调参数、私人仓库名和笔记正文。
