# 直播故障调查与修复

以下记录 2026-12-09 的生产代码与真实直播验证。HTTP 授权、解码首帧、持续播放和最终 APK 交互分别记录，不以接口成功代替播放验收。所有诊断只输出阶段、状态、异常类和计数；签名 URL、Cookie、观看 token、密钥与原始响应正文不进入日志。

## 观看握手 HTTP 502

0.3.8 生产 `LivePlaybackRepository` / OkHttp 4.12.0 在多个公开直播的 WSS 升级前返回 HTTP 502。相同 watch 元数据、Cookie、观看地址和请求头，通过内存管道交给 Python 后可以 101 → HLS，因此不是节目不存在或播放 JSON 字段猜错。

固定节目、User-Agent、Origin/Referer、frontend 9 与直接网络，多次对照结果：

| TLS 条件 | ALPN | 实际观看握手 |
| --- | --- | --- |
| TLS 1.2 | 未声明 | 101，取得 HLS stream |
| TLS 1.2 | http/1.1 | 502，text/plain，无官方 Server 头 |
| TLS 1.3 | 未声明 | 101，取得 HLS stream |
| TLS 1.3 | http/1.1 | 502，text/plain，无官方 Server 头 |

禁用压缩扩展、去 gzip、最简请求、控制 ping 对照没有解释该差异。生产 OkHttp 关闭观看 WSS 的自动 ALPN 后同样成功。`LiveWatchingClient.kt` 仅调整观看 WSS：明确保留 SNI、原 TrustManager、HostnameVerifier 与证书固定规则。HTTP 元数据与 HLS 保持原 TLS / HTTP/2 配置；两个客户端共用临时 CookieJar 和 dispatcher，独立连接池均在 IO 清理。

生产 JVM 和 Android 15 `app_process` 对 `lv351972274`、`lv351975494` 的实测：WSS 101；HLS 主列表、音视频子列表、初始化、16 字节 AES 密钥、分片均 200；分别保持 70 秒，JSON 和控制帧心跳正常。StrictMode 主线程重复 close 正常，两连接池与 executor 最终释放。这只覆盖 70 秒，不能据此证明两分钟后的持续播放已解决。

## 约两分钟中断的实际原因

用户进一步说明，任意正在进行的直播播放约两分钟可复现。Android 15 使用生产观看代码、Media3 1.11.1 与硬件视频解码器 `c2.qti.avc.decoder` 对正在直播的 `lv351974150` 长测，成功输出首帧，随后得到 `ERROR_CODE_IO_UNSPECIFIED → IOException → BadPaddingException`。媒体时间停在约 11.9 秒；重试和缓冲使用户看到错误的时间晚于媒体故障点。原界面通用的“播放授权可能已过期”没有提供授权过期的证据，已改为实际类别提示。

真实 HLS 包含约 0.5 秒的 LL-HLS PART、PRELOAD-HINT、CAN-BLOCK-RELOAD、AES-128 和显式 IV。只读对照中，完整分片及已正式发布的音视频 PART 均 HTTP 200，密文按 16 字节对齐、密钥长 16 字节、CBC padding 检查通过。没有观察到同 URI 的已请求密钥内容变化。

给原生 Media3 的加载回调增加只输出安全类型的诊断后，重复定位到：

- 首个出错请求是尚未发布的 `PRELOAD-HINT`，响应 18,016 字节；使用预加载时已知密钥检查 CBC padding 失败。
- 后续真实列表把同一资源发布为 `PART`，其密钥关联已更新；旧加载任务继续使用预加载时捕获的加密参数重试。
- 四次错误累计读取计数为 18,000 / 36,000 / 54,000 / 72,000，最后仍为 `BadPaddingException`；不是 HTTP 401 / 403 或 WSS 席位结束。

`LiveHlsPlaylistParserFactory` 因此仅在 AES-128 生效时忽略 TYPE=PART 的预加载提示，等待下一次真实列表给出已发布 PART 的实际加密信息。正式 PART、完整分片、KEY / IV、序列、时长和所有服务 URI 原样保留；未加密预加载、其他加密方式及 MAP 提示保留。仍用原生 Media3 和同一临时 CookieJar，没有新增未经验证的刷新接口，也没有关闭 TLS 或绕过权限。

## 授权续期核对

官方 JavaScript 的 startWatching / single_cookie / ping / pong / keepSeat 与生产请求对应。官网会应用后续 stream 资源；生产 repository 现在也发布后续真实 URI 与 Cookie 更新，并隔离终止后的迟到消息。

官方 JavaScript 中存在 getStream 方法，但真实发送 `{"type":"getStream"}` 后服务器返回 error，未加入定时调用。该次 stream Cookie 的有效期约十年，不能据此推测两分钟 Cookie 过期，也不能保证签名 URL 永远有效。自动恢复通过重新取得当前节目真实观看授权完成。

## 自动恢复与验证边界

播放服务保留同一个 ExoPlayer / MediaSession，以新席位的客户端创建新 HlsMediaSource。可恢复的网络、服务重连和媒体加载错误串行退避 1 / 2 / 4 秒，最多三次；只有持续真实播放三分钟后才重置预算。恢复不会调用 play() 覆盖暂停；关闭、切节目或切账号会取消旧工作，迟到响应不能装入新会话。已结束、登录失效、会员 / 购买 / 地区限制、证书及解码失败停止自动重试并显示实际原因。

本次 Android 探针使用离屏 EGL / SurfaceTexture 与真实硬件视频 renderer。独立 app_process 无法访问正常应用的 Settings provider，因此关闭探针音频 renderer，未修改生产音频播放器，也未绕过系统或网络权限。所有 HLS 流仍由生产席位与 Media3 加载。设备上完整 APK 的音频、后台、PiP、账号权限与交互验收需单独记录。

## 修复后的真实持续解码与最终构建

使用相同生产观看代码、Media3 与新增生产 parser，三个正在直播节目的 Android 15 长测结果：

| 直播 | 实际结果 | 硬件解码输出帧 |
| --- | --- | --- |
| lv351974150 | 超过两分钟正常播放，约 150 秒后节目自然结束；随后 watch 确认为 ENDED 且不再提供观看源 | 4,493 |
| lv351974501 | 首帧后持续约 185 秒，结束测量前仍在播放 | 5,539 |
| lv351974681 | 首帧后持续约 185 秒，结束测量前仍在播放 | 5,527 |

三次均没有 Media3 加载或解密错误，播放器释放及生产 repository 清理成功。未用重连掩盖此前的预加载解密故障。直播窗口随服务推进，currentPosition 会保持在窗口内相近位置；递增硬件解码和 SurfaceTexture 帧计数用于证明真实连续输出。

标准 `testDebugUnitTest lintDebug assembleDebug` 已全部通过：41 个测试套件、312 项单测，0 失败 / 错误 / 跳过；Lint 0 错误、22 warnings；编译与 APK 打包成功。新增边界覆盖预加载 / 已发布分片与密钥切换、终止错误、源更新、重复错误合并、退避耗尽、三分钟稳定预算、暂停及取消。

最终产物 `Niconeko-0.3.10-debug.apk`，versionCode 14，包名 `io.ericlee.niconeko`，显示名 Niconeko，19,410,582 字节（18.51 MiB）。ZIP CRC 校验通过，DEX 包含新 parser / recovery，未发现旧工程名称。SHA-256：`7bc0b9f2b6e4a6170c2ec564cbcb2ba6e45e034b314fd8e895be2a4f898e3f50`。

原生视频长测、协议与构建已完成。完整 APK 的音频、后台 / PiP、网络切换及有效账号权限仍需实际交互验收；没有把独立视频解码探针说成这些场景全部通过。
