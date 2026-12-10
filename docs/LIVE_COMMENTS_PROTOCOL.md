# 直播评论与弹幕协议

直播评论独立于视频 nvcomment 线程和 HLS 媒体源，实现在 `data/comments/LiveCommentSession.kt` 与 `LiveCommentProtocol.kt`。当前观看席位的 `LivePlaybackRepository` 将评论消息交给独立会话，`PlaybackSession.liveComments` 向界面提供有界的真实评论列表和读取状态；评论错误不替换播放源、不写入主播放错误，也不重新建立 Media3 播放器。

## 实时读取

观看 WSS 继续使用既有官方授权、TLS 验证、临时 CookieJar 和心跳。`startWatching.data.room.commentable` 仅在已有真实账号会话时为 true；游客请求评论读取，发送仍检查登录。

服务器发送 `messageServer.data.viewUri` 和 `vposBaseTime`。只接受该席位返回的 HTTPS `*.nicovideo.jp` 地址、443 端口、无 URL 用户名或密码。客户端在真实 `viewUri` 上设置 `at=now`，随后仅使用 `ChunkedEntry.next.at` 续传，不自行构造新评论端点。`segment` 和 `previous` 返回的 URI 为独立的 size-delimited `ChunkedMessage` 流；`backward` 是另一种 PackedSegment 历史格式，本轮只接入近期和实时评论，不遍历完整直播存档。

按照官方 protobuf schema 读取：

- `ChunkedMessage.meta.id` 为真实消息 ID，`meta.at` 为服务端发布时间。
- `NicoliveMessage.chat` 或 `overflowed_chat` 提供 `content`、以 10 毫秒为单位的 `vpos`、真实/匿名用户标识及 `modifier`。
- `modifier` 提供 naka/shita/ue、medium/small/big、基础及扩展颜色、RGB、defont/mincho/gothic 和半透明标志。只显示实际 chat，不把状态、礼物或 Flushed 信号伪造为评论。

帧长度在分配前限制为 1 MiB，单段限制 16 MiB / 20000 帧；未知字段按合法 protobuf wire 类型跳过，非法长度、截断和 wire 类型显示评论错误。分段读取最多两并发，待处理队列 32，最近已读分段最多 256，真实 ID 去重后的评论最多 2000 条。读取故障按 1 / 2 / 4 秒有界重试，用户重试只重启评论流。view 与分段失败分别保存：view 成功不会抹掉分段失败或其登录提示，只有后续成功的完整分段读取（包括 Flushed 或空分段）或显式重试才清除分段错误；已经在途的旧分段及其中的评论不能清除较新的失败。流 generation 拒绝旧回调覆盖新状态；节目时间基准改变时清除旧评论。关闭、切节目和切账号会取消读取和投稿，关闭实际 OkHttp 请求。

`serverTime.data.currentMs` 校正服务端时钟，`liveCommentPositionMs()` 用校正后的当前 UTC 减去 `vposBaseTime` 得到节目位置。界面渲染再减去 Media3 的实际直播偏移；暂停时冻结渲染位置，恢复后使用新的真实直播位置。视频时间轴与直播节目时间轴分别处理。

## 发送与命令

通过同一观看 WSS 发送官方 `postComment`：

```json
{
  "type": "postComment",
  "data": {
    "text": "用户原文",
    "vpos": 12345,
    "isAnonymous": true,
    "size": "small",
    "position": "ue",
    "color": "red",
    "font": "gothic"
  }
}
```

`vpos` 为节目位置除以 10，不是视频播放 position；`184` 转换为 `isAnonymous`。大小、位置、颜色和字体使用已核对的官方字段，颜色别名按已核对的颜色表归一到同一 color2 名称，同类命令使用第一个。直播读取支持服务端 RGB，尚未核实直播投稿任意 RGB 字段，因此输入十六进制颜色会明确提示暂不支持，不静默丢弃。75 个 Unicode 码点是本客户端保守输入边界，不称为完整服务端长度规范。

只有收到 `postCommentResult.data.chat`，其 `content` 与此次正文匹配且 `restricted == false`，才确认成功。该回执没有评论 ID，本客户端不制造 ID 或提前添加本地直播弹幕；消息流的真实回显才进入列表。投稿单并发，不自动重发。取消、十秒超时、不匹配或缺字段回执都会使此次调用失败并保留未确认槽位，避免原回执迟到后错误确认另一条投稿；只有结构完整且正文匹配的真实回执（包括明确受限的拒绝回执）消耗旧槽位，或重新建立席位后才允许下一次投稿。旧调用已取消时，迟到回执只清理旧槽位，不产生成功提示。网络中断、禁言、未登录和权限拒绝给出中文错误，不将原始错误正文或授权字段写入提示。

## 依据与验证

- [官方 n-air-app/nicolive-comment-protobuf](https://github.com/n-air-app/nicolive-comment-protobuf)：`proto/dwango/nicolive/chat/service/edge/payload.proto`、`data/message.proto` 与 `data/atoms.proto` 的字段、单位、类型和枚举。
- [NiconicoToolkit Live2WatchSession](https://github.com/tor4kichi/NiconicoToolkit/blob/master/NiconicoToolkit.Shared/Live/WatchSession/Live2WatchSession.cs) 及同目录 `ToServerMessage/WatchClientToServerMessage.cs`、`ToClientMessage/WatchServerToClientMessage.cs`：messageServer、postComment 和真实回执结构。
- [comment-viewer-do ndgr.ts](https://github.com/shinosaki/comment-viewer-do/blob/main/src/ndgr.ts) 及 `services/message.ts`：view 的 at=now / next.at、segment / previous 的 size-delimited 流，以及 backward 与 PackedSegment 的协议差异。
- 2026-12-10 游客只读探针：通过官方推荐找到 ON_AIR 节目 `lv351985007`，现有不声明 ALPN 的 TLS 观看握手 HTTP 101；收到 `serverTime`、`seat`、`stream`、`messageServer`，currentMs 为 ISO 时间字符串。返回的 `mpn.live.nicovideo.jp` view 与 segment 均 HTTP 200，沿真实 next.at 续传后取得包含 1 条 chat 的 220 字节分段，核对实际 meta.id、vpos、正文和 modifier 字段；Flushed 信号没有转换成评论。另一公开节目 `lv351777621` 也完成 101 和消息服务授权。没有发送真实评论。
- 新增协议和会话测试覆盖官方 protobuf 字段/单位、真实 ID、unknown/溢出/长度边界、分段/续传、命令与 Unicode、受信 URL、读取去重/单独重试、匹配/受限/无效回执、取消后迟到回执隔离、不匹配回执后的重试拦截和后续请求独立确认，以及 view 成功期间持续保留分段 401、后续真实分段恢复、在途旧评论不能清除新失败。实际单测和静态检查结果由 [VALIDATION.md](VALIDATION.md) 记录。

本轮没有有效登录账号完成真实投稿与账号权限验收；只读探针、模拟协议测试、编译与真机播放分别记录。按用户要求不构建 Debug APK，不将此前 APK 或未完成 Lint 报告称为本轮通过。
