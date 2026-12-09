# 账号登录协议与验证范围

记录日期：2026-12-08。

## 登录方式

Niconeko 支持导入用户已有的 Niconico `user_session` Cookie。用户先在 [Niconico 官方登录页](https://account.nicovideo.jp/login?site=niconico) 完成登录，再导入该 Cookie 的值，或者包含它的单行 `Cookie` 请求头。应用仅提取 `user_session`，不保留同一请求头里的其他 Cookie。

这不是邮箱密码登录或 OAuth 登录。当前没有实现自动读取系统浏览器 Cookie、浏览器登录结果自动回传、扫码登录，也没有假设或构造第三方 OAuth 接口。打开官方登录页不会自动完成应用内登录。此方式需要用户能取得自己的 Cookie；不要将它发给他人。

登录验证与播放均使用原生网络请求。Cookie 导入不会将原生播放器替换成 WebView 或网页播放器。

登录与更新 Cookie 共用精简弹窗，仅保留 Session Cookie 输入框、“取消”和“验证并登录”。输入以密码样式显示，验证中禁用输入与重复提交，按钮显示“正在验证…”，失败在输入框下显示真实中文错误；取消会终止当前验证并清空输入，验证成功后自动关闭。登录教程与凭据说明保留在文档，弹窗不提供浏览器入口。

## 真实验证接口

使用只读接口：

```text
GET https://account.nicovideo.jp/api/public/v2/user.json
```

请求带入用户提交的 `user_session`，并使用 `Accept: application/json`、`X-Frontend-Id: 6`、`X-Frontend-Version: 0` 以及 Niconico 的 Origin/Referer。验证请求不跟随重定向，避免将手工设置的 Cookie 转发给其他地址。

实现依据为现有客户端源码中的 [account-public.ts](https://github.com/kongyo2/niconicojs/blob/main/src/account-public.ts) 和 [auth.ts](https://github.com/kongyo2/niconicojs/blob/main/src/auth.ts)。该接口属于网站使用的账号接口，不把它描述成已获官方承诺长期兼容的第三方授权 API。

解析成功响应的下列原始字段；联系人、邮箱、生日等账号资料不进入应用账号模型：

| 原始字段 | 应用用途 |
| --- | --- |
| `data.userId` | 账号编号，要求是正整数形式 |
| `data.nickname` | 昵称，要求非空 |
| `data.icons.urls["150x150"]` | 头像，缺失时尝试 `50x50`，只接受 HTTPS 地址 |
| `data.hasPremiumOrStrongerRights` | 服务端返回的会员标记 |

只有验证成功且本地安全保存成功，导入操作才切换当前账号。不会因为 Cookie 字符串格式正确就显示“登录成功”，也不会通过 Cookie 文本猜测昵称或会员状态。会员标记不代表所有视频均可播放，播放权限仍由视频接口决定。

## 本地凭据与状态处理

- Cookie 使用 Android Keystore 生成的 AES 密钥进行 GCM 认证加密，随机 IV 与密文写入应用私有存储；凭据不写入日志，应用已禁止系统备份。
- 共享账号 CookieJar 仅向 HTTPS `nicovideo.jp` 及其子域提供凭据，不向翻译服务或相似名称的其他域发送。
- 启动时重新读取并验证加密凭据。尚未验证的凭据不会用于其他账号请求；网络失败时保留密文，提供重试，而不是将它误判为失效。
- 已验证账号在普通网络错误、HTTP 5xx 或无法识别的 HTML 403 后保持当前登录状态。HTTP 401 或明确的会话失效错误才清除失效会话。
- 导入另一个账号失败，不覆盖原有的有效账号。账号变化通过不含凭据的 `revision` 通知页面清除旧账号内容。
- 取消验证会使当前操作的版本失效并取消网络请求，清除加载状态，保留原账号；提交凭据前还检查协程是否有效。旧请求不能在后续请求或退出登录后重新激活账号。
- “退出登录”仅删除本应用保存的凭据并取消待处理验证，不调用远程注销接口，不注销用户原来登录的浏览器。
- 播放器使用每次播放独立的临时 CookieJar；HLS 主列表、子列表、分片与密钥共享该临时容器。账号验证容器不替代 HLS 授权 Cookie 容器。

## 实际验证与限制

2026-12-08 对上述真实接口进行请求，未使用任何有效账号凭据：

| 请求条件 | 实际结果 |
| --- | --- |
| 不携带 Cookie | HTTP 400，`BAD_REQUEST`，`session id is required.` |
| 携带明确无效的测试会话 | HTTP 401，`NEED_LOGIN`，`Login is required.` |

这证明了接口存在及其未授权行为，不等同于成功登录实测。成功账号资料解析依据上述公开实现，单元测试使用标注为测试数据的响应验证解析与状态边界。

相关单元测试覆盖：成功验证后保存、重启重新验证、无效导入不替换原账号、网络错误与过期区分、拒绝重定向、Cookie 域与协议限制、本机退出、取消账号切换、AES/GCM 密文恢复、篡改与更换密钥后的拒绝。最新构建与测试执行结果以 [VALIDATION.md](VALIDATION.md) 为准。

本次没有有效账号 Cookie，因此真实账号成功登录、登录后动态、账号权限视频播放尚需使用用户自己的账号验收。Android Keystore 的真机持久化、进程重启恢复与系统生命周期行为也不能用 JVM 加密单元测试替代。
