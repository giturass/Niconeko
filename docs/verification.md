# 修复与验证记录

## Release CI 内存配置修复（2026-12-31）

- [失败运行 52976802594](https://github.com/giturass/Niconeko/actions/runs/52976802594) 构建提交 `7cee3ab`。签名配置检查及密钥解码成功，但 `:app:compileDebugKotlin` 抛出 `OutOfMemoryError: Java heap space`，随后退出；尚未执行 Release 打包及验签。日志同时报告 320 MB Metaspace 不足。
- 原因是 GitHub Actions 继承了上一轮写入 `gradle.properties` 的 Termux 低内存默认值。提交 `a7a5a8b` 在 Release 工作流中明确覆盖 JVM 参数为 3 GB 堆和 1 GB Metaspace，并使用 `--no-daemon --max-workers=1 --no-parallel`。Termux 的 512 MB 堆、320 MB Metaspace、单处理器及 SerialGC 配置保留。
- 本地检查通过：构建步骤 shell 语法、JVM 参数作为单个命令参数传递、三个检查任务和单 worker 参数，以及 `git diff --check`。本轮没有修改应用源码。
- [成功复验运行 52979514133](https://github.com/giturass/Niconeko/actions/runs/52979514133) 构建提交 `a7a5a8b`，完整通过 `lintDebug`、`testDebugUnitTest`、R8 和 `assembleRelease`；Lint 输出 `No issues found`，APK v2、v3 验签及产物上传通过。此次显式使用 `create_release=false`，GitHub Release 发布步骤跳过，临时密钥清理成功。
- 下载的 Release APK 与产物中的 `SHA256SUMS.txt` 一致，ZIP 完整性检查通过；3,873,093 字节，SHA-256：`4e809a0b2cb3dee560e67226de26a55c932e8f9b601955015f1a41ccd9cd29df`。本地交付副本为 `app/build/outputs/apk/release/Niconeko-v1.0.0-release-ci-52979514133.apk`。

## 功能修复、后台优化与职责拆分（2026-12-31）

基于 `4402bb7` 的工作区修改。

- 频道数字 watch 链接与规范 `so` 编号使用共用身份校验。点赞状态接受经官方 watch 元数据确认的别名，数字链接点赞写入使用同一账号取得的规范编号；不完整或不匹配的映射不发出写请求。
- 弹幕按最终显示文字的实际宽度分配轨道，在进入画面时固定文字及宽度。迟到译文不改变已经显示的弹幕；跳转后重建当前窗口，直播新增批次保留正在显示的文字。只保留当前窗口，并限制记住的编号数量，翻译关键词屏蔽继续生效。
- 关注直播保留普通网络失败和登录失效的实际状态。刷新失败时保留已确认节目并显示错误及重试入口；账号变更清空旧节目和错误。
- 翻译请求在长文本段落和批次之间释放单并发位置，使发送前的日语翻译可以继续。缓存写入按清理版本隔离，旧在途请求不能恢复已清除的缓存；清理期间不重新发布旧内存译文。当前播放标题、相关视频、标签与评论订阅缓存版本，清理后重新请求翻译；后台重试等待前台。
- 播放进度轮询、弹幕绘制帧和预翻译请求随页面生命周期暂停。倍速监听同步外部播放器控制，并保留长按临时倍速的恢复规则。账号验证失败时的清理、退出账号和通知持久化移到 IO；取消尚未开始的退出不会删除凭据，异步通知交付同时检查账号与版本。
- 播放服务、播放会话、媒体错误分类、界面服务连接和播放器设置面板分别维护；弹幕设置、预处理排版、当前帧轨道规划和 Canvas 绘制分开；关注直播请求、协议解析和控制器分开；翻译缓存与文本拆分从网络仓库提取。未增加依赖。
- 移除收藏弹层的教学及声明文案、动态登录空状态说明和屏蔽关键词说明。Gradle 默认配置改为项目要求的低内存、单 worker、串行与 in-process 编译方式。

实际验证结果：

- 最终源码 `testDebugUnitTest` 通过：88 个测试类、697 项测试，0 失败、0 错误、0 跳过；比修改前新增 24 项，覆盖频道编号、译文避碰及迟到译文、跳转、直播批次与缓存上限、关注直播失败与重试、翻译队列和清缓存竞态、后台重试、退出账号 IO 与取消，以及通知交付版本。
- 最终 `lintDebug` 通过，XML 报告 0 问题；未关闭全局检查。
- 最终 `assembleDebug` 通过。APK 为 `app/build/outputs/apk/debug/app-debug.apk`，21,443,310 字节；ZIP 完整性检查通过，DEX 确认包含新的弹幕帧规划、播放器设置面板、播放会话、关注直播控制器及翻译缓存类。SHA-256：`b12d44bba8482e580f749f55e5b3973cbda3d6b716de797b4825107df8bbdbd3`。
- 本轮未执行新的真实账号写入、接口探测、真机播放或性能对比；模拟协议、编译与设备验收分别记录。

所有 Gradle 检查保持单 agent、单 worker，使用 512 MB 堆、320 MB Metaspace、单处理器与 SerialGC，Kotlin 和 Lint 使用 in-process。日志位于 Termux 临时目录：`niconeko-quality-final-tests.log`、`niconeko-quality-lint.log` 和 `niconeko-quality-assemble.log`。Gradle 原生集成与 aapt2 覆盖提示单独视为本机环境信息。

## 播放恢复与频道协议修复（历史记录）

基于 `74090f9`。修改覆盖审计中的播放恢复、首次重播、翻译状态流、关注竞态、频道分页、通知轮询、页面状态保存与后台请求管理，并完成以下功能调整：

- 频道主页和投稿列表通过官方频道页面及 RSS 接入。应用原来的 Android User-Agent 会将频道请求重定向到手机版，RSS 也变成 HTML；频道请求现使用桌面 User-Agent，并覆盖标准和自定义页面布局。
- 视频标题、完整简介、标签、计数和 UP 主资料从已有 watch 响应补齐，在播放授权检查之前发布。缺失字段保留已有资料；服务明确返回空标签时按真实结果显示。频道视频的数字链接编号与 `so` 编号分别用于界面身份和播放授权。
- 页面过渡保存对应页面快照，收藏和稍后看退出时保留已加载数据、分页位置；后台恢复只继续未完成请求。
- 收藏查询可提前结束，并使用账号及操作版本隔离的短期有界缓存。播放进度合并写入，在单后台线程序列化。网络文本响应增加字节上限。
- 删除直播详情头像上方的“直播”，将翻译设置项改为“标题简介标签”，移除自定义翻译 API、连接测试和旧配置/密钥。

验证结果：

- 83 个测试类、657 项单测通过，0 失败、0 错误、0 跳过。
- 使用编译后的生产仓库代码直接调用真实接口：`ch2606432` 返回资料及两页各 20 条投稿；`ch2648578` 返回资料及 11 条投稿；`ch2648617` 返回资料及 1 条投稿。
- 使用同一播放仓库验证 `sm9` 与 `1747756024`：均补齐 11 个真实标签，并取得播放源授权。后者实际映射为 `so45005125`。
- 本次尚未执行真机界面操作或音画解码测试；接口授权成功与真机播放分别记录。
- 最终 Debug 打包及 Lint 已通过，Lint 0 错误、19 个警告、1 个提示。更新包为 `app/build/outputs/apk/debug/Niconeko-debug-channel-fix.apk`。

所有构建检查串行执行，单 agent、单 Gradle worker；构建堆 512 MB、Metaspace 320 MB、测试堆 192 MB，输出写入日志。


## 官方网页视频搜索（2026-12-28）

- 视频搜索改用官方 `/search/{word}` 和 `/tag/{word}` JSON 页面接口，删除旧 nvapi 直连参数和响应解析路径。每页条数及分页上限取自网页协议和服务端元数据；热门、播放、发布时间、评论、点赞使用网页排序参数。
- 登录搜索捕获当前已验证账号身份，分页沿用该身份；账号变更取消旧请求、清空结果和分页，并在前台重新搜索。失效凭据收到访客页时显示登录失效，响应 Cookie 不替换身份。
- 官方输入联想词使用 `/suggestion/expand/{word}`，不携带账号 Cookie；200 ms 防抖、10 项候选、5 个输入缓存，取消／迟到响应隔离。固定兴趣词及原来的 `SearchSuggestions.kt` 直接删除，不兼容、不迁移。
- 点击播放页原文标签明确发起标签搜索；通知的标签／关键词路由保留类型。新搜索和类型切换恢复默认筛选，刷新与账号变更保留当前条件。自由输入不进行静默翻译，原有编号／分享链接直达播放继续生效。

实际协议和范围记录在 [视频搜索与联想词](SEARCH_PROTOCOL.md)。


本轮实际验证：

- 最终全量单测：85 个测试类、672 项测试，0 失败、0 错误、0 跳过。
- 使用编译后的实际仓库代码及应用 User-Agent，无 Cookie 调用真实搜索接口：关键词“初音ミク”第 1／2 页显示 31／32 条，标签第 1／2 页显示 31／32 条；这些显示数已按官方屏蔽／敏感遮罩标志过滤。音乐分区／播放排序第 2 页显示 32 条。两种搜索的第 2 页确实推进，未重复第 1 页首条。
- 同一实际联想仓库请求“初音”，成功返回 10 个官方候选词，其中包含“初音ミク”。首次复测遇到本机 DNS／TLS 超时；删除额外的 5 秒总超时，沿用共享网络客户端的超时，最终复测成功。输入变化的即时取消继续生效。
- 本轮没有有效个人账号，登录 Cookie 的身份捕获、隔离、切换与失效处理由 MockWebServer／控制器单测验证；未进行有效账号搜索与最终 APK 的真机界面操作。

- 最终 Lint 已通过：0 错误、23 个警告、1 个提示。

- 最终 Debug 构建通过。APK：`app/build/outputs/apk/debug/Niconeko-debug-search-fix.apk`，20,794,316 字节；ZIP 完整性检查通过，DEX 包含新搜索与联想仓库／控制器，未包含旧 `SearchSuggestionsKt`、固定兴趣词字段或旧直连接口地址。SHA-256：`e178c150e93eb0f9ad16aabcef3dbc481650e924635aeef6b6512fb8cdf2e57b`。

全部 Gradle 检查串行执行，单 agent、单 worker；堆 512 MB、Metaspace 320 MB、测试堆 192 MB，Kotlin 编译和 Lint 使用 in-process。最终日志位于 Termux 临时目录中的 `niconeko-search-final-tests.log`、`niconeko-search-lint.log`、`niconeko-search-assemble.log`；公开接口复测日志为 `niconeko-public-search-check.log` 和 `niconeko-public-suggestion-check.log`。

## 个人信息卡片方案 B（2026-12-29）

- 根据 `Niconeko-AccountCard.png` 和 `Niconeko-AccountCard-States.png` 的 B 区域重做连体卡片：紫色波浪信息区、圆环头像、昵称及主页箭头、独立会员徽章、跨越分界的猫咪与双爪，以及卡片内部的粉丝／关注统计和分隔线。猫咪路径来自对应参考图的 SVG 源文件，保存为本地 Android 矢量资源。
- 按用户追加要求，「切换账号」和「退出登录」使用相同宽度；保留窄缝、外侧大圆角和内侧小圆角。未登录显示花瓣形人物头像和通栏「登录账号」按钮。浅色和深色分别使用参考图的配色。
- 昵称、头像、UID 和社交计数来自现有真实状态；会员徽章保留原有显示规则 `profile.isPremium || profile.userId == "146049168"`。该 UID 显示金色皇冠和「高级会员」。保留加载、实际错误、重试和既有操作回调，移除未登录说明句。窄屏／大字体时调整统计排列和按钮图标，按钮可随文字增加高度。
- 进度条保留原有规则，只在账号验证 `state.loading` 时显示；粉丝／关注后台刷新不增加横线，也不改变卡片间距。

实际验证结果：

- 最终源码的 `testDebugUnitTest` 通过：85 个测试类、672 项单测，0 失败、0 错误、0 跳过。
- `lintDebug` 通过：0 错误、30 个警告、1 个提示。
- `assembleDebug` 通过；APK ZIP 完整性检查通过，资源表确认包 `io.ericlee.niconeko id=7f` 和 `drawable/account_card_cat`。交付 APK 为 `app/build/outputs/apk/debug/Niconeko-debug-account-card.apk`，21,234,558 字节，SHA-256：`a54d496ea858ac77afe278a043bc6cf9e02d3ef4d5088e4f40f44227459774e2`。
- 猫咪矢量资源转换为 SVG 后已单独渲染核对；该渲染不是应用截图。本轮未执行真机卡片界面验收或新的真实接口请求。

所有检查串行执行，单 agent、单 worker；Gradle 使用 512 MB 堆、320 MB Metaspace、单处理器和 SerialGC，Kotlin 编译与 Lint 使用 in-process。最终日志位于 `$HOME/tmp/niconeko-account-card-fix-testDebugUnitTest.log`、`$HOME/tmp/niconeko-account-card-fix-lintDebug.log` 和 `$HOME/tmp/niconeko-account-card-fix-assembleDebug.log`。

## Lint 与 GitHub Actions 构建（2026-12-31）

- 清理前的本地 `lintDebug` 报告有 29 个警告、1 个提示。主代码与测试代码另有 22 处 Kotlin 编译警告。
- 提交 `1383874` 在 Termux 串行通过 `testDebugUnitTest`、`lintDebug` 和 `assembleDebug`。85 个测试类共 673 项单测，0 失败、0 错误、0 跳过。Lint 未发现问题。Debug APK 通过 ZIP 完整性检查。Termux 的 Gradle 原生集成、aapt2 覆盖配置和 JVM 元空间提示单独计入本机环境。
- [Release APK 运行 52934116497](https://github.com/giturass/Niconeko/actions/runs/52934116497) 完成了 87 个 Gradle 任务。Lint 未发现问题，单测、R8、Release 构建及 APK v2、v3 验签通过。GitHub 检查标注为空，未发现 Kotlin 或 Gradle 弃用提示。下载的 APK 通过 SHA-256 与 ZIP 完整性检查，包含 OkHttp 域名校验表及初始化组件。
- 此次运行中 Gradle 仍提示无法剥离 `libandroidx.graphics.path.so`。检查 AndroidX 原始库、Debug 和 Release 包中的四种 ABI 后，确认均已剥离调试符号，后续只对该库跳过重复剥离。
- JVM 单测使用同版本的 OkHttp JVM 实现读取域名校验表。Android 应用保留 Android 实现。未关闭全局 Lint 或编译器警告。登录及评论验证所需的 JavaScript、必须检查返回值的同步存储和直播连接的 ALPN 兼容设置均在调用处注明原因。
- Android 工作流保持手动停用。未创建 GitHub Release，未执行新的线上接口测试或真机播放验收。
