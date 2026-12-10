# 消息通知协议

## 现行官方来源

2026-12-10 从 `https://www.nicovideo.jp/` 的当前脚本读取 CommonHeader loader；官方版本文件 `https://common-header.nimg.jp/version/common_header_version.json` 返回 `bateleur: 3.13.6`。当前 [CommonHeader 脚本](https://common-header.nimg.jp/3.13.6/pc/CommonHeader.min.js) 明确使用 `https://api.oshirasebox.nicovideo.jp` 的下列接口：

| 请求 | 用途与字段 |
| --- | --- |
| `GET /v1/bell` | `data.badge` 为布尔值，仅表示有新消息，不是未读总数 |
| `GET /v1/box?offset=0&importantOnly=false` | `data.notifications` 为通知列表；`data.importantUnreadCount` 只计重要通知 |
| `PUT /v1/notifications/{id}/read?header=pc` | 用户点击消息后的已读确认；官方携带 `X-Request-With` 和 `X-Frontend-Id`，方法为 PUT |

当前官方消息站 `https://inform.nicovideo.jp/oshirase/list` 引用 [index-20261120_112718_9e3a25e.js](https://inform.nicovideo.jp/oshirase/index-20261120_112718_9e3a25e.js)。其列表 reducer 读取 `data.nextUrl`，下一页读取该 URL 的 query，再向同一 `/v1/box` 请求；不根据条目数量自行增加 offset。该站也使用相同消息已读 PUT 接口。

## 生产请求与显示

每次读取或已读操作捕获当前已验证 `user_session`，固定在整个请求中；`X-Frontend-Id: 6`、`X-Request-With: https://www.nicovideo.jp/` 和官方 Origin / Referer 与 CommonHeader 形式保持一致。没有 Cookie 时不发请求，返回中文登录提示。HTTP 401 或明确 `UNAUTHORIZED` 才标记需要重新登录，普通 HTML 403 作为访问限制；不回显响应正文或敏感凭据。

客户端禁止自动重试、重定向和 Cookie 保存；账号更换不能替换已开始请求的 Cookie。取消时取消对应 OkHttp call。响应正文限定 2 MiB，单页限定 100 条，offset 范围 0..100000。返回的 `nextUrl` 必须是相同 HTTPS API origin 的 `/v1/box`，不允许用户信息、fragment 或重复 offset，下一 offset 必须递增；仅提取 offset，不转发任意服务端 URL。列表按真实 id 去重。

通知读取官方 `id`、`title`、`read`、`createdAt`；附加正文来自 `content.title`，图片来自 `content.icon` 或顶层 `icon`，目标来自 `onClick.pc` 或 `onClick.sp`。缺失真实 read 状态的条目不能默认成未读；无法读取整页时显示错误。图片只接受无 URL 凭据的 HTTPS，目标仅接受 HTTPS Niconico 域名，用户点击后由原生路由处理支持的视频和直播。

不把已加载页中的未读数量或 `importantUnreadCount` 当全量消息数；“我的”角标使用真实 bell 布尔值。已读写请求仅在用户操作后发出，服务成功后才更新本机 read 状态。后台同步仅执行读取，不把后台提醒发送行为当成官方消息已读。系统通知点击只导航消息页；本应用已读写仅由消息列表显式点击触发，不根据外部 Activity Intent 中的消息 ID 自动写回。官方 CommonHeader 的打开盒子动作会在它自己的界面缓存中隐藏新到达提示，这不证明所有消息都已读，应用不据此伪造已读。

## 验证边界

2026-12-10 未携带账号 Cookie，只读 GET `/v1/bell` 与 `/v1/box?offset=0&importantOnly=false` 均实测 HTTP 401，JSON `meta.status=401`、`errorCode=UNAUTHORIZED`。官方当前 JS 确认了端点、字段、分页和用户点击后的已读方法；没有向真实账号提交 PUT 写请求，也没有有效账号成功列表或 bell 响应。

MockWebServer/解析测试覆盖固定账号 Cookie、精确查询与 PUT 路径、bool bell、真实重要通知计数、未知 read、去重、nextUrl 同源/递增/边界/循环、拒绝重定向、HTTP 失效与普通访问限制、错误正文隔离和取消。最终执行结果记入 [验证记录](VALIDATION.md)；模拟响应通过不代替真账号读取、已读、Android 系统通知权限或设备后台触达验收。

系统提醒使用应用后台定时读取官方通知后发出本机 Android 通知。没有 Niconico 对本应用的远程推送注册凭据，不将定时同步称为官方实时推送；Android 调度和通知权限会影响实际触达时间。
