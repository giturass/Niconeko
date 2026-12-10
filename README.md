# Niconeko

<img src="docs/assets/niconeko-icon.png" width="96" height="96" alt="Niconeko：黑底小电视与屏幕中央的小猫" />

面向中文用户的非官方 Niconico Android 客户端。Kotlin + Jetpack Compose + Material 3 Expressive，使用真实接口和 Media3 原生播放器，无需账号即可浏览和播放允许访客观看的内容。登录直接加载 Niconico 官方登录页，播放器保持 Media3 原生播放。

## 当前功能

- 首页：游客显示近 7 天投稿，分类标签最左侧的筛选按钮可按播放量、发布时间或评论量排序；登录后读取官方视频推荐，每批展示 25 条，刷新重新请求，不对账号推荐套用 Snapshot 分区或排序；移除常驻宣传标题和时间/排序摘要；下拉刷新只显示一个指示器、滚动分页、保留搜索栏，首页移除继续观看卡片，视频 / 直播切换在应用标题下居中；右上角头像打开账号切换面板，标题下不再显示“首页 · 最近投稿”。底栏为首页、排行榜、动态、我的四项，动态图标为无手柄的方正四叶轮；消息通知、观看记录、收藏、稍后再看和设置从“我的”进入，消息通知位于观看记录之前。
- 官方分区：首页/搜索读取 Niconico `/v2/genres` 原文目录，排行榜读取独立官方榜单分类；Bilibili Index-Translate 汉化显示，首页视频分类下不再显示“查看原文”，首页与排行榜按全局自动翻译开关显示，搜索保留原文切换；失败显示原文，过滤参数始终保持官方原始名称/标识。
- 直播：官方游客 / 登录账号推荐，按登录状态使用 `live_top_guest/v=2` 或 `live_top/v=1`，登录请求携带已验证账号 Cookie；正在直播关键词搜索、刷新与真实搜索分页，搜索框与视频复用同一原生组件，直播搜索栏对齐视频首页的圆角灰底样式，卡片标题按紧凑开关使用相同字号与字重；在顶部搜索框输入关键词、lv 编号或官方直播链接后，使用键盘搜索键提交，编号与链接直接打开直播。通过真实观看会话取得 HLS，使用同一 Media3 服务原生播放，支持画质上限、画面比例、暂停、亮度/音量、全屏、小窗、画中画和后台播放；直播固定正常速度，不沿用视频进度、倍速或循环。观看 WSS 提供 protobuf 实时评论流，原生显示评论列表与弹幕；登录后可经同一观看连接发送，只有真实回执确认成功，评论错误和重试独立于播放。播放断线时有界自动恢复，等待期间保留暂停意图；节目结束、未开播、席位满、登录、会员、购买及地区限制按服务端结果提示。时光机回放暂未接入。
- 排行榜：真实官方榜单，支持分区、每小时/24 小时/周/月/总榜和分页；分区按全局翻译设置显示，分区与时间之间不再显示“查看原文”。
- UP 主与关注：首页、搜索和排行榜卡片显示真实昵称，视频与直播详情均可点击 UP 主头像或名字进入原生个人主页，展示真实简介、粉丝数和公开投稿，支持分页及打开视频；动态中有有效身份的作者头像也可进入主页。直播推荐、搜索和编号直达均从真实主播字段传递身份，查看主页时直播保持小窗，返回可展开。登录后查询账号关注状态，可关注或取消关注，成功后刷新动态。未登录时提供登录入口；频道资料可显示，频道投稿及关注暂未接入。
- 登录与动态：直接在官方登录页使用邮箱与密码登录，官方处理人机验证及账号验证码；完成后应用自动验证会话并以 Android Keystore AES/GCM 加密保存在本机；应用不提取或保存密码，旧 Cookie 导入登录直接废弃，不迁移；登录态用于关注投稿和原生播放。多个已验证账号会话加密保存，可直接选择切换，切换失败保留当前账号；退出仅移除当前账号，其余账号仍可选择，失效有明确提示。动态页右上角仅保留搜索，视频缩略图下方标题单行超出省略，详情页标题保持原有展开显示；卡片的收藏和稍后再看操作位于右上角竖向三点菜单。
- 搜索：全站关键词检索；“初音未来”“东方”“翻唱”等中文兴趣词可以显式切换到对应日文关键词。自由输入保持原样，保留最近 20 条搜索历史；首页与搜索独立保存筛选与滚动位置。
- 中文阅读：使用 Bilibili Index-Translate 自动翻译可见视频标题、详情简介与标签，卡片不展示翻译状态标签，卡片菜单仅保留收藏视频和稍后再看；显示语言跟随全局自动翻译开关，失败时保留原文并可重试。详情简介可折叠，标签可搜索，文字可复制，视频可分享；不再显示译文标记、原文切换与复制链接操作。
- 视频原生播放：HLS 多码率、自适应画质上限、0.25–2 倍速八档、三分区双击（左/右快退快进 10 秒，中间播放暂停）、长按临时 2 倍速、15/30/60 分钟定时暂停、按视频方向全屏、系统画中画、断点续播；亮度/音量纵滑、横滑定位、屏幕锁定、六种画面比例、快捷倍速/弹幕切换、单曲循环。画质上限和自动模式记住最后一次选择，跨视频与重启恢复。播放设置保留画质、弹幕、定时暂停和播放顺序，画中画从播放器工具栏进入。同一播放视图与控制器跨全屏保留，返回先退出全屏并恢复竖屏，再返回会收起为底部小窗；点击小窗展开，可暂停或关闭。拖动取消不跳转，暂停不会被跳转改为播放。
- 评论与弹幕：视频评论列表与弹幕读取同一真实 nvComment 线程，列表可点击时间跳转；直播评论与弹幕使用独立实时消息流。非全屏发送入口位于简介同行右侧，横屏和竖屏全屏在播放器底部中间直接输入，并可选择颜色、位置、大小、字体、匿名或输入命令；服务端仍决定命令与发帖权限。视频打开输入框时捕获时间并暂停，取消或发送成功后恢复原先播放状态，失败保留草稿和暂停；切视频、后台、PiP、小窗及释放不意外恢复。需要时使用独立官方 Turnstile 控件验证发帖。原生 Canvas 支持滚动、顶部和底部、颜色与字号命令；开关、透明度、字号、密度、显示区域和关键词屏蔽收纳在更多菜单。弹幕正文不翻译。
- 点赞与账号列表：详情可点赞/取消点赞；视频菜单和详情可加入/移出官方稍后再看，或选择账号收藏夹收藏/移出、新建私密收藏夹；新建通过同账号真实目录确认，成功响应缺少创建字段也可自动更新弹层，目录延迟时仅有界重读、不重复创建。在我的收藏页或视频收藏弹层可确认后删除真实收藏夹，服务确认并重新读取目录后才更新。“我的”中读取真实收藏夹和稍后再看列表，支持分页、刷新与不可用视频提示；仅服务确认后更新，需有效登录及对应权限。旧本机标记保留在磁盘，不冒充账号状态、不自动上传。
- 消息通知：读取官方 oshirasebox 消息列表与 bell 新消息状态，支持分页、刷新与点击后官方已读确认；消息通知入口位于“我的”观看记录前，底栏与入口显示真实状态红点。支持原生打开消息关联的视频、直播和用户主页；Android 13+ 通过系统权限开启提醒，后台每 15 分钟由 WorkManager 同步后提醒新未读消息，按账号去重、首次建立历史基线，账号切换/退出清除旧提醒。此为本机后台同步提醒，尚未接入官方服务器实时推送，实际时机受系统调度限制。
- 观看记录：底栏“我的”中位于“收藏”之前，读取 Niconico 账号普通视频观看记录，支持刷新、游标分页和观看时间；需要有效登录。删除旧本地观看记录实现，不作迁移或上传。此功能读取官方列表，尚未接入应用内播放写回、官方续播进度同步及直播官方历史。
- 本机偏好：独立 `AppPreferences` 保存外观、浏览偏好与搜索历史；续播进度、倍速和弹幕偏好继续保存在播放器偏好中。旧 `LocalLibrary` 类及本地收藏、稍后再看、历史读写均已删除。
- 后台播放：Media3 媒体服务持有同一播放器与临时 CookieJar，离开应用或锁屏继续播放，系统媒体通知支持控制播放。通知返回可连接已有会话；小窗关闭会停止并释放会话，定时暂停在后台仍有效。
- 账号与设置：账号头像入口保留在首页右上角，“我的”和首页头像弹层保持原登录信息卡片的圆角、背景、内边距和头像尺寸，“切换账号”与“退出登录”保持同排等宽实心按钮；头像和昵称右侧显示官方粉丝数与关注数，粉丝/关注标签与 UID 同行基线对齐，不显示绿色“已登录”标签；消息通知、观看记录、收藏、稍后再看、设置入口仅显示图标与标题，消息通知入口和底栏“我的”按官方消息状态显示红点。账号面板可选择已保存账号、添加账号和退出当前账号，切换时重新验证会话，重启后恢复选择。登录打开独立的官方页面，保留中文标题、关闭、必要加载和错误 / 重试；视频卡片右下竖向三点菜单提供收藏与稍后再看。设置页不放登录卡片，设置按外观、浏览、翻译和关于分组，关于图标直接读取应用桌面图标。
- 外观：Material 3 Expressive、浅色/深色/跟随系统、Android 12+ 动态取色；大屏导航栏和自适应视频网格。

这是 0.3.10 开发版本。免登录适用于站点允许访客访问的视频和直播；会员、购买、年龄或地区限制仍按服务端结果提示。未实现观看记录播放写回、官方进度同步、直播官方历史、离线下载、音频/字幕/弹幕自动翻译。画质选择是自适应的最高分辨率限制。复杂弹幕艺术排版尚未复刻。

当前构建产物：0.3.10 [Debug APK](app/build/outputs/apk/debug/app-debug.apk)（23.43 MiB）；472 项单元测试通过，Lint 0 错误、28 条建议。此前两个真实直播通过首帧后三分钟以上 Android 原生视频解码长测；本轮未重新进行播放长测。编译、静态检查与待真机验收项目见 [验证记录](docs/VALIDATION.md)。

## 构建

Android 8.0（API 26）及以上。建议使用支持 AGP 9.5 的 Android Studio、JDK 21、Android SDK 37.1；本地在 `local.properties` 写入 `sdk.dir=/你的/Android/Sdk`。

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

项目目录为 `Niconeko`，源码与安装包标识为 `io.ericlee.niconeko`。该标识作为新应用安装，旧应用的本机记录、偏好和登录凭据不会自动继承；官方账号收藏与稍后再看可重新登录后读取。

APK 默认生成于 `app/build/outputs/apk/debug/app-debug.apk`。项目自带完整 Gradle Wrapper 和下载 SHA-256 校验。

### Release APK 构建与签名

本地构建签名 Release APK 时，通过环境变量传入 PKCS#12 / JKS 签名信息即可：

```sh
RELEASE_STORE_FILE=/path/to/release.keystore \
RELEASE_STORE_PASSWORD=your-store-password \
RELEASE_KEY_ALIAS=your-key-alias \
RELEASE_KEY_PASSWORD=your-key-password \
./gradlew assembleRelease
```

GitHub Actions 包含两条工作流：

- `Android`（`.github/workflows/android.yml`）：推送或 PR 自动运行 `lintDebug`、`testDebugUnitTest`、`assembleDebug`；当仓库配置了 `SIGNING_KEYSTORE_BASE64`、`SIGNING_KEYSTORE_PASSWORD`、`SIGNING_KEY_ALIAS`、`SIGNING_KEY_PASSWORD` 四个 Secrets 时，额外构建并校验签名 Release APK（`Niconeko-release`）。
- `Release APK`（`.github/workflows/release.yml`）：推送 `v*` 标签或手动触发 `workflow_dispatch` 时构建并校验签名 Release APK，生成 `SHA256SUMS.txt` 并发布到 GitHub Release。

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。

## 实现与验证

游客浏览与搜索使用官方 [Snapshot Search API](https://site.nicovideo.jp/search-api-docs/snapshot)，数据为索引快照；登录首页使用官方视频推荐 BFF。游客播放调用 `v3_guest`，登录播放调用 `v3`，之后使用真实 HLS 授权及评论接口。邮箱密码登录取得的账号会话加密存储；HLS 临时鉴权 Cookie 仅在内存，Media3 的播放列表、分片和密钥请求共享同一临时会话。

2026-12-08 已实测：Snapshot 主页/关键词搜索成功；`sm9` 的游客信息 200 → HLS 授权 201 → master/视频与音频子列表 200 → AES 密钥与视频/音频分片 200；无登录获取 953 条评论。接口连通不等于完成真机播放验收，构建及设备验证进度见 [验证记录](docs/VALIDATION.md)。

主要代码：

- `data/`：Snapshot、取消与分页。
- `data/history/`、`ui/history/`：官方账号视频观看记录、取消、游标分页和原生页面。
- `data/recommendations/`：登录账号视频推荐、取消与内存分批显示。
- `data/preferences/`：独立本机设置与搜索历史。
- `data/actions/`：真实账号点赞、稍后再看、收藏夹与分页列表。
- `data/player/`：游客/账号视频授权、直播观看席位与保活、共享临时 Cookie 会话。
- `data/live/`、`ui/live/`：真实游客 / 账号推荐、正在直播搜索、取消分页与原生发现页面。
- `data/notifications/`、`ui/notifications/`：官方消息、点击已读、账号隔离和 Android 后台消息提醒。
- `data/account/`：官方页面会话自动接收、一次性交接、验证、多账号凭据加密保存、验证切换、公开粉丝与关注数量和本地退出；`ui/AccountLoginActivity.kt` 直接展示官方登录页。
- `data/creator/`：公开 UP 主资料、有界缓存、真实账号关注状态与关注/取消关注。
- `data/community/`、`data/genres/`：真实排行榜、关注动态及官方分类目录。
- `data/comments/`：真实弹幕读取、解析、过滤、排序和发送凭证/发帖。
- `data/translation/`、`ui/translation/`：Bilibili 翻译协议、限流、分段、持久缓存和请求优先级。
- `data/player/PlaybackService.kt`：后台媒体服务、播放会话、续播与定时暂停。
- `ui/player/`：Media3、全屏/小窗/PiP 与 Canvas 弹幕。
- `ui/`、`ui/theme/`：原生页面及 Expressive 主题。

设计基于 Google [Material 3 in Compose](https://developer.android.com/develop/ui/compose/designsystems/material3)；Material 3 使用当前稳定版 [1.5.0](https://developer.android.com/jetpack/androidx/releases/compose-material3#1.5.0)。非公开播放协议未来可能变化，解析集中在单独 repository，便于修复。

Niconeko 与 Niconico / DWANGO 无隶属关系，视频及弹幕内容版权属于各权利人。偏好与搜索历史保存在本机，卸载应用会删除；观看记录读取官方账号列表；消息通知读取官方消息，用户点击消息后确认官方已读；点赞、收藏与稍后再看直接写入 Niconico 官方账号，卸载应用不删除官方账号列表；旧本机收藏不自动上传。视频请求直接连接 Niconico 及其 CDN。自动翻译默认开启，所需的公开标题、简介或标签文本发送至 Bilibili Index-Translate，未发送登录凭据或本地媒体库；可在设置关闭，关闭后显示原文。译文最多缓存 256 条 / 4 MiB，可清除。

## 本轮交互参考

参考 [PiliPala 首页](https://github.com/guozhigq/pilipala/blob/main/lib/pages/home/view.dart)、[主导航](https://github.com/guozhigq/pilipala/blob/main/lib/pages/main/view.dart)与[播放器](https://github.com/guozhigq/pilipala/tree/main/lib/plugin/pl_player)的四项导航、头像账号面板、详情页签和播放控制组织；保留 Niconeko 搜索栏，首页加入视频 / 直播切换并移除继续观看卡片。原版 Flutter 的控制器状态转换、手势计算与菜单组织已在 Compose/Media3 中移植实现，方法级对应、测试与保留差异见 [播放器源码对照](docs/PLAYER_PARITY.md)。未引入 Flutter 引擎或网页播放器。

翻译使用 Bilibili 官方 [Index-Translate 文档](https://github.com/bilibili/Index-Translate/blob/main/README_zh.md) 与 [API 示例](https://github.com/bilibili/Index-Translate/blob/main/inference/llm/call_api.py) 的公共接口 `https://index-translate.bilibili.com/v1/chat/completions`，模型 `Index-Translate-35B-A3B`，不需要账号或 API key。默认只翻译需要展示的文本，详情优先、单并发；跳过快速滚动的卡片，取消旧页面待处理请求。翻译不可用时保留原文，详情中提供重试入口，不阻断播放。

## 邮箱密码登录

点击首页右上角头像或“我的”的“登录账号”/“切换账号”，可选择已保存账号或添加账号。添加时打开 Niconico 官方登录页，使用邮箱与密码完成登录；人机验证及账号验证码由官方页面处理。完成后应用自动接收会话，调用真实账号资料接口验证，通过后才保存。应用不注入登录脚本、不读取表单密码、不保存网页状态。旧 Cookie 导入入口及其本机凭据直接废弃，不作迁移。

验证请求直接发往官方服务，通过后才保存。退出仅清除本应用当前账号会话，保留其他已保存账号，不调用远程注销接口；会员、购买、地区等权限由官方实际决定。本轮没有有效个人账号可作端到端实测，因此账号成功登录、关注动态和登录后播放仍需真账号设备验收。协议及验证证据见 [账号协议](docs/ACCOUNT_PROTOCOL.md)、[排行榜/动态协议](docs/COMMUNITY_PROTOCOL.md)、[UP 主资料](docs/CREATOR_PROTOCOL.md) 和 [关注协议](docs/FOLLOW_PROTOCOL.md)。点赞、发送弹幕、收藏与稍后再看协议见 [视频账号操作](docs/VIDEO_ACTIONS_PROTOCOL.md) 与 [发送弹幕](docs/COMMENT_PROTOCOL.md)。上述账号写入和关注仍需有效账号在设备上验收。观看记录与视频推荐见 [官方观看记录](docs/WATCH_HISTORY_PROTOCOL.md) 和 [视频推荐](docs/RECOMMENDATIONS_PROTOCOL.md)。直播发现与观看协议见 [直播发现/搜索](docs/LIVE_DISCOVERY_PROTOCOL.md) 和 [原生直播播放](docs/LIVE_PLAYBACK_PROTOCOL.md)。0.3.8 观看握手 HTTP 502 的生产复现、ALPN 修复、JVM / Android 真实协议验证见 [直播故障调查](docs/LIVE_INVESTIGATION.md)。
