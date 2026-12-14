# Notes · 小记

面向语雀小记的轻量 Android 原生客户端。快速记录、本地优先、后台同步，无需自建服务器。

[![Android CI](https://github.com/weepwood/Notes-Android/actions/workflows/android.yml/badge.svg)](https://github.com/weepwood/Notes-Android/actions/workflows/android.yml)
[![GitHub Release](https://img.shields.io/github/v/release/weepwood/Notes-Android)](https://github.com/weepwood/Notes-Android/releases/latest)

**[下载正式 APK](https://github.com/weepwood/Notes-Android/releases/latest)** · Android 10 (API 29) 及以上

## 使用

1. 安装 GitHub Releases 中的 Notes.apk。
2. 打开设置，输入自己的语雀 Personal Token 并验证连接。
3. 点击首页右下角加号，在底部浮层中记录；本地保存完成后自动关闭，后台同步不阻塞输入。
4. 长按桌面图标、添加桌面组件或快捷设置磁贴，也可通过系统分享和选中文本快速记录。

设置内支持检查更新；正式版本使用同一签名，可覆盖安装而不清除数据。

## 功能

- 原生卡片首页、下拉刷新、分页与离线缓存，支持系统深色模式。
- 底部编辑浮层、草稿恢复、系统分享、桌面小组件和快捷设置磁贴。
- Lake/HTML 正文的安全原生渲染，支持标题、粗体、斜体、引用、代码与链接；图片等复杂组件使用占位符。
- SQLite 本地持久化、WorkManager 后台上传、远端 ID 去重。
- 同步回执兼容、失败诊断、人工核对、云端存在性检查及本地移除记录。
- Personal Token 由 Android Keystore AES-GCM 加密保存；不写入源码和日志。

## 同步边界

本地保存与云端同步是不同的操作。未确认结果不会自动重复 POST，避免生成重复小记；可在设置中查看待核对记录。云端小记删除后，刷新时分批核验已绑定 ID；404/410 仅表示不存在或不可访问，不永久销毁本地原文。未发现公开的语雀小记 DELETE 接口，云端删除需在语雀完成。移除本地记录不会修改云端。

目前支持单账户，不支持完整双向编辑、账户切换、永久清理或备份恢复。网络及 Android 后台限制会影响同步时效。卸载或清除应用数据可能丢失尚未同步的内容；正文未进行应用级加密。

## 开发与测试

Kotlin + XML Views，Android SDK 35，Build Tools 35.0.0，Gradle 8.10.2，AGP 8.8.2，Kotlin 2.1.10，JDK 17（或兼容的 JDK 21）。不依赖 WebView、Compose 或自建后端。

配置 JDK 与 Android SDK 环境后：

```sh
./gradlew :app:testDebugUnitTest :app:assembleRelease :app:lintDebug
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
```

macOS Homebrew 开发环境可使用 `scripts/setup-sdk.sh`、`scripts/android-env.sh` 与 `scripts/build-android.sh`。SDK 许可证需本人接受。使用 `scripts/test-core.sh` 运行不依赖 Android SDK 的核心 JVM 测试（需 JDK、Gradle 与网络）。调试包 applicationId 后缀为 .debug，与正式应用数据隔离。

- [可靠性设计与验收](docs/RELIABILITY.md)
- [测试计划](docs/TEST_PLAN.md)
- [开源参考](docs/REFERENCES.md)
- [版本日志](CHANGELOG.md)

## 发布

main 与 PR 触发 GitHub Actions 构建；与 versionName 一致的 vX.Y.Z 标签触发正式签名发布。版本升级必须增加 versionCode。Release 提供 Notes.apk 与 Notes.apk.sha256；签名密钥只存放在仓库之外及 Actions Secrets 中，不接受签名变更。应用内检查更新仅打开官方发布页面，由 Android 系统安装器安装。

语雀接口依据：[官方 OpenAPI](https://github.com/yuque/yuque-open-cli/blob/main/spec/yuque-openapi.yaml)。
