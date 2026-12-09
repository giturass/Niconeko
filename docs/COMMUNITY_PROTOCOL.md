# 排行榜与关注动态协议

2026-12-08 核实。没有账号凭据参与本次联网探测。

## 排行榜

读取 Niconico 网页实际使用的 JSON BFF：

`GET https://www.nicovideo.jp/ranking/genre/{featuredKey}?responseType=json&term={term}&page={page}`

综合榜当前 `featuredKey=e9uj2uks`。分类不由客户端猜测：每次读取响应的
`data.response.$getTeibanRankingFeaturedKeys.data.items`，仅使用 `isEnabled=true` 的 `featuredKey` 与官方 `label`。
实际返回 23 个启用榜单分类。它们与搜索 `/v2/genres` 的 16 个 genre 分类不是同一套标识，不能互换。

视频与顺序来自 `data.response.$getTeibanRanking.data.items`，不是 Snapshot 播放量排序。
分页读取 `hasNext` 和 `data.response.page.pagination`；空原始列表、到达总数或 `maxPage` 时停止。
不按客户端过滤后的条目数计算下一页。切换周期或分类会取消旧请求并从第一页重新加载。

使用应用相同的请求头实测：

| term | 服务端 currentTerm | HTTP | 首屏条目数 |
| --- | --- | --- | --- |
| hour | hour | 200 | 97 |
| 24h | 24h | 200 | 96 |
| week | week | 200 | 92 |
| month | month | 200 | 97 |
| total | total | 200 | 97 |

以上响应 `page=1`、`totalCount=1000`。条目数是此次动态结果，不写入生产数据。
请求头 `Accept: application/json` 会让此网页 BFF 返回 HTTP 406；改为 `Accept: */*` 后五种周期均正常。
仓库按端点分别设置 Accept，并为此保留回归测试。

## 关注动态

`GET https://api.feed.nicovideo.jp/v1/activities/followings/video?context=my_timeline&limit=25`

下一页传递原样 URL 编码的 `cursor`。响应读取 `code=ok`、`activities`、`nextCursor`。
仅将 `content.id` 为普通视频 ID 且存在 `content.video` 的动态转换为可打开的原生视频。
作者/头像来自 `actor`，投稿内容来自 `content`，封面来自 `thumbnailUrl`。
动态接口没有播放量、评论量、点赞量；动态 UI 不应把 Video 模型的默认数值当作真实计数显示。

相同应用请求头、无 Cookie 实测 HTTP 401：`code=unauthorized`，明确要求会话。
本次没有有效账号，因此未声称登录动态已经完成真实账号端到端验证。
`401`/`unauthorized` 显示重新登录提示并清空旧私人动态；网络错误和 `403` 不直接判定 Cookie 失效。
登出或切换账号必须调用 `ActivityController.reset()`，页面离开调用 `cancel()`；generation 检查阻止旧账号请求迟到写回。
空响应、空/null/重复游标及跨页循环均终止翻页；失败可重试当前游标。

## 参考与验证边界

协议交叉参考公开客户端源码，并对以上无凭据端点进行真实探测：

- [niconicojs 排行榜实现](https://github.com/kongyo2/niconicojs/blob/dd319c20140501039713c9e216343c56170513e3/src/ranking.ts)
- [niconicojs 关注动态实现](https://github.com/kongyo2/niconicojs/blob/dd319c20140501039713c9e216343c56170513e3/src/feed.ts)
- [niconico.py 动态字段](https://github.com/niconicolibs/niconico.py/blob/main/niconico/objects/nvapi.py)

`CommunityRepositoryTest` 和 `CommunityControllerTest` 覆盖协议结构、真实路径与请求头、分页、终止条件、分类、失效、去重和迟到响应。
自动构建与单测执行结果以 [VALIDATION.md](VALIDATION.md) 为准。接口探测和 JVM 单测不等于真机播放验证。
