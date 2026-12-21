# UP 主资料

2026-12-08 的只读协议检查，未使用账号 Cookie。

## 身份与来源

- Snapshot 不返回昵称，只返回 `userId` / `channelId`。`Video.creator` 保存有类型的稳定身份，名字为空时由可见卡片或详情按需请求；不再把 `UP主 #编号` 当成名字。
- 排行榜 BFF 的 `owner` 实际返回 `ownerType` / `type`、`id`、`name`、`iconUrl`。普通用户 ID 为数字，频道 ID 形如 `ch2650268`。应用将频道 ID 规范为纯数字，并以类型和 ID 共同作键，避免用户与频道编号碰撞。
- 动态的 `actor` 表示动态发起者，有有效 `id/type` 时点击其头像或名字进入对应个人主页。动态视频仍从 watch 元数据解析真实投稿者，两个身份独立。
- 普通用户：`GET https://nvapi.nicovideo.jp/v1/users/{id}`，读取 `data.user.id`、`nickname`、`icons.large` / `small`。不在公共资料缓存里保留 `relationships`，关注状态必须由当前账号另行读取。
- 缺少身份的旧收藏/历史和缺名字的频道：`GET https://www.nicovideo.jp/api/watch/v3_guest/{videoId}?actionTrackId=...`，仅读取 `data.owner` / `data.channel`，不请求 HLS 授权、不保存返回中的授权字段。
- watch 请求采用 `Accept: */*`；用户资料采用 `Accept: application/json`。均带应用 User-Agent、官方网页前端标识和 Origin/Referer。

部分地区受限 watch 响应为 HTTP 400、`meta.errorCode = FORBIDDEN`，公开资料仍位于 `data.data.channel`。此分支仅允许读取服务已返回的频道名字/头像，原生播放器仍独立处理实际地区、会员和购买限制。

## 本轮真实 HTTP 结果

| 请求 | 结果 |
| --- | --- |
| `/v1/users/4` | HTTP 200，用户 ID 4、昵称「中の」、头像地址 |
| 排行榜 BFF `e9uj2uks?responseType=json&term=24h&page=1` | HTTP 200，用户及频道 owner 均含真实名字与稳定 ID |
| `v3_guest/sm9`（含 actionTrackId） | HTTP 200，owner.id = 4、nickname = 中の |
| `v3_guest/so47113504` | HTTP 400 / FORBIDDEN / DOMESTIC_VIDEO，嵌套 channel.id = ch2650268，含真实频道名和 thumbnail |
| `v3_guest/so47117207` | HTTP 400 / FORBIDDEN / DOMESTIC_VIDEO，嵌套 channel.id = ch2650267，含真实频道名 |

以上由 Python HTTPS 探针请求真实服务得到；不等同于最终 APK 上的联网和显示验收。没有写入账号关注、没有保留完整 watch 响应或授权字段。探测到的替代频道 API 404 / DNS 失败，不用于生产实现。

随后使用本轮 Gradle 编译的生产 `classes.jar`，在 JVM 中直接实例化默认 `CreatorRepository()`，保留与 APK 相同的 OkHttp 客户端、请求头和解析逻辑，三个公开网络用例全部成功：

- 带用户身份的 `sm9`：`User:4`、昵称「中の」、头像非空，单次约 3737 ms。
- 缺少身份的旧格式 `sm9`：通过 watch 解析到同一个真实 UP 主，头像非空，单次约 2878 ms。
- 带频道身份的 `so47113504`：`Channel:2650268`、真实完整频道名、头像非空，单次约 551 ms。

这些耗时只记录当次网络结果，不作性能保证。探针代码保存在仓库外 仓库外的 `CreatorLiveProbe.java`，仅输出公开视频 ID、UP 主身份/名字及头像是否存在。没有使用或修改账号，也没有输出 watch 授权字段；仍不等同 Android 真机界面验收。

## 缓存与失败

`CreatorRepository` 单并发，后续相同身份请求在获得互斥锁后复用缓存。缓存最多 256 项，成功资料有效 15 分钟；没有公开投稿者时短暂缓存空结果。页面离开时协程取消传播到 OkHttp；取消后的回调不发布结果，错误不记为成功资料。返回的 ID 必须与请求的已知身份相同，不能把别人的名字误配到关注按钮。

新增协议测试覆盖 Snapshot 身份、排行榜用户/频道区分、老数据兼容、真实用户资料响应、受限频道响应、缺失/错配/异常数据、HTTP 错误、缓存过期与容量、重复请求合并、取消后释放请求槽位。具体执行结果由本轮 [验证记录](VALIDATION.md) 记录。

## 原生个人主页与投稿

2026-12-08：详情 UP 主头像/名字及有有效身份的动态作者入口打开 Compose 个人主页。用户资料读取 `/v1/users/{id}` 的真实简介与可选 `followerCount`，投稿使用 `GET https://nvapi.nicovideo.jp/v3/users/{id}/videos?sortKey=registeredAt&sortOrder=desc&pageSize=24&page=1`。按 `data.totalCount` 分页，解析 `data.items[].essential`，校验 `owner.id` 和用户类型后才作为该用户投稿显示。缺失、不可用或错配条目会跳过，空页仍有下一页时允许继续加载。

资料与投稿独立加载，资料失败仍可查看已成功获取的投稿。刷新、离开页面或重试取消旧请求，独立请求序号阻止迟到资料/投稿覆盖新结果；分页失败重试原页，合并时去重，重复旧页停止继续加载。用户与频道共用原生主页及投稿列表。

使用本轮 Gradle 编译的生产 `CreatorProfileRepository` 默认客户端，在 JVM 中对用户 `4` 实际执行资料与投稿请求成功。资料返回昵称「中の」、头像、简介和 11,212 粉丝，投稿解析出 19 条，服务总数 19，全部 owner 身份匹配、ID 无重复、下一页为空。探针位于仓库外 仓库外的公开主页验证目录，编译和运行退出码均为 0。这是公开接口与生产解析验证，Android 页面点击和账号关注操作仍待设备验收。

### 频道投稿（2026-12-21）

频道资料读取 `https://ch.nicovideo.jp/ch{id}`，投稿读取 `https://ch.nicovideo.jp/ch{id}/video?sort=f&order=d&page={page}`。服务可能跳转至频道别名路径；解析页面中的频道身份并与请求 ID 核对，不将其他频道的列表作为该频道投稿。

官网对含 `Android` 的 User-Agent 返回精简移动布局，其投稿标题可能截断且缺少时长。频道请求保留应用名称和版本，去掉平台后缀以读取完整桌面列表；普通用户接口的请求头保持原值。资料解析真实频道名称、头像和简介，投稿解析官方 watch 链接、标题、缩略图、时长、投稿时间和已有计数，未提供的点赞数保持未知。

官网固定每页 20 个条目，仓库按原始行位置换算应用的分页大小，跳过不可用条目并去重；缺失结构或正数总数对应的空列表报错，真实零总数和越过末页返回空结果。频道复用用户主页的独立加载、刷新、重试和请求取消；刷新失败保留已显示列表，重试重新刷新，不调用已清空的下一页。

本次执行结果见 [验证记录](VALIDATION.md)。
