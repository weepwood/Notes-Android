# Notes · 小记

本地优先的 Android 笔记应用。原有语雀小记继续独立运行，v0.4.0 新增离线 Markdown 笔记库和 GitHub 个人私有仓库双向同步。

[![Android CI](https://github.com/weepwood/Notes-Android/actions/workflows/android.yml/badge.svg)](https://github.com/weepwood/Notes-Android/actions/workflows/android.yml)
[![GitHub Release](https://img.shields.io/github/v/release/weepwood/Notes-Android)](https://github.com/weepwood/Notes-Android/releases/latest)

**[下载正式 APK](https://github.com/weepwood/Notes-Android/releases/latest)** · Android 10 (API 29) 及以上

> **v0.4.0 升级提示**　先备份未同步原文，再用正式 APK 覆盖安装。从 v0.3.0 升级时，原语雀账号、草稿与待发队列全部保留，本地数据库仍为 v10。更早版本首次升级至 v10 后无法直接降级。详见[版本日志](CHANGELOG.md)。

## 按任务查找

| 想做什么 | 从这里开始 |
| --- | --- |
| 在手机上离线写作、连接个人私有库 | [GitHub 同步指南](docs/GITHUB_SYNC.md) |
| 两台设备出现不同版本 | [保留两版与恢复历史](docs/GITHUB_SYNC.md#出现不同版本时) |
| 在电脑上构建、安装调试版或排查故障 | [开发与故障定位](docs/DEVELOPMENT.md) |
| 了解原有小记的数据流和设计取舍 | [架构审查](docs/ARCHITECTURE_REVIEW.md) |

这里是应用源码仓库。个人笔记请保存在本机或另建的私有仓库中。重新克隆源码无法恢复手机上尚未同步的草稿。

## 使用 Markdown 与 GitHub

打开「更多选项 → 笔记库与 GitHub」，先新建本机 Markdown 库即可离线试写。设置默认库前，快捷记录仍归原有小记。

- **v0.4.0 用细粒度个人令牌试用 GitHub 同步，网页登录尚未开通。** 请用个人专用私有仓库，添加 README 初始化。令牌仅授权这一个仓库，选择 Contents 读写、Metadata 只读。先用非敏感样例试用。
- 手机可离线保存，联网后按批次同步到默认分支的 `notes/`。电脑和 GitHub 网页可以直接编辑普通 Markdown。遇到冲突可对照、另存或手动合并，恢复历史会追加新的修改。
- 原小记和语雀待发队列不会自动上传到 GitHub。手动复制前核对目标。GitHub 私有库中的正文和 Git 历史可由获权用户和应用读取。

阅读[使用指南与同步边界](docs/GITHUB_SYNC.md)、[授权服务配置](auth-service/README.md)和[验收清单](docs/TEST_PLAN.md)。

## 记下第一条语雀小记

1. 点首页右下角的加号，写完后点「保存小记」。无需先连接语雀，看到「已保存到本地」就可以离开。
2. 暂时没写完，关闭编辑窗口即可。下次点「继续写」接着编辑。桌面长按快捷方式、小组件、快捷设置磁贴和系统文字分享也能进入编辑器。
3. 点右上角的搜索图标，按正文和状态查找。范围包括本机可见小记和最近缓存的语雀内容。搜索不会向语雀发送关键词，也不保存搜索历史。
4. 需要同步时，点「连接语雀」或「更多选项 → 设置」，输入自己的语雀 Personal Token 并验证。首次绑定时若有待发小记，请核对账号和数量后再授权。

## 如何判断语雀小记是否已经上传

| 页面提示 | 下一步 |
| --- | --- |
| 待同步、同步中 | 原文已在本机。连接语雀后由系统安排后台上传，时间受网络和后台限制影响。 |
| 被拒绝、同步已暂停 | 在设置里查看原因。确认问题已解决后，只重试对应类别。历史记录若缺少原因，需要逐条核对。 |
| 待核对 | 语雀可能已经收到请求。打开详情对照原文和时间，确认后只关联已有的远端小记，应用不会自动重发。 |
| 仅本机 | 从备份或手动移除记录恢复的副本不会进入上传队列。 |
| 云端不存在或不可访问 | 在设置的「已移除的本地记录」查看原文。删除、修改语雀内容仍请前往语雀操作。 |

同一份本地库只绑定一个语雀用户 ID。可以更换同账号 Token。旧版身份无法确认时暂停联网，本地记录和加密备份仍可用。不会把旧队列直接转给其他账号。

## 原小记备份与恢复

打开「设置 → 备份与恢复」，预览数量后设置口令，在系统文件选择器里保存。备份包含本地小记、已移除记录的原文、草稿和暂存分享，排除语雀凭据、云端缓存和同步诊断。**请单独保管口令，遗忘后无法找回。**

- 恢复前会显示新增、重复和冲突数量。已有正文和当前草稿保留，同 ID 不同正文另存副本，已隐藏的记录仍然隐藏。
- 导出中断时，文件选择器可能留下空文件。请另选文件名重新导出。若提示无法回读，先用「选择备份文件」打开并核对预览，无需点恢复。确认新备份可用后再处理旧文件。
- 上限为 10,000 条，正文和元数据合计 8 MiB。普通备份写 v1，单条正文超过 1.5 MiB 时会提示使用 v2，恢复这类文件需要支持 v2 的应用。
- 本机 SQLite 正文和草稿没有应用级加密。清除应用数据、卸载或换机前，请先备份并验证能打开文件。系统自动备份与设备迁移已排除应用私有数据。

## 语雀功能与边界

- Kotlin 与原生 Android Views 实现卡片首页、底部编辑器、下拉刷新和分页。支持深色模式。长文按可见段落排版，搜索结果可以定位到首个匹配位置。
- 云端缓存最多保留 200 条，首页也保留最近 200 条已同步的本地副本。搜索可以找出更早的本地记录。分页缺席不能证明远端删除。
- Lake 和 HTML 渲染成原生文字样式，支持标题、列表、引用、代码和网页链接。图片与复杂组件显示占位符，打开链接前需要确认。
- 本地采用 SQLite 和稳定的草稿 ID。WorkManager 只领取待发记录。Personal Token 由 Android Keystore 保护，语雀请求使用固定的 HTTPS 地址。
- 当前支持读取和创建。暂未提供账号切换、完整双向编辑、永久清理或全量云端离线镜像。

## 开发与测试

使用 JDK 17 或 21、Android SDK 35、Build Tools 35.0.0 和项目自带的 Gradle Wrapper。设置 `JAVA_HOME`、`ANDROID_HOME` 后运行下面的命令。安装 SDK 时可使用 `scripts/setup-sdk.sh`，许可证需由本人阅读并决定是否接受。

```sh
# Node.js 22+，服务端测试只使用合成数据
node --test auth-service/*.test.mjs

# 纯 Kotlin 策略与数据模型测试，无需 Android SDK
./scripts/test-core.sh

# 构建与静态检查
./scripts/build-android.sh :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease

# 只在指定的测试模拟器上运行，包含强行停止调试应用的恢复检查
ANDROID_SERIAL=emulator-5554 ./scripts/test-android.sh
```

首次运行需要获取构建依赖。Android 网页登录构建参数见[授权服务说明](auth-service/README.md)。调试版显示为 Notes Test，包名带 `.debug`，与正式版数据隔离。设备测试使用独立的合成数据库、临时密钥和本机 HTTPS 服务，不需要语雀账号。

- [可靠性与恢复规则](docs/RELIABILITY.md)
- [测试计划](docs/TEST_PLAN.md)
- [分页、刷新与恢复验收](docs/PAGINATION_REFRESH_VALIDATION.md)
- [后续优化](docs/OPTIMIZATION_ROADMAP.md)
- [开源参考](docs/REFERENCES.md)
- [版本日志](CHANGELOG.md)

## 发布

main 与 PR 触发 GitHub Actions 构建。与 versionName 一致的 vX.Y.Z 标签触发正式签名发布。升级必须增加 versionCode，并沿用正式签名。发布密钥只存放在仓库之外及 Actions Secrets 中。Release 提供 `Notes.apk` 与 `Notes.apk.sha256`。应用内检查更新只打开官方发布页，由 Android 系统安装器安装。

接口参考 [语雀官方 OpenAPI](https://github.com/yuque/yuque-open-cli/blob/main/spec/yuque-openapi.yaml)。
