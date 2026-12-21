# 验证记录

## 直播头像文字与频道投稿（2026-12-21）

验证对象为基于 `74090f9bf4a98d7b8542dfea8346ff6a6eb6ef48` 的本次工作树改动：删除直播详情 UP 主头像上方的“直播”文字，频道主页接入官方投稿、分页和失败重试。协议见 [频道投稿](CREATOR_PROTOCOL.md#频道投稿2026-12-21)。

- 使用仓库外 JVM 工具编译实际数据模型、网络客户端、Creator/Profile Repository、Controller 及对应测试；仅临时提供 Android 生成的 `BuildConfig.VERSION_NAME`。Kotlin 2.4.21、coroutines 1.11.0、jsoup 1.21.2；编译成功，29 项单测全部通过。
- 编译、JUnit 与联网探针串行执行；Kotlin 显式 `-Xbackend-threads=1`，Java 内存上限 `-Xmx768m`。测试覆盖频道身份与请求头、跨服务页换算、坏条目、空页、去重、失败重试、刷新和取消后的旧响应隔离。
- 使用真实 `CreatorProfileRepository` 请求官方频道 `2606432`，资料返回「中野TRF＠チャンネル」且头像存在；应用分页第 1、2 页各 24 条、互不重复，第 5 页 6 条，总数 102，下一页为空。所有返回视频的频道身份均匹配。此项为 JVM 官方接口与生产解析验证，探针注入带响应观察器的 OkHttpClient。
- 对最终源码实际执行下列完整 Android 检查，18 秒后因 `SDK location not found` 在依赖解析阶段失败。未执行 Android 单测任务、Compose 编译、Lint 或 APK 打包；未进行真机界面与播放验收。

```sh
./gradlew --no-daemon --max-workers=1 \
  -Dorg.gradle.jvmargs='-Xmx768m -Dfile.encoding=UTF-8' \
  -Pkotlin.compiler.execution.strategy=in-process \
  testDebugUnitTest lintDebug assembleDebug
```

`git diff --check` 通过。

以下为历史验证记录，起始日期：2026-12-08。

## 真实接口

无账号、无用户会话 Cookie，使用应用 User-Agent 进行请求。

| 路径 | 结果 |
| --- | --- |
| Snapshot 最近 7 天 / 日文关键词搜索 | HTTP 200，正确返回视频与分页元数据 |
| `www.nicovideo.jp/api/watch/v3_guest/sm9` | HTTP 200，访客媒体信息 |
| `nvapi.nicovideo.jp/v1/watch/sm9/access-rights/hls` | HTTP 201，多码率 HLS 授权 |
| HLS master、video playlist、audio playlist | HTTP 200 |
| AES-128 密钥 / 视频分片 / 音频分片 | HTTP 200；16 / 250976 / 68624 字节 |
| `public.nvcomment.nicovideo.jp/v1/threads` | HTTP 200，953 条评论 |

没有在仓库保留访问凭证、签名播放地址、密钥或媒体文件。

## 0.1.1 播放 406 修复

首版将 `Accept: application/json` 同时用于游客视频信息和播放授权。2026-12-08 对 `sm9`、`sm8628149` 做单变量实测：游客信息使用此请求头均返回 HTTP 406 / HTML；仅将其改为 `Accept: */*`，均返回 HTTP 200 / JSON。后续 HLS 授权保留 `Accept: application/json`，均返回 201，HLS master 均返回 200。

0.1.1 按接口分别指定 Accept，并让非 JSON 错误显示失败阶段与 HTTP 状态码。新增回归检查锁定这两类请求头及 HTML 406 的中文提示。此前接口探测与 APK 的 Accept 请求头没有完全对齐，导致首版测试未覆盖此问题。

## 0.2.0 翻译与交互改进

Bilibili Index-Translate 公网服务使用 `Index-Translate-35B-A3B`，无账号/key。除精确请求头与JSON的HTTP 200复测外，直接实例化应用编译生成的 `TranslationRepository`（同一 OkHttp 实现）对 sm9 的真实标题与简介测试：标题「新・豪血寺一族 - 烦恼解放 - 出发吧！阴阳师」约 1.24 秒；简介「出发吧！阴阳师（完整版）」约 0.92 秒。此为本次网络条件下单次实测，不代表所有请求延迟。

新增测试覆盖翻译协议与缓存、去重、取消、空/截断输出、URL/Unicode/段落、限流和缓存恢复；稍后再看与搜索历史持久化；播放器手势位置/音量/亮度的边界运算。自动翻译开启时读取可见公开文本，失败显示原文与重试入口。清理缓存与新请求通过队列屏障协调，避免异步清空覆盖新请求。

## 0.2.0 自动检查（历史记录）

使用临时 Termux JDK 21、SDK 37.1、Gradle 9.7 和原生 ARM64 aapt2，在本机实际执行：

```sh
./gradlew testDebugUnitTest assembleDebug lintDebug
```

- Kotlin / Java 源码编译通过，Android 资源链接通过。
- 8 个测试套件、40 个测试全部通过；无失败、错误或跳过。覆盖搜索请求参数、空/异常数据、分页去重、旧请求取消、本地收藏与历史、弹幕解析、播放权限错误与临时 Cookie。
- Android Lint：0 错误，20 条建议，涉及依赖升级、Modifier 顺序、KTX、备份规则等；没有隐藏或关闭检查。
- `assembleDebug` 成功；产物：`app/build/outputs/apk/debug/app-debug.apk`，18,243,452 字节（17.40 MiB）。
- aapt2 核对：包名 当时的应用安装标识，版本 `0.2.0`，minSdk 26，targetSdk 37。
- APK SHA-256：`4a9d91f9604bb8f7e0b28f3e9b79f9c3fec410e4236b78169b1618999dff4131`。

完整测试报告在 `app/build/reports/tests/testDebugUnitTest/index.html`，Lint 报告在 `app/build/reports/lint-results-debug.html`。编译使用的临时 JDK/SDK、构建缓存及网络环境证书在仓库外，未修改项目的 TLS 验证行为。GitHub Actions 工作流已配置但尚未远程运行。

## 0.3.0 登录、导航、官方分区与播放器

2026-12-08 本轮完成，底栏为首页 / 排行榜 / 动态 / 媒体库，搜索只保留顶部入口；首页继续观看和搜索栏保留，右上角头像替代刷新按钮，头像打开账号弹层与设置入口，刷新使用下拉。参考 PiliPala 官方仓库的主导航、首页与播放器源码重新组织详情和控制栏；没有复制其源码或加入虚假的点赞、投币、下载操作。

登录采用官方 `user_session` Cookie 验证后导入，Keystore AES/GCM 本地加密；取消、替换、退出都阻止旧请求提交。游客与账号分别走真实 `v3_guest` / `v3` 播放接口。HLS 主列表、子列表、分片、密钥共用一个临时 CookieJar，离开播放器释放资源。新的弹幕列表使用已加载真实评论，时间跳转不强制恢复播放。

真实接口验证（无有效账号凭据）：

| 对象 | 本轮实际结果 |
| --- | --- |
| 官方排行榜网页 BFF | 五种周期均 HTTP 200，返回真实视频和分页；官方返回 23 个启用分类 |
| 官方普通分区 `/v2/genres` | HTTP 200，16 个真实 key/原文 label |
| Snapshot `filters[genre.keyword][0]` | ゲーム / 音楽・サウンド / 技術・工作均 HTTP 200，返回 genre 与过滤原文一致 |
| 官方账号验证 `/api/public/v2/user.json` | 无 Cookie 返回 400；明确无效测试 Cookie 返回 401 / NEED_LOGIN |
| 关注动态 `/v1/activities/followings/video` | 无 Cookie 返回 401 / unauthorized |
| 账号视频信息 `v3/sm9` | 无有效账号返回 400 / UNAUTHORIZED；游客 `v3_guest/sm9` 返回 200 |

分区目录与排行榜分类分别使用各自官方标识，Index-Translate 只改变显示文本；译文不用于请求，失败保留原文。动态接口没有计数，相关卡片、详情和收藏后的媒体库均不显示未知计数。

额外使用最终编译 `classes.jar` 直接实例化生产仓库（与 APK 相同 Kotlin/OkHttp 实现、默认客户端、无 Cookie）进行 JVM 联网探针：

- `CommunityRepository.ranking(Daily, 1, ALL_KEY)` 成功返回総合 96 个视频、23 个分区、下一页 2（单次约 3760ms）。
- `GenresRepository.load()` 成功返回 16 个官方分区。
- `TranslationRepository.translate()` 实际返回「音楽・サウンド → 音乐・音效」「技術・工作 → 技术・工作」。这是服务实际输出，未手写替换译文。

只获取排行榜第一页，探针与短期翻译缓存位于仓库外，未保存凭据或签名地址。这些 JVM 网络验证仍不等同 Android 真机界面/播放验收。

协议细节、固定源码引用和探测边界见 [账号](ACCOUNT_PROTOCOL.md)、[官方分区](GENRES_PROTOCOL.md)、[排行榜与动态](COMMUNITY_PROTOCOL.md)。以上成功只证明对应接口与无凭据分支；没有成功登录某个真实账号，也没有完成账号动态、登录播放、Android Keystore 设备路径的端到端验收。

本轮实际执行（使用仓库外的 Termux JDK 21 / SDK 37.1 / 原生 ARM64 aapt2）：

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

- 最终三个任务全部成功；14 个测试套件、80 个测试通过，0 失败、0 错误、0 跳过。
- 新覆盖账号协议/加密持久化/取消/域限制、排行榜分类与分页、动态失效及迟到响应、官方分区原文过滤、登录/游客播放与 Cookie 隔离。模拟响应的单测通过不代表真账号联网通过。
- Lint：0 错误 / 0 致命错误 / 20 条建议；没有禁用检查。此前一次运行中 Kotlin Lint 解析 NicoApp 时内部异常，最终对完成集成的源码重跑通过。
- Debug APK：`app/build/outputs/apk/debug/app-debug.apk`，18,431,247 字节，版本 0.3.0 / versionCode 4；包名 当时的应用安装标识。
- APK SHA-256：`edf0bc4134a9dded6f60896e6ed32acd70d911d571384889cda89608579fca3c`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/lint-results-debug.html`。

## 0.3.1 Niconeko 名称与图标

应用显示名称改为 **Niconeko**，桌面标签、首页、设置和无障碍名称统一读取 `app_name`。图标使用黑底奶白小电视，中央是粉色耳朵、腮红的小猫；原生 VectorDrawable 适配自适应/圆形图标，独立透明镂空版适配主题图标。首页与大屏导航同步新标识，Android 12+ 启动画面使用黑底与相同图标。

- 已渲染检查彩色与单色矢量预览；[彩色预览](assets/niconeko-icon.png)、[SVG 导出](assets/niconeko-icon.svg) 来自启动图标同一套路径。
- 实际执行 `./gradlew testDebugUnitTest lintDebug assembleDebug` 成功；80 个单测通过，0 失败/错误/跳过；Lint 0 错误、0 致命错误、20 条建议。
- `aapt2 dump badging` 核实 APK 显示名为 `Niconeko`，版本 0.3.1 / versionCode 5，包名 当时的应用安装标识。
- APK：`app/build/outputs/apk/debug/app-debug.apk`，18,231,459 字节；SHA-256：`8804590037cfc8de8b5fad7954641a3b7653aa74ddecc9031dfabbff88955f94`。
- 本轮为名称与资源修改；预览和资源编译不等于不同厂商桌面、主题图标与冷启动的真机验收。

## 0.3.2 播放器源码行为移植

本轮对照 PiliPala 固定提交 `06f23f67ca61f22db42ebabd9b979b2c2f4fa808` 的播放器控制器、视图、详情页与设置实现，将行为移植到 Compose/Media3。逐方法对应和保留差异见 [播放器源码对照](PLAYER_PARITY.md)。

- 将控件显隐、锁定、拖动预览/提交/取消、临时倍速与纵滑冷却抽为 `PlayerInteractionController`，由 `NativePlayer` 持有，跨全屏使用同一状态与同一播放器。
- 控件按原版 3 秒计时、150ms 显隐；进度细轨与真实缓冲层分开；默认底栏改为播放/时间/比例/全屏，倍速位于顶部，画质进入更多面板。中间双击播放暂停，两侧 10 秒跳转；横滑每屏 90 秒，长按 2×，放开/取消/锁定/后台/退出恢复基础速度。
- 移除旧 `PlayerGestures` 及其不再对应生产交互的测试，统一使用已测试的新手势计算。增加六种画面比例与持久化、八档速度、循环偏好；每次单曲循环完成也解锁显示控件。
- 详情使用单一 Pager 同步点击与滑动，页签外固定同一播放器；唯一弹幕状态共享给顶部/页签/设置面板，设置事件消费后不会因重载重复打开。视频直接位于状态栏下，移除额外页面工具栏。
- 后台恢复策略不恢复用户原本的暂停，焦点抑制/错误/结束不自动恢复，定时暂停和释放取消待恢复意图。PiP 使用实际视频宽高比并处理整数边界，弹层显示时禁用自动 PiP。

最终实际执行 `./gradlew testDebugUnitTest lintDebug assembleDebug`：

- 构建成功，16 个测试套件、96 个测试全部通过，0 失败、0 错误、0 跳过。
- 新增 11 个交互状态机测试、5 个后台恢复策略测试和 3 个 PiP 几何/整数边界测试。通过协程虚拟时钟和 seek/速度回调检查状态转换，不只验证界面字符串。
- Lint 0 错误、0 致命错误、21 条建议；未禁用规则。中途一次 Kotlin Lint 内部解析异常，最终对冻结后的源码完整重跑成功。
- APK：`app/build/outputs/apk/debug/app-debug.apk`，18,531,643 字节（17.67 MiB）；版本 0.3.2 / versionCode 6，名称 Niconeko，包名 当时的应用安装标识。
- SHA-256：`c72f4cb25bf6c362bf23576ef47eababb539e1d0c5609958b0443459572d8e31`。

以上证明代码编译、JVM 行为测试与静态检查通过；未完成真机全屏重绑定、横竖屏触摸、不同屏幕密度、音频焦点和 PiP 逐项验收。该轮没有变更或重新验证登录/播放网络协议，不将控制器测试称为真实账号播放成功，也不声称所有 PiliPala 功能已经移植。

## 0.3.3 全屏返回修复与卡片简化

2026-12-08 根据横竖屏按钮与返回退出的反馈调整播放器所有权，并按要求简化视频卡片：

- 移除卡片“中文译文”等翻译状态文案及原文切换/重试动作，保留自动翻译标题。右下角菜单只有收藏视频和稍后再看，已选时对应取消/移除；动态卡片同步清理翻译操作。
- 详情持有唯一 `PlayerScreenController`，系统返回与播放器左上角返回共用“先退出全屏，再返回上一页”的逻辑；弹层仍先关闭自身。关闭详情后迟到的全屏操作无效。
- 移除全屏 Dialog 分支，内联/全屏/PiP 保持同一 `NativePlayer`、`PlayerSurface`、`PlayerView` 和 ExoPlayer。全屏仅改布局与 Activity 窗口状态，退出明确回竖屏；视频尺寸加载后可纠正全屏方向。
- 窗口的方向/系统栏在真正离开详情时恢复，模式更新不再先恢复旧方向。Lifecycle observer 与播放器释放分开，退出先解绑 PlayerView，再释放 ExoPlayer 和网络资源；保存进度读取当前倍速。

实际执行 `./gradlew testDebugUnitTest lintDebug assembleDebug` 全部成功：

- 17 个测试套件、100 个测试通过，0 失败、0 错误、0 跳过；新增 4 个全屏/返回状态回归用例。
- Lint 0 错误 / 0 致命错误 / 21 条建议，未关闭检查。
- APK：`app/build/outputs/apk/debug/app-debug.apk`，18,280,611 字节（17.43 MiB）。`aapt2 dump badging` 确认名称 Niconeko，版本 0.3.3 / versionCode 7，包名 当时的应用安装标识。
- SHA-256：`c92c860140efc21100da74d8f481b3b497aaaa969a39c1edb4331c88b880435a`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html` 与 `app/build/reports/lint-results-debug.html`。

本轮静态审计确认旧版方向恢复、跨窗口视图重建与返回状态分离的问题，但没有拿到目标应用的崩溃堆栈，不能确认某个异常就是用户遇到的根因。当前环境 Android 15 上已装应用，Termux 与目标应用 UID 不同；无 adb，系统拒绝读取跨应用退出信息，可用 logcat 中无目标应用堆栈。本轮未自动安装或完成真机切屏/返回验收；JVM 测试不代替这些设备测试。PiP 进入前等待内联布局仍需设备验证，坐标非空不保证系统旋转动画已经结束。未修改或重新验证网络协议。

## 0.3.4 返回异常修复、界面精简与名称清理

2026-12-08 在 0.3.3 仍反馈点击返回退出后，继续追踪页面资源释放，确认 `GuestPlaybackRepository.close()` 曾由 Compose 主线程同步调用 `connectionPool.evictAll()`。OkHttp 4.12 在调用线程关闭池中的 TLS socket，Android Conscrypt 发送 TLS 关闭通知时会执行网络检查；主线程策略因此抛出 `NetworkOnMainThreadException`。可对照 [Android Conscrypt 的 close/drainOutgoingQueue 实现](https://android.googlesource.com/platform/external/conscrypt/+/c38b3e53393cd115e0f45bcd7275496408238db3/common/src/main/java/org/conscrypt/ConscryptEngineSocket.java)。

这次进行了设备运行时的最小复现，不只是 JVM 模拟：在本机 Android 15 的独立 `app_process` 中，使用与应用相同的 OkHttp 4.12，读取公开 favicon 得到 HTTP 200 和 1 个空闲 HTTPS 连接；开启真正的 `StrictMode.detectNetwork().penaltyDeathOnNetwork()`，执行旧版同步清理路径，得到：

```text
android.os.NetworkOnMainThreadException
  android.os.StrictMode$AndroidBlockGuardPolicy.onNetwork
  com.android.org.conscrypt.ConscryptEngineSocket.drainOutgoingQueue
  com.android.org.conscrypt.ConscryptEngineSocket.close
  okhttp3.internal.Util.closeQuietly
  okhttp3.internal.connection.RealConnectionPool.evictAll
  okhttp3.ConnectionPool.evictAll
```

修复后的实际生产 `GuestPlaybackRepository` 编译类也在同一 Android 运行时测试：公开 HTTPS 请求仍返回 200，连接池起初为 1；在相同严格策略下连续调用两次 `close()` 都正常返回，`awaitClosed()` 成功完成，空闲连接变成 0，网络线程池已关闭。

- 新增 `PlaybackSessionLifetime`：关闭时立即清空临时 Cookie 并拒绝新请求，取消请求/关闭 TLS 连接池/关闭线程池在独立 IO 任务执行。任务不会因页面 Compose scope 被取消而中断，重复关闭只清理一次。
- 探针位于仓库外 仓库外的播放器释放验证目录，没有使用登录凭据、签名播放 URL 或修改应用 TLS 校验；进程启动的临时缓存适配仅作用于探针自己的目录，不进入 APK。
- 这证明具体网络释放异常可复现且修复路径已验证；仍未拿到用户那次退出的完整进程堆栈，也未通过自动化点击验收最终 APK 的整个返回界面、旋转和 PiP 流程，不把最小复现称为完整真机播放验收。

界面按后续要求调整：

- 首页去掉宣传标题和时间/排序摘要，筛选入口固定在分类标签最左侧；真实排序与分类仍可用。
- 详情只保留简介，移除弹幕页签及简介旁弹幕控制；弹幕设置仅在播放器右上角更多菜单。视频内弹幕保留，失败可在设置面板重试。
- 简介移除译文标记、原文切换与复制链接，标题/简介/标签仍按全局自动翻译开关显示；保留真实失败重试。
- 账号卡分层显示头像、昵称、UID、登录状态和真实会员标记，主次操作可换行；账号弹层中的媒体库和设置改为列表入口。设置分外观/浏览/翻译/关于，主题显示当前值，旧 Android 的动态取色禁用，清除缓存有进度状态。
- 可显示名称、工程/产物名、主题名、文档和所有请求标识统一为 Niconeko，共享 User-Agent 读取实际版本。包名、旧 SharedPreferences/Keystore 标识保持兼容，避免已有账号与本地媒体库丢失。

最终实际执行 `./gradlew testDebugUnitTest lintDebug assembleDebug` 成功：

- 18 个测试套件、106 个测试，0 失败/错误/跳过；包含新增关闭线程、幂等、取消、异常和仓库请求边界用例。
- Lint 0 错误 / 0 致命错误 / 21 条建议，未禁用检查。
- APK：`app/build/outputs/apk/debug/Niconeko-0.3.4-debug.apk`（同内容标准产物 `app-debug.apk`），19,068,506 字节（18.19 MiB）。aapt2 确认显示名 Niconeko、versionName 0.3.4、versionCode 8。
- SHA-256：`ff86c82e51416113b628f950c1deffd3db8a8cadb7a648edb77ef3b8bd7a3728`。
- 测试报告：`app/build/reports/tests/testDebugUnitTest/index.html`；Lint：`app/build/reports/lint-results-debug.html`。

## 0.3.5 小窗、后台播放和界面整理

2026-12-08：播放器返回先退出全屏，再返回收起为底部小窗；小窗有展开、暂停和关闭操作。`VideoDetailScreen`、`NativePlayer`、`PlayerSurface` 和 `AndroidView` 使用固定组合位置；缩小时只调整布局，取消未提交跳转/临时倍速、关闭弹层并恢复亮度。返回首页和点击标签可一边浏览一边播放。

新增 `PlaybackService`（Media3 MediaSessionService），服务持有播放器、授权请求、临时 CookieJar、续播保存与定时暂停。应用退到后台继续播放，通过系统媒体通知控制。开始授权时先显示前台媒体通知，避免等待授权期间锁屏后无法获取 Android 15+ 音频焦点；取得播放源后交由 Media3 管理播放通知。明确关闭小窗、替换视频或停止服务会取消请求并释放资源，HLS 主列表、子列表、分片和密钥仍共享原会话 CookieJar，不打印授权信息。

账号恢复尚未完成或遇到临时验证网络错误时，重挂界面复用已有会话；明确退出、账号失效、切换账号会替换凭据。同视频重新授权保留手动暂停意图；画质选择从实际播放器恢复。观看历史只在真实开始播放后写入，服务无界面时也会记录。

界面：底栏媒体库改为设置，移除媒体库页面与账号弹层入口；首页去掉标题下的“首页 · 最近投稿”；头像弹层仅显示登录卡片，“已登录”在头像同行右侧绿色居中，删除卡片底部凭据保存文案。设置不再放登录卡片；关于页直接渲染应用真正的 launcher 图标。实际项目目录更名为 `projects/Niconeko`，原路径作为兼容符号链接；安装包标识与本机存储标识保持可升级。

本地 Google Maven 对新增依赖返回 404。仅在仓库外的构建 init script 中为 `media3-session`、`androidx.media:media` 和 `lifecycle-service` 添加 Aliyun Google 镜像，下载相同发布版本；未修改项目默认仓库和 TLS 校验。仍使用仓库外 Termux JDK 21 / SDK 37.1 / ARM64 aapt2 运行三个标准任务。

本轮最终执行 `testDebugUnitTest lintDebug assembleDebug` 全部成功；Lint 0 错误 / 0 致命错误 / 21 条建议，未关闭检查。19 个测试套件、115 个单测，0 失败 / 错误 / 跳过。其中新增 9 项会话所有权测试，覆盖暂停重挂、替换/释放顺序、账号隔离、重载、幂等关闭、创建失败与启动恢复。

- APK：`app/build/outputs/apk/debug/Niconeko-0.3.5-debug.apk`，19,000,813 字节（18.12 MiB）。
- `aapt2 dump badging`：名称 Niconeko，versionName 0.3.5，versionCode 9，包名 当时的应用安装标识；确认前台媒体播放和唤醒权限。
- SHA-256：`935a221b13d0a22eff03d1514bd39581bbfe036876b03117ef0101083604306c`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/lint-results-debug.html`。

本轮未重新探测视频或登录接口；此前接口成功不代表本轮 APK 真机播放验收。系统锁屏播放、通知暂停/继续、划掉任务后续播、通知重开、等待授权时切后台、后台定时暂停、全屏返回到小窗、切换账号以及耳机/音频焦点均待设备验证。

## 0.3.6 UP 主名字与账号关注

2026-12-08：首页/搜索卡片增加真实 UP 主昵称；详情顶部增加头像、名字与关注按钮。Snapshot 只提供编号，应用使用公开用户资料补全；排行榜保留服务返回的 owner，旧视频与频道通过 watch 公开元数据补全。动态 actor 不直接视为视频投稿者，避免把关注操作指向错误的人。资料请求单并发、256 项有界缓存，离开可见区域取消，失败可重试，不参与播放器会话 key。

关注使用 Niconico 当前账号的真实 GET / POST / DELETE 接口，不建立本机关注列表。未登录显示登录入口，状态未知先查询；请求中禁用重复操作，收到服务成功确认才更新。账号/视频切换和小窗收起取消请求，迟到响应不更新新的身份；关注变化或结果不确定时刷新动态缓存，已显示动态页同时刷新。POST/DELETE 请求体标为 one-shot，防止 OkHttp 在 HTTP 503 / Retry-After: 0 时自动重送。频道名称与头像可显示，频道关注此版暂未接入。

实际联网：使用本轮编译生产 `CreatorRepository` 默认 OkHttp 客户端，普通用户身份、旧视频缺身份、地区受限频道公开资料三个用例均返回真实名字和头像；并非仅用另一个探针模拟请求。未带 Cookie 的真实关注状态查询返回 HTTP 401。没有有效账号，未执行真实关注/取消关注写入；没有完成最终 APK 的 Android 界面或登录后关注验收。详见 [UP 主资料](CREATOR_PROTOCOL.md) 与 [账号关注协议](FOLLOW_PROTOCOL.md)。

本轮最终执行 `./gradlew testDebugUnitTest lintDebug assembleDebug`，三个任务全部成功（仍使用仓库外 Termux 构建环境与已有依赖镜像 init script）：

- 22 个测试套件，144 项单测，0 失败 / 错误 / 跳过；新增 29 项覆盖元数据、身份兼容、缓存、关注协议、取消及迟到响应。
- Lint：0 错误 / 0 致命错误 / 21 条建议，未禁用检查。
- APK：`app/build/outputs/apk/debug/Niconeko-0.3.6-debug.apk`（同内容标准产物 `app-debug.apk`），19,118,029 字节（18.23 MiB）；versionName 0.3.6，versionCode 10。
- SHA-256：`8ddf1d6c177e88f380121789301ede8cef39f3585f15dc787d940890be3ed043`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/lint-results-debug.html`。

待设备验证：有效账号关注/取消关注、重开后的状态、动态更新、长昵称/字体缩放显示，以及播放中关注、登录、切账号和小窗/PiP 交叉操作。

## 0.3.6 首页、账号卡片与动态菜单调整

2026-12-08：首页筛选入口改用与分类标签一致的圆角矩形 Chip。账号卡片移除“验证登录”，将“更新登录”改为“更新Cookies”，与“退出登录”使用同排等宽的相同按钮。动态页顶部仅保留搜索，卡片的收藏和稍后再看收进右上角三点菜单，已选状态提供取消收藏和移出稍后再看。

使用现有仓库外 Termux JDK 21 / SDK 37.1 / ARM64 aapt2 和依赖镜像 init script，实际执行 `./gradlew testDebugUnitTest lintDebug assembleDebug` 成功：

- Kotlin 编译和 APK 打包通过，22 个测试套件、144 项单元测试通过，0 失败 / 错误 / 跳过。
- Lint 0 错误 / 0 致命错误 / 21 条建议。
- APK：`app/build/outputs/apk/debug/Niconeko-0.3.6-debug.apk`（同内容标准产物 `app-debug.apk`），19,118,029 字节（18.23 MiB），版本 0.3.6 / versionCode 10。
- SHA-256：`9f9636c5e02759f32f0120676bd905ba84403da6e4f3795ee08c3d2c17872616`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/lint-results-debug.html`。

菜单回调、稳定卡片 key 和账号操作布局已做源码复核。真机点击菜单、字体缩放及有效账号下更新 Cookie、退出登录仍待设备验收。

## 0.3.6 刷新、UP 主个人主页与画质记忆

2026-12-08：主页/搜索、排行榜和动态使用一份下拉刷新动画，移除页面内重复的加载圆圈。账号头像入口仅在首页右上角显示。详情 UP 主头像/名字及有真实身份的动态作者可进入 Compose 个人主页，显示真实资料、简介、可选粉丝数与公开投稿，支持分页、打开视频、收藏/稍后再看与账号关注。进入主页将当前视频收为底部小窗，保留同一播放会话；直接返回可恢复原视频，打开另一视频后返回个人主页。

画质上限保存到本机 `playback/max_video_height`，自动模式为 `0`，服务创建播放器时恢复，跨视频与重启有效。选择画质作用于当前播放器。播放设置移除“视频操作”“自动进入画中画”和“进入画中画”，清理相关视频操作弹层与帮助状态，自动进入画中画设为关闭，手动画中画从播放器工具栏进入。

用户资料与投稿公开接口均返回 HTTP 200。使用编译后的生产 `CreatorProfileRepository` 默认客户端，用户 `4` 返回昵称「中の」、头像、简介与 11,212 粉丝；投稿解析得到 19 条，服务总数 19，身份全部匹配、ID 无重复。资料/投稿取消、迟到响应、分页失败重试、过滤后继续加载和页码上限均有边界处理。频道显示已知真实资料，投稿与关注暂未接入。

最终使用现有仓库外 Termux 构建环境执行 `./gradlew testDebugUnitTest lintDebug assembleDebug` 全部成功：

- Kotlin 编译、Android 资源链接与 APK 打包通过。
- 25 个测试套件、167 项单测，0 失败 / 错误 / 跳过。新增 23 项覆盖画质偏好恢复/损坏值、公开主页协议、身份区分、分页、取消、迟到响应和资料独立重试。
- Lint 0 错误 / 0 致命错误 / 21 条建议。
- APK：`app/build/outputs/apk/debug/Niconeko-0.3.6-debug.apk`（同内容标准产物 `app-debug.apk`），19,174,270 字节（18.29 MiB），版本 0.3.6 / versionCode 10。
- SHA-256：`0a99c5b37d4a62099cc06ad09e72fa9c5f5348a5de9a76ecff1f46e1c1b4dbbb`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/lint-results-debug.html`。

以上包含生产公开接口解析、编译、单元测试和静态检查。最终 APK 的刷新动画、主页返回/播放小窗、字体缩放、有效账号关注，以及跨视频/重启画质和系统画中画仍待真机验收。

## 0.3.7 发送弹幕、点赞与账号列表

2026-12-09：底栏为首页、排行榜、动态、我的；账号卡、收藏、稍后再看与设置均在“我的”，子页返回我的，浏览账号列表时保留原播放小窗。

- 详情点赞/取消点赞、官方稍后再看添加/移除、多收藏夹选择/移出及新建私密收藏夹均接真实官方接口。“我的”读取官方收藏夹与稍后再看内容，按原始服务分页加载，已删除、未公开或无有效资料的条目显示限制提示，不造卡片或播放量。旧本机收藏保留在磁盘，不冒充官方状态，不自动迁移或上传。
- 点赞、稍后再看与收藏分别查询；某个列表无法完整读取不覆盖其他已确认的操作状态。写入得到服务确认后更新；失败或取消使状态未知，下一次操作先查询，结果不确定时刷新账号列表。账号、视频、收藏夹或页面切换会取消请求并隔离迟到响应；后台取消请求，回前台重读。
- 播放器右上角更多菜单增加发送弹幕，默认匿名滚动弹幕。打开输入框时固定发送时刻，不修改播放、暂停或跳转意图；失败保留草稿和时刻，官方确认后回显，并与并行弹幕读取合并。切视频、切账号、小窗、PiP、后台和释放时取消发送。客户端正文限制为 75 个 Unicode 码点，不截断或翻译输入；服务端账号、视频、内容和频率限制仍有效。
- 所有账号写入禁用自动重试、重定向和请求体重放；读取、授权凭证与最终写入都有取消检查，Cookie 仅发往官方 HTTPS 域，HLS 临时会话没有被替换。不输出签名 URL、Cookie、post key 或原始服务错误正文。

最终使用仓库外 Termux JDK 21 / SDK 37.1 / ARM64 aapt2 与既有依赖镜像 init script 执行 `./gradlew testDebugUnitTest lintDebug assembleDebug`，全部成功：

- Kotlin 编译、Android 资源链接、APK 打包通过；31 个测试套件、234 项单测，0 失败 / 错误 / 跳过。新增 67 项覆盖真实端点/方法/form、官方条目编号、分页、隐藏项的已确认/未知区别、独立状态、Unicode输入、禁止重放、取消、迟到响应、账号隔离和发送时刻。
- Lint 0 错误 / 0 致命错误 / 21 条建议，未禁用检查。
- APK：`app/build/outputs/apk/debug/Niconeko-0.3.7-debug.apk`，19,314,699 字节（18.42 MiB），与标准 `app-debug.apk` 内容相同；aapt2 确认包名 当时的应用安装标识，versionName 0.3.7 / versionCode 11；ZIP 所有条目 CRC 校验通过。
- SHA-256：`5107f9c489a08671b0d9b85e2e930b68bf76c3b698ff0b98d5b0d178d1b55fa2`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/lint-results-debug.html`。

本轮真实只读探测：游客 `sm9` watch 返回 200 并给出默认 main 发送线程；未登录获取发送 post key 返回 401；未登录点赞查询、稍后再看及收藏夹目录请求均返回 401 / UNAUTHORIZED。该结果验证接口和登录限制，未执行有效账号 POST / DELETE。协议及固定源码依据见 [发送弹幕](COMMENT_PROTOCOL.md) 与 [视频账号操作](VIDEO_ACTIONS_PROTOCOL.md)。

本轮没有有效个人账号，没有完成最终 APK 的真机账号写入或播放交互验收。待验证：点赞/取消、弹幕成功发送及刷新回显、多收藏夹及稍后再看在官方账号中的持久状态、会员/容量/禁言限制、输入键盘与暂停/跳转、切账号/后台/PiP取消、我的子页返回及列表小窗交互。模拟协议、单元测试、编译和只读接口成功均不能代替这些验收。

## 0.3.8 原生直播、首页整理与安装标识

2026-12-09：主页增加视频 / 直播切换，移除“继续观看”卡片及其 UI 引用；视频历史与续播存储逻辑保留。四项底栏仍为首页、排行榜、动态、我的，收藏、稍后再看和设置仍从我的进入。

直播使用官方游客推荐和正在直播搜索，支持 lv 编号 / 官方链接输入直达、刷新、搜索分页、真实主播 / 标题和可空观看计数。自由关键词仅去除首尾空格，不改写为日文。推荐单批返回，不造下一页；搜索保留原始页号 / 总数，取消和迟到响应不覆盖当前结果。

原生观看经 HTTP 获取实际节目元数据、WSS 取得观看席位与 HLS 地址，再交给现有 Media3 媒体服务。HTTP、观看连接和 HLS 主列表 / 子列表 / 分片 / 密钥共享同一临时 CookieJar；收到席位间隔定时保活，ping 回复 pong；终止、断线、权限错误、请求取消和关闭会释放观看连接，不记录签名或授权 Cookie。结束先于授权时不会被迟到流地址恢复成成功。

直播复用同一播放器的小窗、全屏、后台媒体通知、定时暂停和画中画，固定正常速度、关闭视频续播进度与循环；暂停、回到直播、亮度 / 音量及画面比例可用。回到直播只定位到当前默认直播位置，不把暂停改为播放。直播手势、进度条和 MediaSession 控制器均限制视频跳转 / 倍速 / 循环命令；直播不调用视频点赞 / 收藏 / 稍后再看 / 发弹幕接口。直播弹幕与时光机回放暂未接入，界面有明确说明。

源码 namespace、Kotlin package、目录、安装包标识和本机存储名称统一为 `io.ericlee.niconeko` / Niconeko，旧工程标识已从当前源码和构建配置清理。按用户指定，新标识作为独立应用安装；旧应用的本机数据仍保留在旧应用，不能自动继承 Cookie、历史和偏好；官方账号收藏 / 稍后再看可重新登录后读取。历史验证段落保留当时结果，但不再列出旧安装标识，避免误认为是当前标识。

实际使用仓库外 Termux JDK 21 / SDK 37.1 / ARM64 aapt2 与既有依赖镜像 init script，执行 `clean testDebugUnitTest lintDebug assembleDebug`，全部成功：

- Kotlin 编译、Android 资源链接、APK 打包通过；35 个测试套件、268 项单测，0 失败 / 错误 / 跳过。新增 34 项覆盖直播发现 / 搜索字段、真实分页、错误枚举、取消与迟到响应、观看授权、WSS / HLS / Cookie 边界、权限和节目状态、席位间隔、终止与关闭，以及直播手势 / 倍速和官方链接。
- Lint：0 错误 / 0 致命错误 / 21 条建议，未禁用检查。
- APK：`app/build/outputs/apk/debug/Niconeko-0.3.8-debug.apk`，19,377,822 字节（18.48 MiB），与标准 `app-debug.apk` 内容相同。
- aapt2 确认显示名 Niconeko、包名 `io.ericlee.niconeko`，versionName 0.3.8 / versionCode 12，minSdk 26 / targetSdk 37；ZIP 全部 CRC 校验通过；所有 DEX 中不含旧工程名称。
- SHA-256：`360bccea88c1f33d43d725fc62d9b1b394f155a2a49e610b05a007248503f21a`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html` 与 `app/build/reports/lint-results-debug.html`。

本轮真实只读接口探测成功：官方游客推荐 HTTP 200（当次 50 项），音乐 / 游戏正在直播搜索 HTTP 200，游戏第 1 / 2 / 3 页实际各 50 项；`lv351972274` watch 返回 ON_AIR / canWatch，WSS 授权成功，HLS 主 / 子列表均 200，带正式子协议的观看连接保留约 35 秒并成功处理一次应用层 ping。数量和直播状态随时间变化；未发送真实直播评论。协议、字段依据与探针范围见 [直播发现 / 搜索](LIVE_DISCOVERY_PROTOCOL.md) 和 [原生直播播放](LIVE_PLAYBACK_PROTOCOL.md)。

本轮尚未完成最终 APK 的 Android 真机直播解码 / 连续观看、小窗 / PiP / 后台、暂停与回到直播、节目结束 / 席位切换、账号权限、通知命令和独立应用安装验收。接口连通、授权成功、单元测试与编译通过不等同真机播放已验收。

## 0.3.10 直播持续播放、自动恢复与界面收尾

2026-12-09：完成标题下居中的视频 / 直播切换、复用搜索样式、排行榜移除“查看原文”、动态视频竖向三点菜单，以及真实收藏夹删除。删除通过真实 DELETE 与同账号目录确认后更新；无有效个人账号，未实际删除个人账号数据。

直播握手修复之后，按用户“任意直播两分钟左右”的反馈进行 Android 15 原生 Media3 长测，捕获预加载分片 `BadPaddingException`；定位到未来分片正式发布时更新加密信息，而旧加载任务按预加载密钥重试。生产 parser 仅忽略 AES-128 下 TYPE=PART 的 PRELOAD-HINT，保留已发布 PART 与真实 KEY / IV / URI。去掉猜测“播放授权可能已过期”的文案。

播放服务新增串行 1 / 2 / 4 秒、最多三次的自动恢复，连续真实播放三分钟才重置预算。同一播放器换用新席位的 HLS 工厂与 CookieJar，保留当前暂停及定时暂停意图；权限、已结束、证书和解码错误终止。后续真实 stream 的 URI / Cookie 更新生效，旧代与取消后的响应隔离。官方 JS getStream 实际调用返回 error，未加入未经确认的定时刷新接口。

真实 Android 视频解码：lv351974501、lv351974681 各在首帧后持续约 185 秒，分别输出 5,539 / 5,527 帧，无加载或解密错误；lv351974150 越过两分钟后自然结束，watch 确认 ENDED，输出 4,493 帧。探针使用生产观看与 parser、同一 Media3 和硬件视频 renderer；为适应独立 app_process 的 Settings provider 限制，探针没有音频 renderer，生产音频实现未修改。关闭后播放器和观看资源释放成功。详细证据见 [故障调查](LIVE_INVESTIGATION.md)。

标准 `./gradlew testDebugUnitTest lintDebug assembleDebug`（仓库外 Termux JDK / SDK / 依赖镜像配置）全部通过：

- 41 个套件、312 项单测，0 失败 / 错误 / 跳过；包含预加载加密切换、真实 stream 更新、终止 / TLS 限制、恢复合并 / 退避 / 耗尽 / 稳定预算 / 暂停 / 取消边界。
- Lint 0 错误 / 0 致命错误 / 22 warnings，未禁用检查；Kotlin 编译和 APK 打包成功。
- APK：`app/build/outputs/apk/debug/Niconeko-0.3.10-debug.apk`，19,410,582 字节（18.51 MiB），与标准 app-debug.apk 一致；aapt2 确認包名 `io.ericlee.niconeko`、显示名 Niconeko、版本 0.3.10 / versionCode 14；ZIP CRC 校验通过，DEX 中无旧工程名称，包含新 parser 和 recovery。
- SHA-256：`7bc0b9f2b6e4a6170c2ec564cbcb2ba6e45e034b314fd8e895be2a4f898e3f50`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/lint-results-debug.html`。

已覆盖真实协议、原生视频解码和超过反馈故障点的持续播放。完整 APK 的音频、后台 / PiP、网络切换、恢复期间通知栏操作及有效账号写入仍需设备交互验收，不能以这些已通过的独立探针代替。

## 直播搜索与账号界面精简

2026-12-09：移除直播搜索框下的“推荐直播”“编号 / 链接”入口与第二个输入框，顶部单一搜索框使用键盘搜索键提交，合法 lv 编号 / 官方链接直达原生播放器，普通关键词沿用真实搜索，空输入读取游客推荐。直播搜索框移除右侧箭头，视频搜索页保留原有按钮。我的收藏、稍后再看、设置入口移除描述与右箭头；Cookie 登录 / 更新弹窗仅保留 Session Cookie 输入框、取消与验证并登录，保留字段错误、验证中反馈、取消与成功关闭；视频卡片右下菜单改为竖向三点。

使用现有仓库外 Termux JDK 21 / SDK 37.1 / ARM64 aapt2 与依赖镜像 init script，实际执行 `./gradlew testDebugUnitTest lintDebug assembleDebug`，全部成功：

- Kotlin 编译、Android 资源链接与 APK 打包通过。
- 41 个套件、312 项单测，0 失败 / 错误 / 跳过；沿用已有官方链接解析、自由关键词、取消与账号验证边界测试，本轮未修改协议、分页或持久化实现。
- Lint：0 错误 / 0 致命错误 / 22 条建议，未禁用检查。
- APK：`app/build/outputs/apk/debug/app-debug.apk`，19,642,658 字节，版本仍为 0.3.10 / versionCode 14；ZIP CRC 校验通过。
- SHA-256：`f3a4d78eb2a72b9b59ffc7867205000d0dab4122fe89c5f65bf952468497e5fd`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html` 与 `app/build/reports/lint-results-debug.html`。

本轮完成源码复核、编译、单元测试和静态检查，未重新探测真实接口或完成最终 APK 的真机界面 / 播放验收。待设备验证：键盘提交关键词 / 编号 / 官方链接、紧凑 Cookie 弹窗与字体缩放、有效 Cookie 验证与取消、视频卡片菜单点击。

## 首页分类、收藏夹新建与直播 UP 主入口

2026-12-09：移除首页“视频”分类标签下的“查看原文”按钮；首页分类按全局自动翻译开关显示，搜索页保留原文切换。

新建收藏夹不再因成功响应缺少可识别的创建字段而跳过刷新：同账号读取创建前后目录，确认唯一新增、名称匹配的私密夹；返回创建编号时还须匹配。目录延迟时最多重读三次，仅等待 250 / 500 毫秒，不重复 POST。确认后自动刷新弹层及真实视频成员关系；若创建已确认但列表读取失败，明确提示“收藏夹已创建，但列表读取失败”，避免误以为需要再次创建。既有同名、多新增同名、权限错误、目录失败与取消不能成为本机成功。

直播推荐、搜索和 watch 的真实主播身份传至详情，复用视频的 UP 主面板、账号关注 / 取消关注及原生个人主页路由；编号 / 链接直达可在元数据返回后补齐身份。社区和当前观看者编号不充当主播，频道可查看资料，但频道关注仍提示未接入。元数据更新不改变播放器 key 或观看会话；进入主页沿用小窗，返回可展开。

实际使用仓库外 Termux JDK 21 / SDK 37.1 / ARM64 aapt2 与现有依赖镜像 init script 执行 `./gradlew testDebugUnitTest lintDebug assembleDebug`，全部成功：

- 42 个套件、334 项单测，0 失败 / 错误 / 跳过；新增 22 项，覆盖新建确认、延迟、歧义、单次写入、取消 / 切账号，以及直播用户 / 频道身份与共享元数据传递。真实 repository + controller 回归测试确认创建成功后弹层自动更新，无需手动重读。
- Lint：0 错误 / 0 致命错误 / 22 条建议；Kotlin 编译、资源链接及 APK 打包成功，未禁用检查。
- APK：`app/build/outputs/apk/debug/app-debug.apk`，19,723,164 字节（18.81 MiB），版本仍为 0.3.10 / versionCode 14；aapt2 确认包名 `io.ericlee.niconeko`、显示名 Niconeko、minSdk 26 / targetSdk 37，ZIP CRC 校验通过。
- SHA-256：`bbd148a2a3a7afd735f1a5a5f29327d7283005530797dcc4618be34b43631286`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html` 与 `app/build/reports/lint-results-debug.html`。

真实无 Cookie 只读核验：直播推荐、`音楽` 搜索、用户 `lv351974869` 与频道 `lv351951177` 的 watch 均 HTTP 200，已核对主播与频道字段。未取得用户创建收藏夹的实际响应体，不能确认具体变化字段；目录确认修复及自动刷新由网络层与控制器回归测试验证。本轮没有有效个人账号，未执行真实收藏夹创建、关注写入或最终 APK 的界面 / 播放长测，仍需设备验收。协议细节见 [视频账号操作](VIDEO_ACTIONS_PROTOCOL.md)、[直播发现](LIVE_DISCOVERY_PROTOCOL.md) 与 [直播播放](LIVE_PLAYBACK_PROTOCOL.md)。

## 待设备验证

- 有效邮箱密码登录、官方人机验证、邮箱 / 验证器验证码、设备 Keystore、重启恢复、账号切换/退出、会话过期、真实关注动态与登录权限播放。
- 四项导航、头像弹层、官方分区全局翻译、搜索分区原文切换及返回后的滚动位置。
- 有效账号新建收藏夹自动更新、弱网提示与重读；直播 UP 主主页 / 返回小窗、登录后关注 / 取消关注与账号切换。
- 真机连续播放、跳转、清晰度切换、离开应用后的续播及暂停状态保持。
- 横竖屏切换、返回、PiP 进入/退出及系统音频焦点。
- 左右亮度/音量、横向定位、锁定/解锁、长按临时倍速与进度条手势冲突。
- 不同字体缩放、TalkBack、大屏与深浅色界面。
- 全局翻译开关、分区原文切换、弱网失败重试、快速滚动/返回后状态。
- 地区受限、付费、已删除视频的服务端错误提示。

接口探测不能替代上述设备测试，也尚无与官方客户端的启动速度、功耗或卡顿率对比数据。


## 官方观看记录与登录推荐（2026-12-10）

本轮在 0.3.10 代码上完成：删除 `LocalLibrary`、本地媒体库操作及服务/界面两处观看记录写入，旧 `history` 键直接删除，不作迁移。设置与搜索历史由独立 `AppPreferences` 保存，播放器本地续播位置继续使用原播放器偏好。底栏“我的”内新增“观看记录”，位于“收藏”之前，只显示真实列表、观看时间及必要状态。

观看记录接入当前官方 `GET /v2/users/me/watch/history?selectContentType=long&limit=10` 与服务端游标；登录视频首页使用官方推荐 BFF，按官网行为每次展示同一批次的 25 条；登录直播推荐改用 `live_top/v=1`，游客保持 `live_top_guest/v=2`。账号 Cookie 在启动协程前冻结，响应状态原子携带所属账号 revision，账号变化时清空并阻止迟到数据；页面退出和后台暂停会取消请求，返回时按当前页面恢复。推荐没有套用未经确认的网络分页参数，也没有登录失败后回退游客结果。

公开接口和生产编译类验证（无有效账号）：

| 对象 | 本轮实际结果 |
| --- | --- |
| 官方视频历史 `v2 / long / limit=10` | HTTP 401 / UNAUTHORIZED |
| 官方推荐页 `responseType=json / Accept: */*` | HTTP 200，95 个真实项；`application/json` 对照请求为 406 |
| 官方直播推荐游客配方 | HTTP 200，50 个真实项 |
| 官方直播推荐登录配方、未携带 Cookie | HTTP 403 / FORBIDDEN |
| 与 APK 相同的 `parseRecommendations` 编译类解析公开推荐 JSON | 95 个视频，未知计数 0，有效投稿者 95；要求登录解析同份游客响应时明确拒绝 |
| 与 APK 相同的 `parseWatchHistoryPage` 编译类解析官方 401 JSON | `requiresLogin=true`，中文登录失效提示 |

协议与当前官方源码依据见 [观看记录](WATCH_HISTORY_PROTOCOL.md)、[视频推荐](RECOMMENDATIONS_PROTOCOL.md) 和 [直播发现](LIVE_DISCOVERY_PROTOCOL.md)。生产类解析探针位于仓库外，没有读取真实凭据或写入账号；这与接口成功、单测及真机验收分别记录。

本轮未持有有效账号，尚未验收登录后历史成功读取、个性化推荐或新页面真机交互。未接入应用播放写回官方历史、官方进度同步或直播官方观看记录；没有构造未经核实的写接口。读取官方历史不保证 Niconeko 内播放已写入该列表。


本轮最终自动检查：

- 在仓库外恢复 Termux JDK 21、SDK 37.1、Gradle 9.7 与原生 ARM64 aapt2；通过外部构建脚本和依赖镜像 init script 实际执行 `./gradlew testDebugUnitTest lintDebug assembleDebug`，三个任务全部成功。首次空缓存构建耗时 16 分 52 秒，未修改项目默认仓库或应用 TLS 验证。
- 48 个测试套件、382 项单测，0 失败、0 错误、0 跳过。覆盖真实协议参数、Cookie 固定/响应隔离、账号状态归属、迟到响应、取消后恢复、历史游标/失败重试/分页上限、推荐 25 条分批，以及旧记录丢弃和独立设置/搜索持久化。
- Kotlin / Java 编译、资源处理、Debug APK 打包通过；Android Lint 0 错误、0 致命错误、22 条建议，未禁用规则。
- APK：`app/build/outputs/apk/debug/app-debug.apk`，19,476,138 字节（18.57 MiB）；ZIP 完整性检查通过，`aapt2 dump badging` 核实名称 Niconeko、包名 `io.ericlee.niconeko`、versionName 0.3.10、versionCode 14。
- SHA-256：`1b7f45dde80e117b3bace5e04e94f01991d0197597d603826eba54473db3475c`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/lint-results-debug.html`；`git diff --check` 通过。

以上为编译、JVM 行为/协议解析、静态检查和 APK 资源核对；本轮未安装或完成最终 APK 的真机播放及真实账号验收。


## 邮箱密码登录（2026-12-10）

登录方式改为原生邮箱、密码输入，接入当前官方密码 API、Turnstile 人机验证和邮箱 / TOTP 六位验证码；已登录入口为“切换账号”。界面只保留必要输入、验证控件、操作及中文错误，无登录教程或迁移说明。旧 Cookie 导入与请求头解析删除，旧 `encrypted_session` 直接丢弃；新会话使用独立存储字段、Keystore key、AAD 和版本 2 密文，不迁移旧登录。

官方旧密码端点实测 404，当前密码端点无 Turnstile token 时实测 403 / FORBIDDEN。官网现行 JS 核对了密码 / MFA 的字段、headers、响应模型及验证控件参数，详见 [账号协议](ACCOUNT_PROTOCOL.md)。人机验证使用独立 WebView 控件，不加载账号表单、不接收邮箱或密码；Media3 原生播放器保持原实现。控件包含失败、设备不支持、过期和 45 秒超时重试，关闭释放消息端口与 WebView。原生请求禁止自动重试密码 / 验证码 POST，可信跳转有上限，Cookie 只在仍有效的响应完成后提交到临时容器。

使用仓库外 Termux JDK 21 / SDK 37.1 / ARM64 aapt2 与原依赖镜像实际执行：

```sh
/data/data/com.termux/files/home/tmp/nicoflow-tooling/build-niconeko.sh \
  -I /data/data/com.termux/files/home/tmp/nicoflow-tooling/media-session-repository.init.gradle \
  testDebugUnitTest lintDebug assembleDebug
```

该脚本调用仓库 `./gradlew`，最终三个任务全部成功，耗时 3 分 19 秒：

- 49 个套件、400 项单测，0 失败、0 错误、0 跳过；本轮新增 18 项，覆盖官方初始化 Cookie、邮箱与密码字段保真、MFA 两种类型与错码重试、后台取消后继续验证、释放与迟到响应隔离、跳转限制、拒绝伪成功、禁止 POST 自动重试、失效与普通 HTML 403 区分、旧密文丢弃、新密文恢复及验证成功后持久化。
- Kotlin / Java 编译、资源处理与 Debug APK 打包通过。Lint 0 错误、0 致命错误、26 条建议，未禁用检查；新增验证控件的 JavaScript 启用建议已复核，仅用于官方 Turnstile，资源域、消息端口与生命周期受到限制。
- APK：`app/build/outputs/apk/debug/app-debug.apk`，20,063,972 字节（19.13 MiB）；ZIP CRC 完整性检查通过，aapt2 核实名称 Niconeko、包名 `io.ericlee.niconeko`、versionName 0.3.10 / versionCode 14、minSdk 26 / targetSdk 37。
- SHA-256：`7cb7870b292dd8530a6921efe3f43266359f6760f0efe25933bd3325c5cf1051`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/lint-results-debug.html`；最终 `git diff --check` 通过。

本轮完成真实接口未授权探测、官方源码核对、TLS MockWebServer 协议边界、JVM 状态 / 加密测试和最终 APK 编译 / 静态检查。没有有效账号，未完成设备上的 Turnstile 验证、真实账号成功登录 / Set-Cookie、邮箱 / 验证器验证码或登录后播放与写入验收；也未重新进行最终 APK 的真机播放长测。编译和单测通过不等同这些真机行为已经验证。


## 人机验证加载修复（2026-12-10）

用户反馈打开登录弹窗后即显示验证失败，尚未提交邮箱密码。确认旧验证 WebView 资源规则与官方当前内容存在冲突：只允许精确 `challenges.cloudflare.com`，拒绝内部 `about:blank` / `about:srcdoc`，关闭第三方 Cookie；官方当前首级 iframe 的 CSP 还使用多个挑战和兼容性探测域。没有浏览器请求轨迹，不能把其中某个请求断言为本次设备失败的唯一根因。

实际只读证据：官方 `api.js` 生成的首级 `turnstile/f/...` iframe 请求 HTTP 200，正文 663,070 字节，其 CSP 明确列出 `hagen.challenges.cloudflare.com`、`brunhild.challenges.cloudflare.com`、算法探测挑战子域、`dnstest.dev`、`ca1.cloudflarecaptcha.com` 和 `ca2.cloudflarecaptcha.com`；包含内部 blob 框架 / worker。官方 [移动集成](https://developers.cloudflare.com/turnstile/get-started/mobile-implementation/) 也要求允许内部空白框架，并建议支持 Cookie 与存储。未执行挑战、未取得验证 token、未读取任何账号凭据。

修复允许上述 HTTPS 官方挑战域、严格挑战子域与精确探测域，内部 about / 可信 origin 的 blob 仅对子框架开放；第三方 Cookie 仅在验证控件启用。所有顶层导航、非 HTTPS 网络、文件 / content / 任意外域仍禁止。TLS 错误始终取消连接：仅主脚本和实际首级 `f/if` iframe 的失败立即提示，可选能力探测失败交给官方控件判断。CSP 脚本 nonce 保持一致，显式设置 base / history URL，消息端口只发至固定官方 origin，取消对回调 URL 字符串的依赖。

界面仍仅显示必要状态和操作。错误区分环境、网络、HTTP、证书、脚本、超时及官方挑战码；只允许有界纯数字码进入中文错误，不回显脚本异常、URL、Cookie 或 token。

使用原仓库外 Termux JDK / SDK / ARM64 aapt2 与依赖镜像运行 `./gradlew testDebugUnitTest lintDebug assembleDebug`，最终源码检查全部通过，耗时 3 分 37 秒：

- 50 个套件、410 项单测，0 失败、0 错误、0 跳过；新增 10 项资源 / 错误边界测试，覆盖实际官方域、伪后缀、内部框架、blob 来源、所有主页面导航拒绝、`f/if` 首级路径、能力探测与关键资源区分、错误码分类及凭据隐私边界。
- Kotlin 编译和 Debug APK 打包成功；Lint 0 错误、0 致命错误、26 条建议，未禁用检查。
- APK：`app/build/outputs/apk/debug/app-debug.apk` 与同内容 `Niconeko-0.3.10-verification-fix-debug.apk`，20,064,203 字节（19.13 MiB）；ZIP CRC 完整性校验通过。已核对打包 DEX 包含新增策略、探测域和最终 `f|if` 路径匹配。
- SHA-256：`c925b5fb62e606fb2fd78ff5aaa182d21cd91e2dde10b234006f10522b142bed`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/lint-results-debug.html`；最终 `git diff --check` 通过。

本地 Android 15 的已选 WebView 为 158.0.8127.92，组件存在。独立 `app_process` 能读取 provider / UA，但无法访问需要正常 Activity 宿主的 Settings provider，因此没有运行到真实控件加载；该宿主限制不算用户故障证据。未安装额外探针应用，未完成本 APK 在正常 Activity 中的验证码或有效账号登录实测，不能把上述编译、单测与公开 iframe HTTP 200 当作真实人机验证已通过。


## 直接加载官方登录页（2026-12-10）

按用户要求删除自建 Turnstile HTML、验证码消息桥、原生密码 / MFA 登录服务及对应测试，改为独立 `AccountLoginActivity` 直接加载官方 `https://account.nicovideo.jp/login?site=niconico`。邮箱密码、人机验证、二次验证由官网原始页面完成，不注入 JavaScript、不读取密码表单。根页面保留重复启动保护，页面只增加中文登录标题、关闭及必要加载 / 错误 / 重试，播放器仍为原生 Media3。

官网入口只读 GET 实际 HTTP 303 到同域 SPA，SPA 与网站首页 HTTP 200；当前允许主页面跳转为精确 `account.nicovideo.jp` / `www.nicovideo.jp` / `api.id.nicovideo.jp` 的 HTTPS 默认端口。子资源由官网正常加载，允许 HTTPS 与内嵌 about / blob / data，禁止文件、content、明文与任意外域主页面。无自建挑战、验证码绕过或网页登录 API 参数构造。

每次登录清空本应用 WebView 的旧 Cookie 后才加载官网；实际浏览器会话只经内存一次性槽和非敏感 attemptId 交接，Intent / Bundle 不包含凭据。结束前先销毁网页再等待 Cookie 清理，失败可重试；去邮箱时只暂停，不丢官方 MFA 页面。会话再由原生官方资料接口验证，且加密保存成功后才激活账号。旧 Cookie 导入和旧密文不迁移，版本 2 新会话存储继续使用。

实际使用同一仓库外 Termux JDK 21 / SDK 37.1 / ARM64 aapt2 与依赖镜像执行 `./gradlew testDebugUnitTest lintDebug assembleDebug`，最终全部成功，耗时 4 分 31 秒：

- 50 个测试套件、407 项单测，0 失败、0 错误、0 跳过。移除自建密码 / 验证策略测试，新增 16 项官方页面 URL、唯一 Cookie 提取和交接 owner 测试，并更新账号仓库 23 项边界测试，覆盖账号隔离、迟到结果、身份更新、存储失败与旧格式丢弃。
- Kotlin 编译、资源处理及 Debug APK 打包通过；Lint 0 错误、0 致命错误、24 条警告及 1 条提示，未禁用检查。
- APK：`app/build/outputs/apk/debug/app-debug.apk` 与同内容 `Niconeko-0.3.10-official-login-debug.apk`，20,048,347 字节（19.12 MiB），ZIP CRC 完整性验证通过。aapt2 核实包名 `io.ericlee.niconeko`、versionName 0.3.10 / versionCode 14、minSdk 26 / targetSdk 37，最终资源表存在包 id 7f 和应用启动主题。
- 最终 APK DEX 包含新登录 Activity、一次性会话槽与官方入口，不含旧 CredentialLoginService、VerificationWidget、AccountVerificationKt 或 VerificationPolicy。
- SHA-256：`14c5e12d5480c7612ec098886980f92c664cceca7e67cb182db58bf6bf287ee5`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/lint-results-debug.html`；最终 `git diff --check` 通过。

尚未安装本 APK 或用有效账号完成官网 WebView、验证码、Cookie 成功回传、Keystore / 重启恢复及登录后播放验收。标准 Activity 解决了本实现对自建验证页与 Dialog 宿主的依赖，但没有用户异常栈，不能宣称此前“验证环境不可用”已被真机复现并定位为某个 Context 异常。以上公开 HTTP 行为、编译、JVM 边界和 APK 静态检查，与真实登录及播放验收分别记录。


## 首页刷新、纸风车与多账号会话（2026-12-10）

- 首页 `PullToRefreshBox` 与列表加载圆圈曾同时显示，移除列表圆圈后由 Material 3 显示唯一刷新指示器；底栏动态使用四叶纸风车原生矢量。
- “我的”改用无卡片背景的账号信息区，移除绿色“已登录”和登录说明，头像昵称右侧显示真实粉丝数、已关注数；未知数量显示“—”，真实失败可重试。账号面板提供保存账号列表、添加账号、退出当前账号。
- 多个官方登录会话与当前选择使用同一版本 3 AES/GCM 密文保存，按 UID 更新；已有官方版本 2 会话验证后升级，废弃的手工导入仍不迁移。切换重新验证身份，持久化成功后才激活；失败或关闭面板取消切换并保留当前身份。退出仅删除当前账号，其他保存账号仍可选择，写盘失败不清空当前账号状态。
- 当前会话失效或恢复时 UID 错配只删除当前保存项；统计与推荐、动态、收藏、历史、关注按账号变更清理旧状态，旧账号统计的迟到结果不能覆盖新账号。

真实公开数量接口 `GET https://nvapi.nicovideo.jp/v1/users/{userId}` 无 Cookie 实测：用户 `1` HTTP 200，`followerCount=1571`、`followeeCount=0`；用户 `4` HTTP 200，`followerCount=11213`、`followeeCount=90`。请求独立于登录验证，失败不使会话失效或阻断播放；未构造粉丝或关注列表。

使用原仓库外 Termux JDK 21 / SDK 37.1 / ARM64 aapt2 和依赖镜像运行仓库要求的 `./gradlew testDebugUnitTest lintDebug assembleDebug`，最终三个任务全部成功，耗时 3 分 50 秒：

- 53 个套件、438 项单测，0 失败、0 错误、0 跳过。新增多账号重启恢复、去重、切换失败/取消、写盘失败、退出保留其他账号、身份错配、v2 升级/加密篡改，以及统计字段/零值/未知值、Cookie 隔离、取消/迟到响应/账号 revision 隔离与失败重试。
- Kotlin / Java 编译、资源处理、APK 打包通过；Lint 0 错误、0 致命错误、24 条警告及 1 条提示，未禁用检查。首轮在新增统计控制器上遇到 Lint 内部 `AsyncExecutionService.getService` 异常，冻结源码后完整重跑成功。
- APK：`app/build/outputs/apk/debug/app-debug.apk` 与同内容 `Niconeko-0.3.10-multi-account-debug.apk`，20,058,292 字节（19.13 MiB），ZIP CRC 检查通过。aapt2 核实应用名 Niconeko、包名 `io.ericlee.niconeko`、versionName 0.3.10 / versionCode 14、targetSdk 37。
- SHA-256：`174ef0911767edd03e3734a3e299537016d1ab3e1432616bc3dc7c7283c9e16f`。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/lint-results-debug.html`；`git diff --check` 通过。

以上分别为公开统计接口成功、JVM 行为与加密测试、源码编译/静态检查及 APK 核对。未使用有效账号完成两个真实账号的登录、Keystore 设备重启恢复和切换验收；也未安装最终 APK 验收下拉刷新、账号区布局或重新进行真机播放长测。


## 卡片样式恢复与四叶轮调整（2026-12-10）

按后续反馈，动态图标仅保留四片旋转对称的直角叶轮，整体横平竖直，没有外框、方形背景、手柄或中心圆。“我的”与首页头像弹层均恢复原 `AccountCard`：24dp 圆角、surfaceContainerLow 背景、20dp 内边距、16dp 内容间距、64dp 头像；切换账号与退出登录恢复同排等宽 Material 3 实心 Button。真实粉丝/关注数量和多账号会话功能继续保留，切换账号通过独立选择面板完成，没有添加说明文案。

使用同一仓库外工具链运行 `./gradlew testDebugUnitTest lintDebug assembleDebug`，三个任务全部成功，耗时 3 分 9 秒。53 个套件、438 项单测通过，0 失败/错误/跳过；Lint 0 错误，24 条警告及 1 条提示；`git diff --check` 通过。

APK：`app/build/outputs/apk/debug/app-debug.apk` 与同内容 `Niconeko-0.3.10-style-fix-debug.apk`，20,063,214 字节（19.13 MiB），ZIP CRC 检查通过；SHA-256：`6f4183b4f26fde2da4b86fc83b0d7ef333211d74d79975dc16eab2141311d47d`。本轮为界面样式修改，没有新增协议或持久化行为；未安装最终 APK 验收界面，也未重新进行真实账号或播放长测。


## 消息通知、角标和系统提醒（2026-12-10）

“已关注”改为“关注”，粉丝与关注标签和 UID 共用同一 Row 的文字基线；原登录卡片、头像尺寸和实心按钮保留。“我的”新增消息通知入口，位于观看记录前，入口与底栏“我的”根据官方 bell 状态显示红点，不把重要通知数或已加载页数冒充全量未读数。消息页使用真实标题、正文、图片、时间与 read 状态，支持刷新、官方 nextUrl 分页、登录/失败重试；点击列表消息后经官方 PUT 确认才改变已读状态，相关视频、直播和用户主页走原生页面。

官方 CommonHeader 3.13.6 与 inform 当前脚本确认了 `api.oshirasebox.nicovideo.jp` 的 GET `/v1/bell`、GET `/v1/box?offset=0&importantOnly=false`、PUT `/v1/notifications/{id}/read?header=pc` 和 `data.nextUrl` 分页。无 Cookie 对前两接口实测 HTTP 401 / UNAUTHORIZED；没有使用有效账号读取消息或向真实账号写已读。固定请求会话，禁止重定向和响应 Cookie 保存；取消与账号 revision 使旧结果失效。协议来源及解析边界见 [消息通知协议](NOTIFICATIONS_PROTOCOL.md)。

系统消息通过 WorkManager 2.12.0 在有通知权限、联网且应用后台时按最小 15 分钟周期同步，首次建立历史基线，随后仅提醒新出现的未读消息。每账号去重记录有界，单次最多 5 条、系统保留最多 8 条；切换/退出取消旧任务和旧提醒。Worker 只读验证固定会话，并在投递前再核验当前加密保存的账号、会话和任务 epoch，避免后台验证覆盖多账号存储。Android 13+ 在进入消息页时首次请求通知权限，拒绝后应用内列表/角标仍可用；设置铃铛可打开系统通知设置。锁屏公开内容不含正文，系统通知点击只导航消息页；已读写由列表显式点击触发。

此功能是后台同步后的本机 Android 提醒，没有注册 Niconico 对本应用的远程推送，不称为官方实时推送；通知权限、系统后台调度和省电限制会影响实际时机。

消息通知代码最终使用同一仓库外 Termux JDK 21 / SDK 37.1 / ARM64 aapt2 和依赖镜像执行 `./gradlew testDebugUnitTest lintDebug assembleDebug`，三个任务全部成功，耗时 3 分 55 秒：

- 57 个套件、472 项单测通过，0 失败、0 错误、0 跳过。新增 34 项覆盖官方请求/已读/nextUrl/限制响应、通知状态的账号和 revision 隔离/取消/分页/失败重试/100页上限、已读401登录入口、系统提醒初次基线/去重/有界记录与通知入口参数。
- Kotlin / Java、资源处理、打包通过；Lint 0 错误、27 条警告及 1 条提示，未禁用检查。资源处理期间 ARM64 aapt2 输出临时 package 7f 引用提示，最终资源表与 APK 核对存在 `io.ericlee.niconeko id=7f`、消息通知小图标及启动主题。
- APK：`app/build/outputs/apk/debug/Niconeko-0.3.10-notifications-debug.apk`，24,571,535 字节（23.43 MiB），ZIP CRC 检查通过；SHA-256：`e1bff5b6c80b23a5502cca4ce0b82bd983c8f5c643f27d5342736eef7097ee3a`。清单包含 POST_NOTIFICATIONS、WorkManager 初始化器与调度服务。
- 报告：`app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/lint-results-debug.html`；`git diff --check` 通过。

以上为官方源码核对、真实未授权 GET、JVM 协议/状态/去重测试和最终 APK 编译/静态检查；没有有效账号完成消息成功读取/点击已读，也未安装最终 APK 验收通知权限、后台重启与系统触达、账号切换、卡片基线或真机播放。


## 直播搜索栏、卡片字号与动态标题（2026-12-10）

直播搜索栏使用共享 NicoSearchField 的可选灰底样式：28dp 圆角、surfaceContainerHigh、18dp 内边距、14dp 图标间距和 bodyLarge，与视频首页搜索入口对齐；仍为原生直接输入，保留键盘搜索、编号/链接直达与焦点清理。视频搜索继续使用原有默认样式。直播卡片标题与视频卡片一样按紧凑开关选择 bodyMedium/titleMedium，字重 Semibold；主播/观看数字号与 10dp 内边距、3dp 元信息间距同步，真实直播状态保留。

动态页视频缩略图下方标题仅改为 maxLines=1 和原有末尾 Ellipsis，原文/自动翻译共用同一 Text。通用视频卡片和详情页未修改，详情仍保留原展开阅读。此轮仅界面样式与文本布局，没有变更网络协议、分页或持久化，也未增加实现镜像测试。

最终包含消息通知与直播/动态调整的源码再次执行 `./gradlew testDebugUnitTest lintDebug assembleDebug` 全部成功，耗时 4 分 42 秒。57 个套件、472 项单测全部通过，0 失败/错误/跳过；Lint 0 错误、27 条警告及 1 条提示，未禁用检查。新增灰底 BasicTextField 保留当前受支持的受控值 API，编译有弃用建议，不是编译失败。

最终 APK：`app/build/outputs/apk/debug/app-debug.apk` 与同内容 `Niconeko-0.3.10-notifications-ui-debug.apk`，24,571,535 字节（23.43 MiB），ZIP CRC 检查通过；SHA-256：`ffcbb3fd7050e687ac004e48922c769b1db300f76e06de6b94f3031a52dd7c78`。DEX 核对包含通知仓库、后台 Worker 和新版灰底共享搜索参数；清单包含通知权限和 WorkManager 初始化，资源表有正确应用 package id 7f、消息图标及启动主题。`git diff --check` 通过。

验证范围为源码编译、JVM 行为/协议测试、静态检查和 APK 核对；未安装最终包验收直播搜索触摸/键盘、各字体缩放下的卡片与基线、动态标题及真实账号/系统通知触达，也未重新进行真机播放长测。


## 翻译设置文案移除与提交检查（2026-12-10）

按要求删除设置“翻译”卡片下方“需要翻译的公开文本将发送至 Bilibili，译文可能存在误译。”说明。自动翻译开关、清除缓存、真实翻译网络与失败回退保持原实现，未新增测试。提交前在同一仓库外工具链执行 `./gradlew testDebugUnitTest lintDebug assembleDebug` 全部成功，耗时 4 分 19 秒；57 个套件、472 项单测通过，0 失败/错误/跳过；Lint 0 错误、27 条警告及 1 条提示，Debug APK 打包成功，`git diff --check` 通过。

GitHub 的四项 Release 签名 Secret 名称已核对存在，Android 与 Release APK 工作流均为 active。此次将推送全部源码/测试/文档改动，推送触发 Android，并单独以 `create_release=false` 启动签名 Release APK 构建；远程结果以对应 Actions 运行页面为准，不把本机 Debug 构建称为 Release 签名成功。


## 播放器控制栏收纳（2026-12-10）

视频与直播的“画面比例”入口移入右上角更多播放设置菜单，保留六种模式、原 `playback/video_fit` 偏好与同一 PlayerView 的缩放行为；选中即应用并关闭面板，进入 PiP 或小窗会清空设置面板。移除直播“回到直播”按钮及专用回调，视频与直播正常控制栏和错误覆盖层的首页图标及专用导航回调一并移除。

使用既有仓库外 Termux 工具链启动 `./gradlew testDebugUnitTest lintDebug assembleDebug`，随后按用户要求终止构建进程（退出码 143），不再启动 Debug APK 构建。停止前 Kotlin 编译、`testDebugUnitTest`、`packageDebug` 与 `assembleDebug` 已完成；57 个套件、472 项单测通过，0 失败/错误/跳过。Lint 分析尚未完成，不将此前报告视为本轮通过，也不声称三个任务全部成功。`git diff --check` 通过。

本轮仅调整 UI 入口与状态归属，没有变更协议、分页或持久化格式，未新增纯 UI 实现镜像测试；未安装 APK 验证画面比例、全屏、错误态、PiP 或小窗，也未进行真机播放。


## 视频评论、直播弹幕与发送布局（2026-12-10）

详情增加真实评论页签。视频评论列表与屏幕弹幕共用官方 nvComment 线程，支持按评论时间跳转；读取限制 8 MiB 响应与 10000 条评论，检查 HTTP 与 meta 双成功、服务地址、线程结构、取消和实际账号限制。直播接入当前观看 WSS 返回的 messageServer、独立 protobuf view/segment 评论流与 postComment，使用真实 ID 去重、有界分段队列与缓存，评论失败和重试不替换 HLS 或播放器。

非全屏发送入口位于简介同行右侧；横屏与竖屏全屏在播放器底部中间直接输入，包含命令和发送按钮，键盘使用 IME insets。颜色、位置、大小、字体、匿名和视频十六进制颜色来自已核对命令；未知命令显示错误，正文不翻译。字号、颜色、字体与大字占轨作用于原生 Canvas。需要挑战的视频发帖使用隔离 Turnstile 控件，取消、超时重试和旧 token 均有状态与资源边界，界面只显示必要标签、输入、选项及加载/错误。

临时暂停控制器只为普通视频创建：打开输入时捕获原播放意图并暂停，取消或确认发送成功后恢复一次，原本暂停继续暂停，发送失败保留输入和暂停；退出全屏会关闭未结束的内联输入。切源、账号变化、后台、PiP、小窗、释放、播放结束或错误不意外恢复。直播打开、编辑、取消、成功或失败均不执行评论引起的暂停/恢复；投稿时重新取当前直播帧对应的节目时间，渲染按服务端校正时钟与 Media3 实际直播偏移同步，手动暂停时冻结。

只读真实接口结果：sm9 的游客元信息与评论 HTTP/meta 均为 200，返回 3 个线程、1032 条评论；未登录 post key 为 401/UNAUTHORIZED。直播 lv351985007 完成观看 WSS 101、官方消息 view/segment 200，沿 next.at 取得含 1 条真实 chat 的 220 字节分段，Flushed 未转换为评论；另一节目也取得消息服务授权。没有携带有效个人账号或向服务端发送真实评论。

本轮遵循用户要求仅运行单测与 Lint，不启动 APK 打包。没有安装新包或验收真实账号投稿、Turnstile、键盘、全屏、暂停恢复、PiP、小窗与真机播放；接口读取成功、模拟协议与行为测试、源码编译和设备验证分别记录。

最终源码使用既有仓库外 Termux JDK 21 / SDK 37.1 / ARM64 aapt2 与依赖镜像运行 `./gradlew testDebugUnitTest lintDebug`，两个任务成功，耗时 3 分 16 秒。65 个套件、547 项单测通过，0 失败/错误/跳过；相较改动前新增 75 项，覆盖评论协议、命令、输入/取消与临时暂停、验证控件及直播读取/投稿状态边界。Kotlin/Java 编译通过，Lint 0 错误、31 条警告和 1 条提示，未禁用检查；首轮发现的生命周期状态观察错误已改用 `currentStateAsState` 修复。`git diff --check` 通过。

独立审查修正了直播长时间输入后投稿使用旧时间、视频退出全屏遗留失败输入的问题；另新增三项直播回归，验证不匹配回执不释放未确认投稿槽位、成功轮询不抹分段 401、旧在途评论不清除较新错误及后续真实分段恢复。报告为 `app/build/reports/tests/testDebugUnitTest/index.html` 与 `app/build/reports/lint-results-debug.html`；未执行 `assembleDebug`，不将此前 APK 作为本轮产物。


## 测试分支与远端 Release 构建（2026-12-10）

按用户要求将播放器控制栏与评论相关修改提交到新分支 `test/player-comments-20261210` 并推送远端。现有 `Release APK` 工作流支持通过 workflow_dispatch 指定该分支，无需修改工作流；本分支最终保留原有 Android 与 Release 工作流配置。以该分支触发 `Release APK`，`create_release=false`，运行 Lint、单测、R8/资源压缩、签名 Release APK 打包与 apksigner 验签，上传 APK 与 SHA256SUMS，不创建版本标签或发布正式 GitHub Release。远端执行结果以对应提交的 Actions 运行和产物为准。
