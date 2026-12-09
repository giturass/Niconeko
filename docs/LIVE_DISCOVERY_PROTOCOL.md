# 原生直播发现与搜索

2026-12-10。直播发现和检索直接读取 Niconico 官方接口；登录后使用经过验证的账号 Cookie，游客请求不携带 Cookie。点击节目交给原生直播播放器另行协商观看权限与播放地址。

## 游客与账号推荐

`GET https://live.nicovideo.jp/front/api/v2/recommend-contents?recipe=live_top_guest&v=2&site=nicolive&content_meta=true&frontend_id=9`

登录后使用相同 v2 路径，参数改为 `recipe=live_top&v=1`，其余参数相同。官方首页脚本通过真实 `user.state.id` 选择这两个分支，并以 `withCredential: true` 请求。

请求带应用 User-Agent、JSON Accept、`X-Frontend-Id: 9`、`X-Frontend-Version: 0` 与官方 live Origin / Referer。每次请求在发起前固定已验证的 `user_session`，账号 Cookie 只通过这一显式请求头传入；底层仍使用 `CookieJar.NO_COOKIES`，共享客户端原有 CookieJar 和服务端 Set-Cookie 均不能替换身份。游客不带 Cookie。禁止跟随重定向，账号请求被拒绝时显示实际错误，不回退游客推荐冒充账号结果。

成功响应 `meta.status=200`，`data.values` 每项含 `content_type` 与 `content_meta`。仅读取 `content_type=live` 且有效 `lv` 编号 / 标题的节目：`content_id/title/description/live_status/start_time`；优先采用 `thumbnail_listing_large/middle`；主播 `user_nickname/user_icon_150x150`，缺失时用真实 `community_text/community_icon`；`view_counter/comment_counter` 为可空的真实计数；`member_only/is_product_stream` 保留账号 / 购买限制标志。

该接口返回一批推荐，未提供 page / cursor，因此不伪造推荐分页或全站总数。应用的 `LivePage.totalCount` 在推荐模式只表示当前去重后推荐批次的数量。

协议来源为本轮实际读取的官方首页 JS：[`pc-top.fd4e3c2a59.js`](https://nicolive.cdn.nimg.jp/relive/top/scripts/pc-top.fd4e3c2a59.js) 的 `createRequestRecommendParams/fetchRecommend`，以及此前读取的 [`nico.3d7d9f3677.js`](https://nicolive.cdn.nimg.jp/relive/top/scripts/nico.3d7d9f3677.js) 的 `/front/api/{version}/recommend-contents` GET 实现。没有复制网页界面、执行远端 JS 或让网页播放器承载视频。

## 正在直播的真实关键词检索

`GET https://api.live2.nicovideo.jp/api/v1/search/program/list?keyword={原始关键词}&status=onAir&page={从1开始}&sort=recentDesc`

- `status` 值大小写敏感，必须 `onAir`；`onair` 被服务实际拒绝。空关键词也实际返回 400，因此空输入进入上面的真实推荐接口，不用固定关键词冒充全站发现。
- 自由输入仅去除前后空格，不自动译成日文或替换中文词。检索可以没有结果，界面按实际结果显示。
- 登录搜索使用同一固定账号 Cookie；游客搜索不携带 Cookie。
- 成功响应有 `meta.status=200`、`meta.errorCode="OK"` 和真实 `meta.totalCount`；这里 `OK` 是成功枚举，其余非空错误代码仍判为失败。
- `data` 为数组，节目 `programId`、`program.title/schedule.status/beginTime`，真实计数 `statistics.viewers/comments`，主播 `programProvider.name/icons`；官方频道可用 `socialGroup.name/thumbnailSmall`。缩略图支持当前 `thumbnail.listing` 与历史 `huge/screenshot/large/small`。搜索未给出的简介保留空值，不编造文字。
- 实测每页 50 项，用服务端原始总数与当前页号判断下一页；过滤 / 去重后的卡片数量不用于判断下一页。超过 100 页给出明确范围错误；空页但总数仍声称有内容、重复页或非连续下一页提示刷新，不无限翻页。

交叉参考 NiconicoToolkit 固定提交 [`af92b1864b3c385bc4b0cf211181eaede0441cca`](https://github.com/tor4kichi/NiconicoToolkit/tree/af92b1864b3c385bc4b0cf211181eaede0441cca) 的 `NiconicoUrls.LiveApiV1Url`、`Search/Live/LiveSearchSubClient.cs`、`LiveSearchResponse.cs`、`Sort.cs`。

## 状态与边界

`LiveProgram` 将正在直播状态统一为 `ON_AIR`，保留预约 / 已结束 / 未知服务状态；列表结果可能在点击前结束，实际播放权限仍以播放器协商结果为准。未知播放量 / 评论量为 null，不展示伪造的 0。标题、简介与主播名来自接口，初始链接直达仅持有编号，后续真实 watch 元数据补全。

直播主播使用独立的真实 `Creator` 身份：推荐中的用户 `user_id` / `user_nickname`、频道 `channel_id`，搜索中的用户 `programProvider.programProviderId`、频道 `socialGroup.socialGroupId` 的 `ch` 编号。社区编号不能当用户编号，仅有显示名或图标时不生成可关注身份。`LiveProgram.toPlaybackItem()` 将身份传至共享播放详情；直接输入 `lv` 编号时由真实 watch 元数据补齐，详情复用原生 UP 主资料与账号关注功能。用户可关注 / 取消关注，频道沿用资料入口及“暂未接入频道关注”的明确提示。

`parseLiveProgramId` 接受正整数 `lv` 编号，以及精确 `live.nicovideo.jp` / `sp.live.nicovideo.jp` 的 `/watch/lv...` 链接；拒绝其他域、带用户信息、非默认端口、额外路径、编码混淆、查询参数里夹带的编号与非法 / 溢出编号。历史 HTTP 链接只提取编号，应用真正请求仍使用官方 HTTPS 地址。

直播页仅保留顶部搜索框，使用键盘搜索键提交。合法编号或官方链接通过该解析器直达原生播放器，其余输入作为关键词查询；清空后提交按登录状态读取对应推荐。搜索框下不再提供“推荐直播”和“编号 / 链接”按钮，也不再展开第二个输入框。直播搜索框移除右侧箭头，视频搜索页保留原有提交按钮。

每页请求可取消，返回 / 新搜索 / 账号变更递增代次，迟到响应不能覆盖当前结果。账号切换或退出立即清空旧节目与分页；当前直播页自动重新请求，离开页面后等待下次进入。搜索词保留原始用户输入，不带入旧账号结果。快速重复加载更多只发一页；下一页失败保留已确认节目与待重试页号。无账号、403 地区 / 权限、429、网络失败与损坏 JSON 都显示中文错误，不退回伪节目。单次 JSON 响应读取有 2 MiB 上限；不记录账号凭据或播放签名地址。

## 本轮验证

2026-12-10 实际无 Cookie 只读复核：最新 `pc-top.fd4e3c2a59.js` 中登录分支为 `live_top/v=1`、游客分支为 `live_top_guest/v=2`，两者均使用 v2 路径。游客请求 HTTP 200 / `meta.status=200`，50 个条目；登录配方未带 Cookie 请求 HTTP 403 / `FORBIDDEN`。这些结果核实参数和权限分支，未使用有效账号，不代表已验收真实登录后的个性化结果。

2026-12-09 实际无 Cookie 只读验证：

- 游客推荐上述 v2 地址 HTTP 200，`meta.status=200`，50 个真实推荐条目，节目状态例如 `onair`，可读取真实简介、主播与计数。
- `音楽` 搜索 `status=onAir&page=1` HTTP 200，`errorCode=OK`，当时 `totalCount=22`。节目示例包含官方 `lv351840348`、用户直播 `lv351972274/lv351975494/lv351975587`；直播状态随时间变化。
- `ゲーム` 搜索第 1、2、3 页均 HTTP 200，当时 `totalCount=156`，每页 50 条且首尾节目编号不同。随后应用使用明确 `recentDesc` 排序，不声称推荐和搜索永远保持这些数量。
- 生产参数 `sort=recentDesc` 再次只读验证：`音楽` / `ゲーム` 均 HTTP 200，当时分别为 20 / 155 条，第 1 页为 20 / 50 项。
- 空关键词 / 小写 `onair` 被真实服务分别以 `INVALID_PARAMETER` 拒绝。早期尝试 `/front/api/v1/search/program/list` 返回 404，未把该地址作为生产回退。
- 本轮主播身份只读核验：游客推荐 HTTP 200，当次 50 条；`音楽` 搜索 HTTP 200，当次 18 条。推荐用户使用 `provider_type=community` 与 `user_id`，频道使用 `provider_type=channel` 与 `channel_id`；搜索用户使用 `programProvider.programProviderId`，频道使用 `socialGroup.socialGroupId=ch...`。数量与节目状态随时间变化，这些成功只验证公开字段，不代表账号关注或最终 APK 交互已验收。

自动测试覆盖游客 / 登录推荐参数、指定账号 Cookie 与共享 CookieJar 隔离、登录搜索、拒绝后不回退游客、无效凭据、重定向不泄露 Cookie、自由关键词、当前 / 历史资料字段、真实与缺失计数、会员标志、50 项分页、空结果、错误码 `OK`、损坏 / 超限响应、物理请求取消，以及 controller 的请求身份固定、切换账号迟到隔离、退出清缓存、分页失败重试与重复页。统一构建记录由 [VALIDATION.md](VALIDATION.md) 更新。发现 / 搜索接口成功不等于已通过真机播放或直播弹幕验收；播放 WebSocket / HLS 验证见独立直播播放协议。
