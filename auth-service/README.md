# Notes · GitHub 登录授权服务

这是 Android 网页登录的服务端。它用 GitHub App 的客户端密钥换取和续期用户令牌。笔记读写由手机直接访问 GitHub，服务没有笔记 API、账号数据库或令牌仓库。服务在换取和续期过程中能接触凭据，必须由可信维护者运行。

**内测状态**　本地使用合成的授权响应测试。未注册 GitHub App，未部署公网服务。默认 Android 构建不发起网页登录，仍可使用本机 Markdown 库和可选的细粒度令牌。不要向聊天、工单或仓库提交密钥、令牌、回调地址中的参数或验证码。

## 1. 配置 GitHub App

以下使用示例域名 `auth.notes.example.org` 和示例应用短名 `notes-example`。整套环境替换为自己控制的值。先准备 HTTPS 域名和独立的测试签名，正式与测试环境分别注册、分别保管密钥。

1. 注册 **GitHub App**。主页填写项目主页，公开使用前提供隐私说明与支持渠道。只给开发者测试时限定安装范围。面向其他用户时允许其他账号安装。[注册流程](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app) · [分发范围](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/making-a-github-app-public-or-private)
2. 用户授权的回调地址准确填写 `https://auth.notes.example.org/oauth/callback`。安装与登录分开，关闭安装时自动请求用户授权。安装结束后让用户回到手机发起登录。无需 Webhook、设备流、安装令牌或应用私钥。
3. 只申请仓库 **Contents → Read and write**，保留基础 **Metadata → Read-only**。无需组织成员、账号邮箱、工作流或仓库管理权限。用户安装时选择 **Only select repositories**，只勾本人一个已初始化的专用私有仓库。客户端拒绝全库授权。[权限选择](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/choosing-permissions-for-a-github-app)
4. 使用可过期的用户令牌。服务使用 S256 PKCE 和 `scope=offline_access`，要求响应同时带访问令牌、刷新令牌及两种有效期。没有完整凭据时要求重新授权。[用户令牌流程](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app) · [刷新流程](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/refreshing-user-access-tokens)
5. 从应用设置取得 Client ID、Client secret，分别注入服务运行环境。安装地址 `https://github.com/apps/notes-example/installations/new` 中的 `notes-example` 是手机需要的应用短名。

## 2. 启动服务

使用 Node.js 22 或更高版本，无需安装 npm 依赖。生产入口为 `server.mjs`，测试文件不进入镜像。

| 变量 | 值与用途 |
| --- | --- |
| `NOTES_AUTH_ORIGIN` | 必填。示例 `https://auth.notes.example.org`，小写，只有协议和域名，无端口、路径或末尾斜线 |
| `GITHUB_CLIENT_ID` | 必填。GitHub App 的 Client ID |
| `GITHUB_CLIENT_SECRET` | 必填。只通过服务端密钥管理器注入，禁止打包进 APK、镜像层或日志 |
| `NOTES_ANDROID_PACKAGE` | 缺省 `com.weepwood.yuquecapture`。独立内测可改成 `com.weepwood.yuquecapture.debug` |
| `NOTES_ANDROID_SHA256` | 应用签名证书的 SHA-256，大写、冒号分隔。默认绑定本项目原正式签名。测试包或其他签名要显式配置对应指纹 |
| `LISTEN_HOST` | 本机进程默认 `127.0.0.1`。镜像内为 `0.0.0.0`，对宿主仅映射本机端口 |
| `PORT` | 默认 `8787`，上游反代必须与之对应 |

在授权服务目录运行以下命令。测试使用临时随机值，不读取真实凭据。启动服务前在运行环境注入上表前三项。

```sh
node --test ./*.test.mjs
node server.mjs
```

也可以从本目录构建单实例容器。下例要求上述必填变量已由宿主密钥管理器注入。容器内只复制两份运行时源文件。

```sh
docker build -t notes-broker:local .
docker run --name notes-broker --restart unless-stopped -d \
  --read-only --cap-drop ALL --security-opt no-new-privileges \
  -p 127.0.0.1:8787:8787 \
  -e NOTES_AUTH_ORIGIN -e GITHUB_CLIENT_ID -e GITHUB_CLIENT_SECRET \
  -e NOTES_ANDROID_PACKAGE -e NOTES_ANDROID_SHA256 notes-broker:local
curl -fsS http://127.0.0.1:8787/health
```

服务只监听 HTTP。正式环境在前面终止 TLS，开放 443，服务端口只允许反向代理访问。允许服务主动访问 `github.com` 的 HTTPS OAuth 端点。不能用公网 HTTP、内网自签证书或调试放行替代受信任 HTTPS。

- 使用**一个进程、一个副本**。会话保存在内存，滚动替换会取消尚未完成的登录，用户可以重新发起。已有库仍可离线记录。上线多副本前要实现带过期和原子消费的一致会话存储。
- 反代按客户端限流，限制请求体为 8 KiB，禁用请求与响应正文记录、缓存、重试和重放。登录回调查询参数携带一次性授权码。关闭这组路由的访问日志，不让错误日志、监控、APM、CDN 或追踪采集 URL 参数、Cookie、标头、正文和响应。只记录状态码汇总及延迟。尤其不要自动重试 `/v1/exchange` 和 `/v1/refresh`。
- 服务按连接来源每分钟最多接受 120 个登录相关请求。普通反代下这个额度由反代后的所有请求共用。最多保存 2,048 个临时会话。服务忽略客户端传来的转发地址。对外放量前按真实流量复核设定。
- 代理透传路径与查询参数，不改写 `Location` 或 `Set-Cookie`。`/.well-known/assetlinks.json` 必须通过公网 HTTPS 直接返回 JSON。不要对登录接口开跨域访问。API 请求只接受 Android 客户端发送的无 Origin 的 JSON。浏览器仅访问 GET 登录与回调页面。
- 未配置时进程拒绝启动。更新密钥时先切换服务的运行时密钥、重新验证登录和刷新，然后停用旧密钥。密钥不参与 Android 构建。

### Nginx 参考配置

[nginx.conf.example](nginx.conf.example) 可从 Nginx 的 `http` 段引入。先替换域名、证书路径及上游端口，确认域名专用于 HTTPS，再使用 `nginx -t` 检查。样例仅允许本服务使用的路径，关闭代理重试、缓冲、缓存和访问日志。示例限流按 Nginx 看到的客户端地址计算，多层代理下请另行配置可信来源。[反向代理](https://nginx.org/en/docs/http/ngx_http_proxy_module.html) · [请求限流](https://nginx.org/en/docs/http/ngx_http_limit_req_module.html) · [日志](https://nginx.org/en/docs/http/ngx_http_log_module.html)

若已有 Nginx、OpenSSL、Node.js 22+ 及 Python 3，从本目录运行 `python3 test-proxy.py`。脚本在独立临时目录生成测试证书，只绑定本机随机端口，启动真实服务入口与 Nginx 样例。验证 HTTPS、签名描述、跳转、Cookie、异常回调和日志后退出。该脚本不会跟随跳转访问 GitHub，也不修改本机现有 Nginx 配置。

## 3. 绑定手机

以下命令在 **Notes-Android 项目根目录** 运行。Android 仅需两个公开参数，必须同时提供。构建服务和 Android 端时核对使用同一个环境。GitHub Actions 使用仓库 Variables `NOTES_AUTH_HOST`、`NOTES_APP_SLUG` 传入同名配置。

```sh
./scripts/build-android.sh :app:assembleDebug \
  -PnotesAuthHost=auth.notes.example.org -PnotesAppSlug=notes-example
```

用 `apksigner verify --print-certs` 查看**实际安装包**的签名证书 SHA-256，将其转成大写、每两位用冒号分隔。不要使用 APK 文件校验值代替证书指纹。调试包和正式包分配不同的授权域名与证书。端点或应用短名变化后旧登录凭据不能用来请求新服务，需要重新连接。

- GitHub 授权回调是 `/oauth/callback`。Android 的 HTTPS App Link 是 `/android/complete`。两者作用不同，不要填反。
- 用户在回调页点击「返回小记」。若系统只打开了一个新标签页，关闭该标签页，在原登录页查看 8 位一次性验证码，回到发起登录的设备输入。请勿刷新原登录页。链接与验证码共享有效期，任意一种成功后另一种立即失效。[Android App Links](https://developer.android.com/training/app-links/about) · [设备验证方法](https://developer.android.com/training/app-links/verify-android-applinks)
- 手机收到的访问令牌和刷新令牌由 Android Keystore 的分库密钥加密存储。断开连接会停止计划任务并移除本机凭据。要撤销服务器侧授权，还要在 GitHub 的应用设置中撤销授权或卸载应用。

## 4. 验收与故障处理

本地先运行服务测试，再从项目根目录启动专用、无用户数据的模拟器执行 `ANDROID_SERIAL=emulator-5554 ./scripts/test-github-login.sh`。脚本生成临时回环证书，使用测试 APK 把 HTTPS 请求送到本机服务，GitHub 签发响应由测试替身提供。测试覆盖 App Link 票据、验证码、过期、重放和换新。脚本结束时移除本次端口映射、证书与私钥。

公网开通后按下表逐项验证，期间只使用独立私有仓库和合成笔记。

| 检查 | 通过条件 |
| --- | --- |
| 部署 | `/health` 返回 `{"ok":true}`。外网访问 `/.well-known/assetlinks.json` 返回 200，包名、指纹与实装包一致 |
| 安装与授权 | 对全仓库、组织仓库和公开仓库不启用同步。只选择本人一个私有仓库时，核对页给出用户名、库名、分支、范围与下载量，确认前没有远端写入 |
| 两种返回方式 | 用真机系统浏览器分别走已验证链接和验证码。重复、过期、跨会话、用户拒绝均不能建立连接。回调页不出现访问令牌 |
| 会话 | 登录过程最多 10 分钟，回调后最多 2 分钟，错误票据或验证码累计 5 次取消。刷新失败、结果不明或失效时需要重新登录，原文保留 |
| 撤销 | GitHub 侧撤销后不再上传，旧回包不能把内容带到新库。断开连接后保留本机笔记。重新连接原账号、仓库和分支后继续核对 |
| 历史与故障 | 两部手机和电脑交替修改。验证改名、删除冲突、历史恢复、限流、分支规则和不确定提交。检查反代及服务日志不含敏感字段 |

客户端直连 `api.github.com`。登录成功但无法同步时还要检查设备网络、仓库所有者、默认分支、受保护规则和文件格式。服务停机时不会删除笔记。若刷新请求已发送而返回结果不明，重新登录，避免重复使用可能已经失效的凭据。
