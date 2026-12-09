# UP 主账号关注协议

2026-12-08。关注关系保存于 Niconico 账号，不建立本机关注列表。

## 用户关注

服务地址：`https://user-follow-api.nicovideo.jp/v1/user/followees/niconico-users/{userId}.json`。

| 操作 | 方法 | 成功响应 |
| --- | --- | --- |
| 查询当前账号是否关注 | GET | `meta.status=200`，`data.following` 为布尔值 |
| 关注 | POST，空请求体 | `meta.status=200`；如果返回 `data.following`，以该值为准 |
| 取消关注 | DELETE | 同上 |

请求包含应用 User-Agent、`X-Frontend-Id: 6`、`X-Frontend-Version: 0`、`X-Request-With: https://www.nicovideo.jp` 以及官方 Origin / Referer。Cookie 使用已经验证的 `user_session`，仅随 HTTPS 请求发往 `nicovideo.jp` 及其子域。单次请求开始时捕获该凭据；不跟随重定向、不自动重试写请求，响应 Cookie 不替换当前账号。POST 和 DELETE 的零字节请求体均标为 `isOneShot=true`，阻止 OkHttp 对 `503 + Retry-After: 0` 等响应自动重送；仅关闭连接失败重试不足以阻止此类重送。

协议交叉参考：MintWatch 固定提交 [`fa69a9e22f8d17e8ac94aa6f25b2ae6dfa92f2b0` 的 userFollow API](https://github.com/castella-cake/mintwatch/blob/fa69a9e22f8d17e8ac94aa6f25b2ae6dfa92f2b0/utils/apis/userFollow.ts)、[响应类型](https://github.com/castella-cake/mintwatch/blob/fa69a9e22f8d17e8ac94aa6f25b2ae6dfa92f2b0/types/UserFollowApiData.ts) 和 [按钮行为](https://github.com/castella-cake/mintwatch/blob/fa69a9e22f8d17e8ac94aa6f25b2ae6dfa92f2b0/components/PMWatch/modules/Info/UserFollowButton.tsx)。独立实现 Kotlin 网络与状态层，没有复制对方界面源码。

## 状态与取消

- 未登录显示登录入口，不将游客信息中的 `isFollowing=false` 作为账号关系。
- GET 缺失布尔字段、JSON 格式错误、HTTP 或业务状态失败均保留未知状态，不显示“未关注”。
- 操作完成前保留上一确认状态并禁用重复点击。服务确认成功后才更新按钮；401 提示重新登录，403、404、409、429 等显示相应错误。
- 网络中断、写请求失败或取消可能发生在服务端已完成写入之后，因此状态改为未知，先刷新状态再允许继续操作，不自动重送。
- 离开详情、切换视频或切换账号会取消当前请求并递增代次，迟到响应不能更新新的账号或 UP 主状态。关注操作成功或结果不确定时让动态缓存失效，下次进入动态重新读取服务端数据。
- 用户与频道有不同身份类型。此版用户关注已接入，频道显示“暂未接入频道关注。”；不把频道编号发往用户关注接口。频道关注协议仍待接入，这属于应用功能范围，不代表 Niconico 不允许关注频道，也不代表已订阅付费频道。

## 本轮验证范围

- 真实只读请求：无 Cookie，GET 用户 `4` 的上述关注地址，实际返回 HTTP 401，`meta.errorCode=UNAUTHORIZED`。这验证登录限制和地址可达，不代表有效账号关注状态读取成功。
- 本轮没有导入有效账号、没有执行真实 POST / DELETE，没有声称真实账号关注或取消关注已通过端到端验证。
- 自动测试使用 MockWebServer 校验路径、GET / POST / DELETE、请求头、显式成功、缺失/错误布尔值、权限错误、重定向与禁止重试。Controller 单测覆盖快速重复点击、超时后重新查询、切换账号/UP 主/退出登录、请求取消和迟到响应隔离。运行结果由本轮 `docs/VALIDATION.md` 记录。
- 真机仍需验证登录后关注与取消、重启后的服务端状态、动态更新，以及后台/小窗/画中画与账号切换交叉操作。
