# 播放器源码行为对照

日期：2026-12-08。对照对象为 `guozhigq/pilipala` 的提交 [`06f23f67ca61f22db42ebabd9b979b2c2f4fa808`](https://github.com/guozhigq/pilipala/tree/06f23f67ca61f22db42ebabd9b979b2c2f4fa808)，不是根据截图猜测控件行为。

PiliPala 使用 Flutter / media_kit；Niconeko 使用 Kotlin / Compose / Media3。本次把原控制器的状态转换、手势判定与菜单组织移植到原生实现。平台类、视频协议和不具备真实后端支持的功能不照搬，也不宣称两个应用所有代码或所有功能相同。

## 原源码依据

- [播放器控制器](https://github.com/guozhigq/pilipala/blob/06f23f67ca61f22db42ebabd9b979b2c2f4fa808/lib/plugin/pl_player/controller.dart)：`controls`、`_hideTaskControls`、`onChangedSliderStart/End`、`setDoubleSpeedStatus`、`onLockControl`、`triggerFullScreen`、`toggleVideoFit`、`dispose`。
- [播放器视图与手势](https://github.com/guozhigq/pilipala/blob/06f23f67ca61f22db42ebabd9b979b2c2f4fa808/lib/plugin/pl_player/view.dart)：`doubleTapFuc`、`buildBottomControl`、横向/纵向拖动、底边进度、锁定入口。
- [底部进度控制](https://github.com/guozhigq/pilipala/blob/06f23f67ca61f22db42ebabd9b979b2c2f4fa808/lib/plugin/pl_player/widgets/bottom_control.dart)：进度、缓冲与圆形拖动点。
- [顶部操作与设置](https://github.com/guozhigq/pilipala/blob/06f23f67ca61f22db42ebabd9b979b2c2f4fa808/lib/pages/video/detail/widgets/header_control.dart)：`showSetSpeedSheet`、`showSettingSheet`、`showSetVideoQa`、`showSetDanmaku`。
- [视频详情视图](https://github.com/guozhigq/pilipala/blob/06f23f67ca61f22db42ebabd9b979b2c2f4fa808/lib/pages/video/detail/view.dart)、[详情控制器](https://github.com/guozhigq/pilipala/blob/06f23f67ca61f22db42ebabd9b979b2c2f4fa808/lib/pages/video/detail/controller.dart)：视频顶置、页签与弹幕控制、`playerListener`、`autoEnterPip`、默认 `bottomList`。
- [默认速度档位](https://github.com/guozhigq/pilipala/blob/06f23f67ca61f22db42ebabd9b979b2c2f4fa808/lib/plugin/pl_player/models/play_speed.dart)、[全局默认偏好](https://github.com/guozhigq/pilipala/blob/06f23f67ca61f22db42ebabd9b979b2c2f4fa808/lib/utils/global_data_cache.dart)。

## 可执行行为映射

| 原版代码约定 | 本项目实现 | 对齐结果 |
| --- | --- | --- |
| `controls=true` 重启 3000ms 定时器；暂停也会隐藏；拖动中不隐藏 | `PlayerInteractionController.setControls/scheduleHide` | 控件状态与定时器属于控制器；不依赖是否正在播放 |
| `onChangedSliderStart/End` 只管理拖动状态，结束才 seek，不调用播放/暂停 | `scrubTo/finishScrub/cancelScrub` 与 `PlayerProgressBar` | 拖动仅预览，松手提交；取消不提交；原有暂停状态保留 |
| `doubleTapFuc` 把视频宽度三等分，左右快退/快进，中间播放/暂停 | `playerTapZone` 与 `PlayerSurface` | 分区使用同样的三等分边界；左右 10 秒跳转 |
| 横滑 `90000 / width`，拖动结果限制在视频时长内 | `referenceDraggedPosition` | 一屏宽度对应 90 秒；短视频与边界值限制在合法时间内 |
| 左侧亮度 `delta / (height * 3)`，右侧音量 `delta / height` | `referenceDraggedLevel` | 亮度与音量分别沿用原比例；Android 音量最终按系统档位量化 |
| 中间纵滑超过 7 个逻辑像素，上滑进全屏/下滑退出；500ms 冷却 | `fullscreenGestureTarget`、`acceptsVerticalGesture/markFullscreenGesture` | Compose 输入按密度转换，冷却随共享控制器跨全屏保留 |
| `setDoubleSpeedStatus` 临时改变实际速度，不覆盖基础速度；释放恢复 | `beginBoost/endBoost/updateBaseSpeed` | 默认长按 2×；松手、取消、后台、PiP、锁定与释放都恢复基础速度 |
| `onLockControl` 隐藏头尾操作，点画面显示解锁入口，完成播放后解锁 | `setLocked/onPlaybackEnded` 与 `PlayerSurface` | 锁定拒绝跳转/倍速；完成时解除锁定并显示控件；Media3 单曲循环的自动位置切换也调用同一完成处理 |
| 全屏复用同一控制器与播放器，不因页面布局切换重建视频源 | 详情持有 `PlayerScreenController`，`NativePlayer` 持有 `ExoPlayer`、`PlayerView` 和 `PlayerInteractionController` | 全屏在同一 Activity 中调整同一画面的尺寸与方向，不再切换 Dialog 或重建播放视图 |
| `AnimationController` 默认 150ms 的控制栏显隐 | `AnimatedVisibility` 与头尾滑入/滑出 | 显隐采用 150ms；退出动画阶段禁用按钮与进度输入，防止锁定后的残留点击 |
| 默认底栏：播放、当前位置/总时长、空白、画面比例、全屏 | `PlayerSurface` 底栏 | 倍速移至顶部，画质放入更多菜单；时间不再放在进度条两端 |
| 主进度轨 3.5、圆点半径 7、独立缓冲轨；隐藏时底边 3、无圆点 | `PlayerProgressBar` | 原生 Canvas 按 dp 绘制，保留独立触摸区域与无障碍进度动作 |
| 顶部返回/首页或全屏标题、PiP、速度、更多；全屏弹幕开关 | `PlayerSurface` 顶栏 | 使用实际可执行操作；返回先退出全屏，首页收起视频为小窗并回首页 |
| 默认速度 0.25～2.0，步长 0.25；选中即应用并关闭 | `NativePlayer` 速度对话框 | 八个离散档位与默认 1×恢复；不再用连续速度滑杆 |
| `toggleVideoFit` 提供包含/覆盖/填充/高度适应/宽度适应/缩小适应，缓存选择 | `PlayerVideoFit`、`PlayerView.resizeMode` 与本机 `video_fit` | 六种模式通过选择面板切换；缩小适应不放大原始小画面 |
| `showSettingSheet` 进一步进入画质、弹幕、定时、播放顺序面板 | `NativePlayer.PlayerPanel` | 各项具有独立面板，选项变更作用到同一播放器或同一弹幕状态；按当前界面要求，弹幕设置仅从播放器右上角更多菜单进入 |
| 视频紧贴状态栏下方；详情区域在播放器下方 | `VideoDetailScreen` | 按用户后续要求只保留简介，移除弹幕页签与旁边控制；自动翻译跟随全局开关，不显示译文标签、原文切换与复制链接项 |
| `dispose` 清监听、计时与播放器，退出取消自动 PiP | `NativePlayer` 的 `DisposableEffect` 清理 | 主线程解绑画面、释放 Media3 并立即清空临时 Cookie；独立 IO 任务取消请求、关闭 TLS 连接池和网络线程池，避免主线程关闭 TLS 所触发的网络异常；禁用自动 PiP |

## Android 与 Niconico 适配边界

- 全屏状态由详情页统一持有；系统返回与播放器返回都先退出全屏，再次返回收起为小窗，点击小窗可展开。进入全屏按实际视频尺寸选择横屏/竖屏，未知尺寸加载完成后重新判定；退出全屏明确请求竖屏，离开详情才恢复原 Activity 方向与系统栏。播放器释放不再依赖 Lifecycle owner 是否变化，并在释放 Media3 前先解绑 PlayerView。
- 0.3.5 改由 Media3 MediaSessionService 持有播放器和临时 CookieJar，离开可见状态保存进度并继续后台播放；音频焦点和耳机拔出由 Media3 处理。前台、小窗和重挂界面复用会话，关闭小窗或替换视频释放资源。同视频凭据变化保留暂停意图，定时暂停随服务存活。
- 自动 PiP 新安装默认关闭，与原版默认一致；已有用户的偏好保留。全屏、设置或外部弹层显示时不自动进入 PiP，避免把弹层带入小窗。手动 PiP 会退出全屏，等待实际内联画面布局后再请求系统进入；使用真实视频尺寸与像素宽高比，并限制在 Android 允许的比例内。
- 画质读取 Niconico 实际授权返回的可用高度，Media3 的选项表示自适应画质上限。最后选择保存到本机 `playback/max_video_height`，`0` 表示自动，跨视频和重启恢复。当前视频缺少该高度时使用实际可用码率，菜单显示记住的上限。
- 原版页面是“简介/评论”，按用户后续要求本项目仅保留简介；视频内真实弹幕保留，设置统一收纳进播放器右上角菜单。没有接入发弹幕、视频独立评论、投币、点赞、字幕、投屏或离线缓存时不显示假功能入口。
- 播放顺序目前仅支持当前视频的播完暂停与单个循环，并在本机保存偏好；没有真实播放队列时不提供顺序播放、列表循环、上一集或下一集。单个循环使用 Media3 原生 `REPEAT_MODE_ONE`；Media3 自动循环不会发出最终 `STATE_ENDED`，因此监听自动位置切换来同步完成时的解锁行为。
- 详情页尚未移植原版暂停时可收缩视频区域的 NestedScroll 布局；当前视频在页签上方保持固定区域。
- 定时操作仍是暂停播放，不退出进程。默认弹幕开关、字幕、可编辑速度档位、自动倍速模式、全屏方向偏好、隐藏进度条偏好等原版完整设置体系尚未全部移植。
- 手势取消、组件销毁和后台切换补充了临时速度恢复与待提交跳转撤销。这些是 Android 生命周期适配，不能声称原版每个实现细节逐字相同。

## 验证边界

`PlayerInteractionTest` 的 11 项用例使用协程虚拟时钟和可记录的 seek/速度回调，验证控件 3 秒超时与重置、拖动延后隐藏/单次提交、取消不跳转、临时倍速恢复、锁定拒绝操作、播放完成解锁、500ms 防抖，以及分区/时长/亮度音量边界。这些测试直接覆盖 UI 所使用的状态控制器，不是只检查界面文案或截图。旧版 `PlaybackResumePolicyTest` 的 5 项历史用例覆盖手动暂停、缓冲中的播放意图、只恢复一次、后台定时暂停和音频焦点抑制；`PlayerDisplayTest` 的 3 项用例覆盖横竖视频、非正方形像素、未知尺寸及系统 PiP 比例边界，检查转换成整数分数后仍在系统允许范围内。

`PlaybackSessionLifetimeTest` 的 4 项测试验证关闭立即失效、实际清理线程与调用线程分离、重复关闭、调用方取消不取消清理以及清理异常可观察；仓库另有 2 项测试覆盖关闭后禁止请求与在途元信息取消、不继续申请授权。

`PlayerScreenControllerTest` 的 4 项回归用例覆盖全屏返回消费、退出后才允许详情导航、重复方向命令、按钮和返回共享最新状态、关闭后的迟到回调拦截。

构建、全量单测与 Lint 的实际执行结果统一记录在 [VALIDATION.md](VALIDATION.md)。JVM 单测不能证明真机同一播放视图的尺寸/方向切换、触摸冲突、音频焦点、PiP、暂停恢复、不同密度和屏幕尺寸的最终效果；这些仍需要设备验证。未进行真机逐帧视觉或性能对比，不声称与 PiliPala 完全一致或更快。

0.3.5 新增 `PlaybackSessionSlotTest` 的 9 项用例，覆盖暂停会话重挂、切换视频的释放顺序、凭据隔离、重载、关闭幂等、创建失败和启动账号恢复。后台服务与通知依据 [Media3 后台播放](https://developer.android.com/media/media3/session/background-playback) 和 [Android 音频焦点](https://developer.android.com/media/optimize/audio-focus) 实现；这些 JVM 用例不替代锁屏、通知控制和系统回收的真机验收。
