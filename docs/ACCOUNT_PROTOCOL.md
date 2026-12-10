# 官方页面登录与账号会话

## 当前流程

点击首页头像或“我的”的账号入口，可选择已保存账号或添加账号。添加账号打开独立的登录 Activity，直接加载：

```text
https://account.nicovideo.jp/login?site=niconico
```

邮箱、密码、人机验证与账号二次验证均由真实官方页面处理。应用不构造登录 HTML、不注入 JavaScript、不读取账号表单，也不调用自建密码 / 验证码协议。原生外壳只保留“登录”、关闭、必要加载与中文错误 / 重试，不增加教程或迁移说明。

2026-12-10 公开只读请求确认官方入口 HTTP 303 到同域 `/spa/login/index.html?redirect_uri=https://www.nicovideo.jp/`，SPA 与官方网站首页 HTTP 200。主页面导航只允许 HTTPS / 443 / 无 URL 用户信息的 `account.nicovideo.jp`、`www.nicovideo.jp` 和 `api.id.nicovideo.jp`。官网的邮箱密码与重置密码路径可以继续；外部社交 OAuth 未接入。

官方页面自行管理其 CSP、脚本、Cloudflare 和 CDN 资源，子资源正常加载 HTTPS 与内部 about / blob / data 文档；应用禁止文件 / content 访问、明文网络和任意外部主页面导航，不再用自建验证码域白名单干预官网。使用系统默认 WebView User-Agent、Cookie 与 DOM 存储，第三方 Cookie 在此登录 WebView 开启。证书错误始终取消连接，不进行 TLS 绕过。播放器继续使用独立的 Media3 原生实现。

## 会话自动交接与验证

每次登录先等待 CookieManager 异步清空本应用登录 WebView 的旧 Cookie，确认清空成功后才加载官网，避免切换账号时误认旧会话。页面返回可信官方地址并实际产生适用于 `https://www.nicovideo.jp/` 的唯一 `user_session` 后，应用仅提取该原始值；其他 Cookie 不传给账号模型。

交接使用只存在于内存的一次性槽，绑定不含凭据的 attemptId。旧页面、重复回调或取消不能读写后续尝试。Activity 结果只包含编号，不包含 Cookie、密码、验证令牌或网页 URL；凭据不进入 Intent、Bundle、saved instance state 或日志。根页面从启动到收到对应结果期间禁止重复打开登录 Activity。

取得会话后调用现有只读官方接口：

```text
GET https://account.nicovideo.jp/api/public/v2/user.json
```

请求使用固定 `user_session`、`Accept: application/json`、`X-Frontend-Id: 6`、`X-Frontend-Version: 0` 和官方 Origin / Referer；不跟随重定向，不允许响应 Cookie 更换当前已验证身份。模型只包含正整数 `userId`、非空昵称、HTTPS 头像及 `hasPremiumOrStrongerRights`。只有资料验证成功且安全持久化成功，才切换当前账号并更新 `revision`。页面上有 Cookie 不等同于应用验证成功，会员标记也不代替具体视频权限。

## 生命周期与清理

- 使用正常 Activity Context 创建 WebView，窗口设置 FLAG_SECURE，禁止 WebView 保存 / 恢复状态，Console 内容不写入应用日志。
- 用户去邮箱或验证器时只暂停 WebView，保留内存中的官方验证页面；返回后恢复。横竖屏与屏幕尺寸变化由同一 Activity 处理。
- 成功或取消时先停止并销毁网页，再异步清空登录 Cookie，清理完成后才返回。清理失败取消候选会话并提供重试；旧尝试不能清除新尝试的数据。突然进程结束时，下一次登录仍先清旧网页 Cookie。
- 登录、资料验证、会话恢复中的取消和退出均使旧操作版本失效。迟到结果不激活账号；登录另一账号失败保留当前有效账号。
- 启动应用的游客流程不需要初始化 WebView。网页版 Cookie 容器不供播放器使用；播放仍使用独立临时 CookieJar，HLS 主列表、子列表、分片与密钥共享它。

## 本机凭据

旧手工 Cookie 导入入口及请求头输入彻底删除，旧 `niconeko_account/encrypted_session` 直接丢弃，不迁移。新字段 `email_password_session` 保存版本 3 AES/GCM 密文，账号 UID、昵称、头像、会话与当前选择在同一密文中原子保存；UI 的 `savedAccounts` 只包含元信息。沿用官方登录版本 2 的 Keystore key，并使用独立版本 3 AAD；已有版本 2 官方会话重新验证成功后升级，旧导入版本 1 仍丢弃。

启动时重新验证当前选择，未验证的凭据不供其他账号请求使用。按 UID 去重更新会话，多次登录同一账号更新该账号凭据。选择已保存账号先以其固定 Cookie 验证官方资料，返回 UID 必须与保存项一致；验证和持久化成功后才切换当前身份并更新 `revision`，通知推荐、动态、收藏、历史、关注与统计丢弃旧账号状态。验证失败、取消和写盘失败保持当前账号；关闭正在切换的账号面板取消验证。

普通网络 / 服务错误保留有效登录与密文；启动恢复或刷新中明确当前会话失效、返回身份错配时只移除当前保存项，保留其他账号。退出只删除当前账号会话，剩余账号可在游客状态直接选择；写盘失败保留当前身份并显示错误，不调用远程注销或注销系统浏览器。

## 验证范围

公开入口、SPA 与首页的只读 HTTP 行为已确认，没有有效账号成功登录或 Cookie 属性的实测。自动测试覆盖导航范围、Cookie 唯一提取、一次性交接、取消 / 迟到隔离、账号验证、旧账号保护和加密存储。构建与静态检查结果见 [验证记录](VALIDATION.md)。

本轮没有有效账号，尚未验收最终 APK 的官网页面加载、人机验证、邮箱 / 验证器流程、账号成功登录与登录后播放。之前独立 app_process 受正常 Activity / Settings provider 限制，不能用其失败认定应用 WebView 不可用；本次已改用正常 Activity，但仍需要设备中的最终 APK 验收。

## 粉丝与已关注数量

使用真实公开资料接口 `GET https://nvapi.nicovideo.jp/v1/users/{userId}`。校验 `data.user.id` 与当前已验证账号一致，粉丝数读取 `data.user.followerCount`，已关注数读取 `data.user.followeeCount`。只接受非负整数；缺失或无效值保持未知，不显示为零。请求不带账号 Cookie、不跟随重定向，取消时关闭请求。

数量请求独立于登录验证；加载失败不使账号失效、不阻断登录与播放。账号切换后必须丢弃旧账号数量响应。这两个字段是官方返回的统计，不构造关注关系或粉丝列表。

2026-12-10 无凭据实测公开账号 `1`：接口 HTTP 200，响应含 `followerCount: 1571`、`followeeCount: 0`；公开账号 `4` 同样 HTTP 200，返回 `followerCount: 11213`、`followeeCount: 90`，确认字段名称以及零/非零两种关注数。此为公开账号数量接口成功，不能等同于真实登录、多账号切换或最终 APK 界面验收。新增单测覆盖真实字段/零值、缺失/非法计数、账号错配、异常响应、Cookie 隔离、拒绝重定向与取消；执行结果由最终构建记录确认。
