# Niconeko

<img src="docs/assets/niconeko-icon.png" width="96" height="96" alt="Niconeko：黑底小电视与屏幕中央的小猫" />

面向中文用户的非官方 Niconico Android 客户端。基于 Kotlin、Jetpack Compose、Material 3 Expressive 与 Media3 构建，使用原生界面与原生播放器，免登录即可浏览和观看允许访客访问的视频与直播。

## 交流与反馈

- Telegram 频道：https://t.me/ioniconeko
- Telegram 讨论群组：https://t.me/gpniconeko

## 主要功能

- **浏览与发现**：支持首页推荐（游客近 7 天热门 / 登录后官方推荐）、官方分区目录、排行榜（分区与小时/日/周/月/总榜）、关注动态、直播发现，以及官方网页逻辑的关键词／标签搜索和输入联想词；登录后使用当前账号身份搜索。
- **原生播放**：基于 Media3 的原生 HLS 播放，支持自适应画质上限、0.25×–2× 倍速、双击快进退/暂停、长按 2 倍速、亮度/音量/进度手势、屏幕锁定、画面比例、定时暂停、单曲循环、横竖屏全屏、小窗、画中画与后台播放。
- **弹幕与评论**：原生 Canvas 渲染视频与直播弹幕，支持透明度、字号、密度、显示区域与关键词屏蔽；支持查看评论列表、点击时间跳转、评论微笑（Nicoru）与发送弹幕/评论。
- **中文翻译**：接入 Bilibili Index-Translate，支持视频标题/简介/标签自动翻译、弹幕与评论批量翻译，以及发送评论前自动转为日语。
- **官方账号功能**：通过 Niconico 官方登录页登录，支持多账号加密保存与切换，支持点赞、收藏夹管理、稍后再看、观看记录、UP 主及频道主页、公开投稿与关注、官方消息通知及后台未读提醒。
- **外观**：Material 3 Expressive、浅色/深色/跟随系统、Android 12+ 动态取色，以及自适应平板/横屏布局。

> 免登录仅适用于 Niconico 允许访客观看的内容；会员、购买、年龄或地区限制均以服务端实际权限为准。

## 构建

环境要求：Android 8.0（API 26）及以上，JDK 21，Android SDK 37.1。在项目根目录 `local.properties` 中配置 `sdk.dir=/你的/Android/Sdk` 后运行：

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

Termux 中逐项执行，限制内存并将输出保存到日志：

```sh
for check_task in testDebugUnitTest assembleDebug lintDebug; do
  ./gradlew --no-daemon --max-workers=1 --no-parallel --console=plain \
    -Dorg.gradle.jvmargs='-Xmx512m -XX:MaxMetaspaceSize=320m -XX:ActiveProcessorCount=1 -XX:+UseSerialGC -Dfile.encoding=UTF-8' \
    -Pkotlin.compiler.execution.strategy=in-process \
    -Pandroid.experimental.runLintInProcess=true "$check_task" \
    > "${TMPDIR:-/tmp}/niconeko-${check_task}.log" 2>&1 || break
done
```

本地构建签名 Release APK：

```sh
RELEASE_STORE_FILE=/path/to/release.keystore \
RELEASE_STORE_PASSWORD=your-store-password \
RELEASE_KEY_ALIAS=your-key-alias \
RELEASE_KEY_PASSWORD=your-key-password \
./gradlew assembleRelease
```

## 免责声明与开源协议

Niconeko 与 Niconico / DWANGO 无隶属关系，视频、直播及弹幕内容版权归各权利人所有。

本项目基于 [MIT License](LICENSE) 开源。
