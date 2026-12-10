# Niconico 直播原生播放

直播播放协议位于 `data/player/LivePlaybackRepository.kt`。访问 watch 页面只用于 HTTP 提取节目 JSON 和观看授权；播放使用 Media3 HLS，不使用 WebView、网页播放器或浏览器代播。

## 元数据与观看席位

请求 `https://live.nicovideo.jp/watch/{lvId}`，读取 `script#embedded-data` 的 `data-props` HTML 属性并解码为 JSON。保留实际节目 `nicoliveProgramId`、标题、简介、主播名字、缩略图及状态；节目 ID 必须与请求相同。`ON_AIR` 才尝试实时播放，`BEFORE_RELEASE` / `RELEASED` 提示尚未开播，`ENDED` 提示直播结束；首版不自动改为时光机回放。

真实用户主播来自 `program.supplier` 的 `supplierType=user`、`programProviderId/name/icons`；频道来自根对象 `socialGroup.type=channel`、`id=ch...`、`name/thumbnailImageUrl`。不把 `co` 社区编号或公司显示名当用户身份。`LivePlaybackSource.creator` 经共享 `PlaybackSource` 与 NativePlayer 元数据回调更新详情和关注选择，既支持推荐 / 搜索入口，也支持仅有编号的直达入口；身份更新不改变播放器 key、观看席位或临时 CookieJar。点击主播头像 / 名称使用现有原生个人主页路由，直播保留小窗，返回展开；账号关注、取消与错误处理复用真实用户关注接口，频道关注仍明确提示未接入。

尊重 `userProgramWatch.canWatch`、旧版 `rejectedReasons`、地区限制和服务端实际拒绝结果。需要登录、会员、频道资格或观看票时显示中文限制，不把游客观看描述为对所有直播开放。登录 Cookie 仅用于官方 HTTPS 域；没有会话时按游客协议请求，不伪造登录。

使用 `site.relive.webSocketUrl` 的 WSS 地址，按 `site.frontendId` 填入 `frontend_id` 查询参数。仅接受官方 Niconico 主机、标准 TLS 端口且无 URL 用户名/密码。连接带官方直播 Origin/Referer 及 `msg.nicovideo.jp#json` 子协议。发送：

```json
{
  "type": "startWatching",
  "data": {
    "reconnect": false,
    "stream": {
      "quality": "abr",
      "protocol": "hls",
      "latency": "high",
      "chasePlay": false,
      "accessRightMethod": "single_cookie"
    },
    "room": { "protocol": "webSocket", "commentable": false }
  }
}
```

`stream.data.uri` 是实际 HLS 播放源。读取主列表成功并验证 `#EXTM3U` 后才完成授权，画质首先从主列表 `RESOLUTION` 提取；媒体子列表没有分辨率时才参考服务端实际 `availableQualities`。

后续 `stream` 消息更新临时 Cookie 和真实媒体 URI，相同 URI 不重新加载；变化时播放服务使用当前席位客户端创建新 HLS 媒体源，保持暂停意图。

直播连接在返回 HLS 后仍持有：收到 `seat.keepIntervalSec` 立即发送 `keepSeat`，此后按服务端间隔保活；收到 JSON `ping` 回复 `pong` 并更新席位。间隔必须在 1–3600 秒内，防止非法参数形成请求循环。

## Cookie、终止与释放

节目 HTTP、WSS 握手、HLS 主列表/子列表/分片/密钥使用同一临时 CookieJar。`stream.data.cookies` 的域、路径、有效期及 HTTPS 作用范围必须有效，且匹配实际 HLS 主机；拒绝跨域凭据。RFC 1123 `expires` 日期按真实字段处理。直播授权不能替换导入的 `user_session`，临时凭据不持久化。

`disconnect`、播放权限错误、连接关闭或保活失败写入 `StateFlow` 的中文错误；`END_PROGRAM` 同时标记 `ended`，由播放服务停止实时播放。服务端 `reconnect` 与可恢复网络错误触发有界自动重连，重新取得真实席位与媒体源；退避 1 / 2 / 4 秒、最多三次，只有持续真实播放三分钟后重置预算。保留同一播放器与当前暂停意图，关闭、切节目或切账号取消旧任务；权限、已结束、证书和解码错误停止重试。评论房间缺失或禁言不会阻断 HLS。

关闭或请求取消时立即封闭会话、取消 WebSocket/席位协程、清空临时 Cookie，并在 IO 调度器关闭网络连接池。节目结束先于 HLS 返回时，迟到的 `stream` 或主列表响应不能把终止状态改回成功。签名 WSS/HLS URL、Cookie、授权字段和原始服务端错误正文不写日志或用户提示。

## 0.3.9 观看握手修复

0.3.8 的独立 Python 探针没有覆盖生产 OkHttp 的 TLS / ALPN 配置。用户反馈后，实际运行生产编译类复现观看握手 HTTP 502；在多个当前公开直播上，声明 ALPN `http/1.1` 会返回 502，保留 SNI / 证书验证而不声明 ALPN 则完成 101 和 HLS 授权。不是通过猜测新接口或去掉错误提示修复。

新增 `LiveWatchingClient.kt`，仅观看 WSS 使用独立 TLS 配置和连接池：关闭 OkHttp 自动 ALPN 设置，显式保留 SNI，继续使用原信任管理器、主机名验证器和证书 pin 配置；HTTP 元数据与 HLS 客户端的 HTTP/2 / TLS 配置不变。两客户端共享原临时 CookieJar 和 dispatcher，释放同时清理两连接池。该行为基于固定 OkHttp 4.12.0，后续更新依赖需要重新通过真实 TLS 回归。

连接失败现在保留安全的阶段、HTTP 状态与失败类别，例如“直播观看连接握手失败（HTTP 502）”，不把签名 URL、Cookie、原始错误正文或 Throwable.message 写入提示。终止会先封闭观看会话再唤醒请求方，避免调用者收到失败时仍观察到未关闭的席位。

JVM 和 Android 15 上直接运行同一生产协议实现，两个公开直播均完成授权、主列表、音视频子列表、初始化、16 字节密钥和分片请求，并保持 70 秒的观看心跳；实际证据与探针边界见 [故障调查](LIVE_INVESTIGATION.md)。最终 APK 的界面、后台、画中画和个人账号权限不能仅凭这些协议结果宣称已验收。

## 0.3.10 持续播放与自动恢复

Android 15 实际 Media3 长测定位到 AES-128 预加载分片与后来正式发布时的加密参数不同。旧加载任务持续按旧参数重试并产生 `BadPaddingException`，不能据此声称 Cookie 两分钟过期。

`LiveHlsPlaylistParserFactory` 只在 AES-128 生效时忽略 TYPE=PART 的 PRELOAD-HINT，等服务端正式发布 PART 后按真实 KEY / IV 加载；保留正式 PART、完整分片、服务 URI、时长与序列。未加密预加载和其他加密方式不受影响，列表读取限制为 8 MiB。没有伪造分片或新增未经验证的定时刷新接口。

自动恢复每次创建新 `LivePlaybackRepository` 与 HLS 工厂，继续共用该席位临时 CookieJar；同一 ExoPlayer / MediaSession 不被替换。播放服务接收结构化失败与后续 source 更新，界面恢复期间显示加载，最终失败按实际类型显示，不再使用“播放授权可能已过期”通用提示。协议复现、修复长测及最终构建记录见 [故障调查](LIVE_INVESTIGATION.md) 与 [验证记录](VALIDATION.md)。

## 直播弹幕边界

直播弹幕不能复用视频 nvcomment 的线程/时间轴。当前使用观看 WSS 返回的 `messageServer.viewUri`、`vposBaseTime` 和官方独立 protobuf 消息流读取近期与实时评论；发送使用同一观看 WSS 的 `postComment`，仅实际匹配且未受限的回执确认成功，真实消息流回显才加入列表。评论错误、取消和重试独立于 HLS 播放，协议、命令、节目时钟及验证边界见 [直播评论与弹幕协议](LIVE_COMMENTS_PROTOCOL.md)。旧版 `room.messageServer` WebSocket 和完整历史回溯未接入；没有有效账号完成真实发帖验收。

## 依据与实际验证

- [yt-dlp NiconicoLiveIE](https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/extractor/niconico.py)：embedded-data、WSS `startWatching`、HLS `stream` 和 `single_cookie`。
- [yt-dlp 直播下载器](https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/downloader/niconico.py)：观看连接在 HLS 播放期间保留，JSON ping/pong/keepSeat。
- [NiconicoToolkit Live2WatchSession](https://github.com/tor4kichi/NiconicoToolkit/blob/af92b1864b3c385bc4b0cf211181eaede0441cca/NiconicoToolkit.Shared/Live/WatchSession/Live2WatchSession.cs)：席位间隔、消息类型、关闭与错误；同仓库 `WatchPageProp` / `ToClientMessage` 描述状态与限制字段。
- 2026-12-09 游客只读探测 `lv351972274`：watch 节目状态 `ON_AIR`、`canWatch=true`；WSS 返回 `serverTime`、`seat`（30 秒）和 `stream`；官方 `livedelivery.dlive.nicovideo.jp` 的 HLS 主列表、子列表均 HTTP 200，主列表有两档实际分辨率；临时授权 Cookie `dlive_bid` 的域为 `nicovideo.jp`、路径 `/`、Secure，RFC 1123 日期可解析。第二次连接带正式子协议，保留约 35 秒并成功处理一次应用层 ping。探针没有发送评论，关闭后释放观看连接。
- 本轮主播身份只读验证：用户 `lv351974869` 与频道 `lv351951177` 的 watch 均 HTTP 200。前者 `supplierType=user`、`programProviderId=35908401`，其 `socialGroup.id=co0` 不用于主播身份；后者 `socialGroup.type=channel`、`id=ch2594132`，supplier 只有公司名，不能生成用户关注目标。本轮未重新进行 WSS / HLS 播放长测，也未执行真实账号关注写入。
- 新增 12 项单元测试，覆盖真实字段、HTML 属性解码、节目状态与权限、WSS/HLS 地址限制、Cookie 有效期和作用域、保活参数、错误映射、主列表画质、终止先于授权及取消后迟到响应。实际构建/测试结果由统一 [VALIDATION.md](VALIDATION.md) 记录。

上述早期探测只覆盖游客接口连通与授权。后续 Android 原生视频解码与持续播放独立记录于故障调查；完整 APK 的音频、节目结束、暂停/回直播、小窗/PiP、锁屏后台及有效账号权限仍需设备交互验收，不把这些结果互相替代。
