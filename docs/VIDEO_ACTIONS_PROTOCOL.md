# 点赞、稍后再看与账号收藏协议

2026-12-09。点赞、稍后再看和收藏夹写入 Niconico 当前账号；历史与播放偏好仍保存在本机。现有本机收藏不会被当作官方账号状态，也不自动上传。

| 操作 | 接口与请求 |
| --- | --- |
| 点赞状态 | `GET https://www.nicovideo.jp/api/watch/v3/{videoId}?actionTrackId=...`，读取 `data.video.viewer.like.isLiked`，必须有有效 `data.viewer.id` |
| 点赞 / 取消点赞 | `POST` / `DELETE https://nvapi.nicovideo.jp/v1/users/me/likes/items?videoId={videoId}`，空请求体 |
| 稍后再看列表 | `GET /v1/users/me/watch-later?page={page}&pageSize=100&sortKey=addedAt&sortOrder=asc/desc`，`data.watchLater.items/totalCount/hasNext/hasInvisibleItems` |
| 加入稍后再看 | `POST /v1/users/me/watch-later`，form `watchId={videoId}&memo=` |
| 取消稍后再看 | `DELETE /v1/users/me/watch-later?itemIds={官方条目编号}` |
| 自己的收藏夹 | `GET /v1/users/me/mylists?sampleItemCount=0`，读取 `data.mylists` |
| 收藏夹内容 | `GET /v1/users/me/mylists/{mylistId}?page={page}&pageSize=100&sortKey=addedAt&sortOrder=asc/desc`，`data.mylist.items/totalItemCount/hasNext/hasInvisibleItems` |
| 收藏到指定列表 | `POST /v1/users/me/mylists/{mylistId}/items?itemId={videoId}` |
| 从指定列表取消收藏 | `DELETE /v1/users/me/mylists/{mylistId}/items?itemIds={官方条目编号}` |
| 新建私密收藏夹 | `POST /v1/users/me/mylists`，form `name/description/isPublic=false/defaultSortKey=addedAt/defaultSortOrder=desc`；同账号比较创建前后目录，确认唯一新增私密同名夹；返回 `data.mylistId` 或列表对象编号时还须匹配 |
| 删除整个收藏夹 | `DELETE /v1/users/me/mylists/{mylistId}`，one-shot 空请求体；随后同一账号读取目录，确认目标编号已不存在 |

`videoId/watchId` 是 `sm9` 等视频编号，`itemId/itemIds` 是服务端为账号列表条目分配的数值编号，不能混用。取消操作先读取完整对应列表，然后删除匹配视频的所有官方条目。收藏按钮支持多个收藏夹，不创建伪本机列表，也不将“sampleItems 中未出现”判为未收藏。

频道 watch 链接也可能使用数字别名。点赞状态允许官方 watch 响应把该数字编号映射为 `so` 编号，必须同时由 `data.client.watchId` 确认；普通视频编号仍须完全匹配。数字别名的点赞写入先用同一账号读取并确认规范编号，再将 `so` 编号传给点赞接口；映射不完整时不发出写入。收藏和稍后看继续按各自接口的 watchId 查询与写入。

删除收藏夹使用列表本身的地址，不使用 `/items`，也不把稍后看 / deflist 标识传给收藏夹删除接口。操作前界面显示真实收藏夹名称并确认；删除移除官方账号的整个列表及其收藏条目，不删除对应投稿视频。只能从已加载的收藏夹选择器或“我的”当前选中夹发起，未登录、列表未知或操作进行中不得发出重复写请求。

协议参考采用固定提交：MintWatch [`95f56339d2ec7b83a362c50cefc31ff3ca3f0d07`](https://github.com/castella-cake/mintwatch/tree/95f56339d2ec7b83a362c50cefc31ff3ca3f0d07) 的 `utils/apis/likes.ts`、`mylist.ts`、`watchLater.ts` 和响应类型；NiconicoToolkit [`af92b1864b3c385bc4b0cf211181eaede0441cca`](https://github.com/tor4kichi/NiconicoToolkit/tree/af92b1864b3c385bc4b0cf211181eaede0441cca) 的 `Likes/LikesClient.cs`、`Mylist/LoginUser/LoginUserMylistSubClient.cs`、`GetMylistItemsResponse.cs`、`WatchAfterItemsResponse.cs`、`Video/Watch/WatchPageResponse.cs`。应用独立实现 Kotlin 网络层。

## 请求与状态边界

- 每个完整操作只读取一次已经验证的 `user_session`，所有前置分页和最终写入使用同一身份。Cookie 仅发往 HTTPS `nicovideo.jp` 及其子域；不保存响应 Cookie，不跟随重定向。
- 请求携带应用 User-Agent、`X-Frontend-Id: 6`、`X-Frontend-Version: 0`、`X-Niconico-Language: ja-jp`、官方 Origin / Referer / `X-Request-With`。播放信息查询使用 `Accept: */*`，其余接口使用 JSON Accept。
- 写入不自动重试，POST 与 DELETE 的请求体均 `isOneShot=true`，防止 OkHttp 对 `503 + Retry-After: 0` 自动重放。取消协程会取消物理网络请求，每次前置读取与最终写入前检查取消状态。
- 只有 HTTP 与 `meta.status` 均成功且没有非空 `meta.errorCode`，或明确的空 HTTP 204，才确认写入成功。超时、损坏响应、权限错误不会变成本机成功。401 显示重新登录，403 显示真实权限限制，容量 / 会员限制、409、429 有中文错误。
- 点赞、稍后看与收藏状态分别查询，一个列表失败不会让其他按钮的已确认状态失效。判定“未收藏 / 不在稍后看”需要完整读取；可见条目已匹配视频时，即使列表有隐藏条目也能确认“已收藏 / 已加入”。页重复、总数变化、空页仍 `hasNext`、缺少必要字段或超过 100 页 / 100 收藏夹均报错；未匹配但存在不可见项也报未知状态，不默认“未收藏”。若一个收藏夹状态未知，但另一夹实际找到目标，整体仍可确认已收藏；逐夹选择界面需要每一夹明确状态。
- 删除时可以删除已匹配的可见条目；原列表有隐藏条目时删除后重新读取，不把服务对可见条目的删除确认当作隐藏条目也已移除。重新读取仍找到匹配时返回真实“已收藏”；未找到但隐藏项仍存在时显示未知并提示刷新。
- “我的”中的收藏与稍后再看列表按服务端原始分页继续加载；已删除、私密、无有效视频资料的条目不展示伪卡片，仍保留真实总数和 `hasNext`。缺失计数的卡片为 `countsKnown=false`，不展示伪造的零播放量；保留实际 UP 主 / 频道身份。列表读取允许返回不可见项提示，单页上限 100，超过 100 页给出明确范围错误。
- 返回 / 切换视频 / 切换收藏夹 / 切换账号由 controller 取消请求并隔离迟到响应。写入失败可能意味着服务端已写入，后续操作前应重新查询状态。
- 新建收藏夹在 POST 前读取目录编号基线，POST 与其后确认目录共用同一账号身份。明确 HTTP / 业务成功响应或空 204 即进入目录确认，不再要求成功响应必须含完整创建对象；如果返回 `data.mylistId` 或 `data.mylist.id`，目录编号必须匹配。只接受基线中没有的、名称匹配且私密的唯一列表，既有同名夹、多个新增同名夹、公开夹和读取失败均不能确认成功。目录短暂未更新时最多读取三次，中间等待 250 / 500 毫秒，仅重读 GET，不重放 POST。
- 新建确认后，收藏选择器自动读取目录和视频成员关系，必须含已确认的新夹编号才更新弹层，无需手动重读。此时读取失败明确显示“收藏夹已创建，但列表读取失败，请重新读取收藏夹”，保留旧列表并阻止重复写入；关闭弹层或切换账号后取消任务，不让迟到确认触发后续读取或恢复旧弹层。
- 整夹删除的网络调用捕获一次账号身份，DELETE 与其后确认目录共用该身份；HTTP / 业务状态失败不视为删除。即使明确空 204，也必须通过后续带成功 `meta.status` 的真实目录确认目标编号不存在；目录读取失败或目标仍在均为未确认结果。POST / DELETE 不重放、重定向不跟随的规则同样适用。
- 删除确认后，选择器重新读取所有剩余收藏夹与当前视频成员关系；“我的”重新读取目录并选择第一剩余夹加载第 1 页，最后一个夹删除后显示真实空目录。目录或成员关系刷新失败保持未知与错误，不本地假清夹，也不宣称已删除。失败 / 取消后必须先刷新目录，才能继续删除；切换账号后旧响应不能重新查询或更新新账号。
- 整夹删除可能影响多个视频的收藏关系，因此开始与完成时让所有视频缓存的 `favorite` 失效，保留点赞和稍后看；当前视频仅按最终实际成员查询恢复。外部列表删除通知也只清收藏缓存，迟到的旧收藏查询或点赞完成不能复活旧收藏标记。

## 验证范围

2026-12-09 无 Cookie 的真实只读探测：点赞 `GET /v1/users/me/likes/items?videoId=sm9`、稍后看列表 `GET /v1/users/me/watch-later?page=1&pageSize=100`、收藏夹目录 `GET /v1/users/me/mylists?sampleItemCount=0` 均实际返回 HTTP 401，`meta.errorCode=UNAUTHORIZED`。游客 `v3_guest/sm9` 加 `actionTrackId` 返回 HTTP 200，`data.viewer` / `data.video.viewer` 为 null，因此不能作为账号点赞关系。

整夹删除路径交叉核实 NiconicoToolkit 同一固定提交的 `LoginUserMylistSubClient.RemoveMylistAsync`：`DELETE users/me/mylists/{mylistId}`，标明需要登录，与该文件的 `RemoveMylistItemsAsync` 路径 `/items` 不同。本轮只读 `GET /v1/users/me/mylists/12345` 实际返回 HTTP 401 / `UNAUTHORIZED`；未向官方发送真实 DELETE。官方 mylist 页面当前游客访问返回 403，未将其作为成功或新的删除协议依据。

新建响应依据同一固定提交的 [`CreateMylistResponse.cs`](https://github.com/tor4kichi/NiconicoToolkit/blob/af92b1864b3c385bc4b0cf211181eaede0441cca/NiconicoToolkit.Shared/Mylist/LoginUser/CreateMylistResponse.cs)，定义 `data.mylistId`。本轮未取得用户实际响应体，不能确认具体变化字段；修复覆盖成功响应创建字段不完整时的真实目录确认。测试中的 `data.id` 等形状仅用于验证字段变化不会阻断确认，不作为新官方响应字段的证据。

本轮没有可用的真实个人账号，没有执行官方 POST / DELETE，也没有声称点赞、收藏、整夹删除或稍后看写入已通过账号端到端验收。MockWebServer 单测覆盖方法、路径、form、官方条目编号、完整分页、未知状态、账号身份固定、权限与容量错误、损坏响应、重定向、禁止重放和协程取消；整夹删除新增覆盖目录仍在 / 刷新失败、重复点击、最后一夹、选中夹回退、取消与切换账号、所有缓存关系失效和迟到响应；列表解析测试覆盖删除 / 私密过滤、原始分页、真实计数 / UP 主身份和边界。统一构建及真机状态见 [验证记录](VALIDATION.md)。
