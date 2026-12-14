# Notes

安卓原生快速捕捉工具，Kotlin + XML Views，不使用 WebView、Compose 或自建后端。

## 本地开发
- Android 10 (API 29) 起，compile/target SDK 35。
- Android Studio 或 JDK 17、Android SDK Platform 35、Build Tools 35.0.0。
- Gradle 8.10.2 / AGP 8.8.2 / Kotlin 2.1.10。
- 在项目根目录执行 `./gradlew :app:assembleDebug`，APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。
- 首次启动从设置输入自己的语雀 Token，不要把 Token 写入源码或日志。应用只调用固定 HTTPS 语雀地址。

## 当前实现
- 启动即聚焦编辑框；支持系统分享和选中文本。
- 本地 SQLite 先保存，再安排 WorkManager 后台上传；离线可记录。
- 本地历史、语雀小记分页、Token 的 Keystore AES-GCM 加密。
- POST 结果不确定时停止自动重试，防止重复小记。明确拒绝的记录可手动安排重试。
- 语雀 API：GET /api/v2/notes?page=1&limit=20；POST /api/v2/notes，JSON body。
- 官方契约：https://github.com/yuque/yuque-open-cli/blob/main/spec/yuque-openapi.yaml

## 尚待验收
- 真实 Android 构建与设备冷启动/键盘首帧测量、APK 体积；真实 Token 测试。
- 多账户隔离、Token 更新、结果不确定的人工对账、端到端异常恢复与重复提交测试。
- 草稿异常退出、任务调度与本地事务间的崩溃窗口、历史分页并发。
- 系统桌面组件、快捷设置磁贴、完整编辑暂不包含。
- 性能预算为目标，不代表实测。默认不提交、不推送、不发布。

## macOS 构建环境（）
本机已经有 Homebrew JDK 21，无需另装 JDK 17（源码目标仍为 Java 17）。
已安装并校验 Android command-line tools 19.0；Gradle Wrapper 8.10.2 已下载并校验。
未安装 Android SDK Platform 35、Build Tools 35.0.0 与 Platform Tools，因为 Google SDK 许可证尚未由用户接受。

在本机 Terminal 中执行：
```sh
cd ~/Documents/Notes
./scripts/setup-sdk.sh
./scripts/build-android.sh :app:assembleDebug :app:testDebugUnitTest
```
setup-sdk.sh 会显示 Google SDK 许可证，须本人决定是否接受。
安装到开启 USB 调试且已授权的 Android 手机：
```sh
. ./scripts/android-env.sh
adb devices
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
无需安装 Android Studio；模拟器可选，推荐先用真机验证。
不修改 shell 全局配置，环境变量由项目脚本配置。

## 原生入口和同步治理
- 长按应用图标「新建小记」；在快捷设置编辑界面添加「新建小记」磁贴；添加桌面小组件。
- Android 14 及以上磁贴使用 PendingIntent；锁屏时先解锁。
- WorkManager 单写入门闩 + 独立周期恢复（至少 15 分钟，受系统限制）；首次启动推迟后台初始化。
- 先显示本地历史，再异步获取云端记录；重复远端 ID 在分页时去重。
- 分享进入已有编辑器时追加内容；保存过程中收到的文本单独暂存。
- 核心 HTTP 结果判定独立测试：`./scripts/test-core.sh`（不依赖 Android SDK）。
- 仍需实机验证进程被强杀/旋转/极端多次分享、草稿落盘时机、WorkManager 持久化与 API 行为。

## 下载与更新
公开项目：https://github.com/weepwood/Notes-Android
正式版本：https://github.com/weepwood/Notes-Android/releases
应用设置 → 检查更新，比较正式版本号并打开 GitHub 发布页面；下载 Notes.apk 后由系统安装器更新。
不申请静默安装权限，不传输语雀 Token 给 GitHub。首次正式安装与后续版本必须使用同一签名。
GitHub Actions 在 main/PR 上测试构建，推送与 versionName 一致的 vX.Y.Z 标签时签名并发布。
每次发布需增加 versionCode；签名密钥保存在仓库之外，CI 仅从 GitHub Actions Secrets 读取。
此版本尚待 Android 真机和真实语雀账号验收。
