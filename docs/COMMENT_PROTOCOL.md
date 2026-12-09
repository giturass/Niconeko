# 发送弹幕协议

发送弹幕的数据层位于 `data/comments/CommentPostRepository.kt`，读取弹幕仍使用 `CommentRepository`。发送需要已经通过官方验证的 `user_session`；访客可以读取允许公开访问的弹幕，不能因此获得发送权限。

## 线程与请求

从 `/api/watch/v3/{videoId}` 或 `/api/watch/v3_guest/{videoId}` 的 `data.comment` 提取：

- `nvComment.server`：实际评论服务，发送前检查 HTTPS、标准端口、无 URL 用户名/密码，且主机为 `nvcomment.nicovideo.jp` 或其子域。
- `threads`：仅选择 `isActive == true`、`isDefaultPostTarget == true`、`forkLabel == "main"` 的普通弹幕线程。不猜测线程编号，不发至 UP 主或简易弹幕分支。
- `is184Forced`：服务要求匿名时强制加入 `184`。当前界面默认使用 `184` 匿名滚动弹幕。

每次发送先获取新凭证，不保存或展示凭证：

```text
GET https://nvapi.nicovideo.jp/v1/comment/keys/post?threadId={threadId}
-> data.postKey

POST {nvComment.server}/v1/threads/{threadId}/comments
Content-Type: application/json; charset=UTF-8
X-Client-Os-Type: others
```

请求体为 `videoId`、用户原文 `body`、`commands`、输入时捕获的 `vposMs` 和 `postKey`。请求使用 `X-Frontend-Id: 6`、`X-Frontend-Version: 0`、官方 Origin/Referer 等请求头。凭据由 `AccountCookieJar` 仅发送至 HTTPS Niconico 域；不跟随重定向。

只有 HTTP 状态及 JSON `meta.status` 同时成功，且 `data.id` 非空、`data.no` 为正数，才确认发送成功并返回带服务端 ID 的弹幕。缺少确认、非法响应或网络中断时显示“未能确认弹幕发送结果”，保留失败状态。不会先显示发送成功或编造评论 ID。

## 输入、取消和限制

本客户端输入上限为 75 个 Unicode 码点，表情代理对计为一个码点；这是客户端的保守输入边界，尚未取得服务端完整长度规范。不截断正文，不翻译正文。服务端仍可根据账号、视频或内容限制拒绝发送，中文提示会员/购买权限、账号或视频禁言、过期凭证、发送频率、重复请求等限制。

发帖使用一次性请求体，并关闭连接失败重试；HTTP 307、503 `Retry-After: 0`、过期 post key 和网络异常都不会自动重发。拿到凭证后重新检查调用取消和账号身份；页面、播放源或账号变化时调用方取消协程，由数据层取消实际 OkHttp 请求并关闭响应。取消已经到达服务端的请求不能撤回弹幕，需刷新后确认，避免重复发送。

临时 HLS CookieJar 仍由原播放会话独立持有，发送弹幕不替换播放会话、不改变暂停或跳转状态。授权 key、post key、Cookie 和原始服务器错误正文不写入日志或用户提示。

## 协议依据与验证

- [niconicojs comments.ts](https://github.com/kongyo2/niconicojs/blob/dd319c20140501039713c9e216343c56170513e3/src/comments.ts)：`getPostKey`、`postComment` 的端点、JSON 字段、`X-Client-Os-Type` 及 `id/no` 成功返回格式。
- [niconicojs watch.ts](https://github.com/kongyo2/niconicojs/blob/dd319c20140501039713c9e216343c56170513e3/src/watch.ts)：v3 watch 的默认发送目标及强制匿名字段。
- 2026-12-09 只读真实接口探测：`sm9` 的 v3_guest `meta.status == 200`，main 线程 `1173108780` 为 active/default 目标，服务器为 `https://public.nvcomment.nicovideo.jp`；同线程的未登录 `keys/post` 返回 `meta.status == 401`、`UNAUTHORIZED`。没有发送任何真实弹幕。
- 新增单元测试覆盖请求字段、真实确认条件、线程选择、Unicode/输入/地址边界、匿名和会员限制、过期凭证、身份变化、取消与禁止重放。构建及测试实际执行结果统一记录于 [VALIDATION.md](VALIDATION.md)。

本轮没有有效个人账号，尚未验证取得真实 post key、成功发帖、服务端刷新回显及真机键盘/暂停/跳转/后台等交互；只读接口成功、模拟协议测试和编译通过分别记录，不作为登录后端到端成功的证明。
