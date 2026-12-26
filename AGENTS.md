# Niconeko 开发约定

## 产品要求

- 面向中文用户，免登录优先。使用 Kotlin、Jetpack Compose、Material 3 Expressive 和 Media3。
- 浏览、搜索、播放和弹幕都接真实接口。不要用 WebView、网页播放器或打开浏览器替代原生播放。
- 视频标题、简介和标签翻译使用 Bilibili Index-Translate；默认中文、可切原文、可关闭自动翻译。保持单并发和有界缓存，翻译失败不得阻断播放。
- 中文界面与错误提示；精选中文兴趣词可映射到日文搜索词，自由输入不能被静默改写。尚未接入自动翻译时，不展示伪翻译。
- 播放体验重点：续播、倍速、手势、画质、画中画、弹幕控制。新增交互必须处理暂停、跳转、生命周期和播放器释放。
- 服务端要求登录、会员、购买或地区权限时展示实际限制。不要声称免登录能够观看所有内容。
- 收藏、稍后再看和观看记录使用真实 Niconico 账号接口；偏好与搜索历史存于本机。旧本地媒体库和观看记录实现已废弃，不作迁移。官方历史读取不等同播放写回或进度同步，未经核实不得构造写接口。

## 实现

- `data/` 负责网络与状态，`ui/` 负责 Compose。游客播放协议集中于 `data/player/`，弹幕接口集中于 `data/comments/`。
- HLS 主列表、子列表、分片、密钥请求必须共享同一临时 CookieJar。不要日志记录签名 URL、授权 key、Cookie 或密钥。
- 在页面切换或请求取消时释放资源；旧搜索响应不得覆盖新搜索结果。
- 生产界面不回退到伪造视频、播放量或弹幕。使用明确的加载、空结果与错误状态。
- 构建：`./gradlew testDebugUnitTest lintDebug assembleDebug`。Termux 中保持单 agent、单 worker，串行检查，命令输出写入日志；Gradle 使用 `-Xmx512m -XX:MaxMetaspaceSize=320m -XX:ActiveProcessorCount=1 -XX:+UseSerialGC`，Kotlin 编译使用 in-process，Lint 使用 `android.experimental.runLintInProcess=true`。修改协议、分页、持久化时覆盖对应的有效边界用例。
- 文档记录实际验证结果，区分接口成功、编译通过、单测通过和真机播放。没有对比测量前不能保证比官方更快或更省电。
