# 视频推荐接口

2026-12-10 对照当前官方推荐页 BFF 与页面脚本接入，登录后原生首页读取官方推荐；游客首页继续使用 Snapshot 搜索。推荐的排序和选择来自服务端，不把普通分区筛选误当个性化推荐参数。

请求：

```text
GET https://www.nicovideo.jp/recommendations?responseType=json
Accept: */*
Cookie: user_session=<当前已验证会话>
X-Frontend-Id: 6
X-Frontend-Version: 0
```

响应的 `data.response.$getRecommend.data.items` 是完整推荐批次，视频项 `contentType=video`，标准视频字段位于 `content` 中。只使用真实标题、简介、计数、时长、发布时间和投稿者，不把推荐理由当作视频标签。忽略其他内容类型、服务端已屏蔽的项及要求敏感遮罩的项；计数缺失时不展示伪计数。

当前[官方推荐页脚本](https://resource.video.nimg.jp/web/scripts/nvpc_next/assets/_web.recommendations._index-main-Cz1aBoVS.js)先展示 25 个视频，点击更多只是增加内存中的展示数量。应用采用相同的 25 条分批显示，不添加未经证实的 offset、cursor 或下一页接口。单个批次最多接受 1000 个原始项，超出范围显示错误。刷新重新请求；离开页面取消请求；切换或退出账号清空批次，并拒绝旧请求结果。

控制器在启动协程之前冻结会话，再将该值交给仓库，避免排队任务随账号变化取得另一份凭据。状态在同一 Flow 的单个值中同时携带所属账号 revision 和视频列表，下游可拒绝延迟到达的旧账号状态。请求使用无 CookieJar 的客户端并禁止重定向。HTTP 401、登录跳转以及 HTTP 200 中 `data.googleTagManager.user.login_status=not_login` 均显示登录错误，不把游客推荐视作登录推荐。

本轮无 Cookie 的公开探测：`Accept: application/json` 返回 HTTP 406 / HTML；切换 `Accept: */*` 后返回 HTTP 200 / JSON，`meta.status=200`，真实推荐批次 95 个项，与官方脚本中的 schema 一致。这只证明公开读取入口及响应结构；没有有效账号，不代表已验收个性化推荐或真机首页。

单测覆盖请求参数、选定账号 Cookie、拒绝 CookieJar 中其他账号、失效 Cookie 的游客返回、登录跳转、非 JSON/权限错误、真实字段和缺失计数、非视频/屏蔽项、重复项、批次数量边界、内存分批展示、取消后恢复以及账号切换时的迟到响应。构建与单测最终执行结果见 [验证记录](VALIDATION.md)。
