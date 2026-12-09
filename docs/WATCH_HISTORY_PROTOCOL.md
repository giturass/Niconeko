# 账号观看记录

2026-12-10 按当前官网脚本接入普通视频观看记录。旧 `LocalLibrary` 及本地媒体库读写全部删除，旧本地 `history` 键直接移除，不上传、不迁移，不用本机数据替代账号记录。仍需本机保存的设置与搜索历史由独立 `AppPreferences` 管理。播放器的本地续播位置与官方观看记录分开。

## 当前官方协议依据

- [vendor.js](https://resource.video.nimg.jp/web/scripts/bundle/vendor.js?1796793676) 生成 `GET /v2/users/me/watch/history`，查询参数为 `selectContentType / limit / cursor / before / after`。
- [用户页脚本](https://resource.video.nimg.jp/web/scripts/bundle/pages_user_UserPage.js?1796793676) 的 `VideoWatchHistory` reducer 读取 `data.items`、`data.nextCursor`；每项使用 `video`、`viewedAt`，日期分组也来自服务端 `viewedAt`。
- [VideoWatchHistoryContainer](https://resource.video.nimg.jp/web/scripts/bundle/7009_c01d77671dd40c2ec867.js) 当前普通视频选项实际发送 `selectContentType=long`，短视频选项为 `short`，默认 `long`。旧会话的 `selectContentType=video` 探测只能证明未登录限制，不能证明它是当前普通视频的生产参数。

生产读取：

```text
GET https://nvapi.nicovideo.jp/v2/users/me/watch/history?selectContentType=long&limit=10
GET https://nvapi.nicovideo.jp/v2/users/me/watch/history?selectContentType=long&limit=10&cursor={服务端游标}
```

携带已验证账号的 `user_session`、`X-Frontend-Id: 6`、`X-Frontend-Version: 0`、官网 Origin/Referer。Cookie 在控制器启动请求前冻结，响应 Cookie 不覆盖已验证凭据；不跟随重定向。离开页面取消物理请求，账号 revision 变化立即清空列表并拒绝旧结果。

只按服务端原始页面及 `nextCursor` 推进。被删除、私有、静音或无法解析的行不会伪造标题和计数；即使一页所有视频不可用，仍可按真实游标读取下一页。缺失/异常数据和循环游标显示错误，失败分页保留已有列表及失败游标供重试。每次进入页面重新读取，最多读取 100 页。

## 范围与验证

2026-12-10 无账号 Cookie 对生产 URL 实际读取：HTTP 401，`meta.errorCode=UNAUTHORIZED`。当前旧 `v1` 历史接口在引用会话已实际返回 404，本实现不调用它。

已增加协议参数、账号 Cookie 冻结、响应 Cookie 隔离、异常结构、游标与页大小边界、不可用视频、未知计数、网络取消、失败分页重试、账号切换与迟到结果等 JVM 用例。最终自动检查结果记录于 [VALIDATION.md](VALIDATION.md)。

本轮未持有有效账号，未验证真实账号历史成功响应，也未完成真机页面验收。这里只读取普通视频官方历史，没有接入直播官方历史，也没有实现观看写回或官方续播进度同步。官方直播历史是独立 `/embed/watch-histories` 页面，尚无已核实的原生数据协议；不能将其套入视频历史。

第三方 MintWatch 存在 `PUT /v2/users/me/watch/history/playback-position` 源码，但本轮未找到足以确认当前官方写回流程的源码依据，也未发出该写请求。读取成功不能说明 Niconeko 应用内播放已写入官方历史。
