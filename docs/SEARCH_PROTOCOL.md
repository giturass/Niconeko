# 视频搜索与联想词

核对日期：2026-12-28。

## 官方网页协议

搜索使用官方网页的 JSON 页面接口，原生 Compose 渲染结果：

- 关键词：`GET https://www.nicovideo.jp/search/{word}?responseType=json`
- 标签：`GET https://www.nicovideo.jp/tag/{word}?responseType=json`
- 联想词：`GET https://sug.search.nicovideo.jp/suggestion/expand/{word}`

搜索页使用 `Accept: */*`，网页筛选参数为 `sort`、`order`、`genre` 和 `page`。词作为一个路径段编码，保留自由输入原文，仅搜索提交时去除首尾空白。

默认热门排序为 `hotLikeAndMylist`，无需顺序参数；播放、发布时间、评论、点赞排序分别使用 `viewCount`、`registeredAt`、`commentCount`、`likeCount`，顺序为 `desc`。不再发送旧直连接口的 `sortKey`、`sortOrder`、`pageSize`、`searchByUser`、`minMylistCount`、`maxMylistCount`、`allowFutureContents`、`sensitiveContent` 等参数。

结果读取 `data.response.$getSearchVideoV2.data`，分页读取 `data.response.page.common.pagination`。官方网页每页 32 项，本轮热门搜索返回 `maxPage=157`；下一页同时受服务端 `hasNext`、原始非空列表、服务端 `maxPage` 以及网页 157 页上限约束。返回页号不符或缺少必要结构时显示错误，不接纳旧直连响应。屏蔽和敏感遮罩由官方结果决定；全部被遮罩的一页仍可翻到下一页。

## 身份与交互

搜索提交前捕获当前已验证账号的会话，分页沿用该会话。访客不发送 Cookie；登录后发送对应的 `user_session`。响应不能替换账号凭据，不跟随跳转；已登录请求若收到网页的 `not_login` 状态则提示重新登录，不能作为登录身份搜索成功。

账号登录、切换、退出时取消旧请求，清空旧结果和下一页；保留搜索词、类型及筛选，搜索页在前台时重新搜索。账号版本不同的结果不会暴露给搜索界面。页面离开、进入后台时取消请求，后台恢复不能继续旧账号的分页。

搜索页提供关键词／标签切换，手工提交和选中联想词保留当前类型；新提交和切换类型均恢复全分区及默认热门排序，与网页的新路由一致。播放页点击标签直接使用原文发起全分区标签搜索，即使标签形似视频编号也不会误开视频。通知中的 `/tag/` 与 `/search/` 链接分别保留标签和关键词类型。

## 官方联想词

依据官方网页 `root` 的 `fetchTagSuggestion` 与头部输入组件：联想请求不携带登录身份，输入停止变化 200 ms 后请求，读取 `candidates` 字符串数组。保持服务端顺序、去重，最多显示 10 项，缓存最近 5 个输入。输入改变、清空、失焦、离开搜索页或进入后台时取消旧请求；迟到响应不能覆盖当前输入。失败显示可重试的真实失败状态，不补固定词或伪造候选项。

原来的 `SearchSuggestions.kt`、固定中文兴趣词映射和“推荐关键词标签”界面直接删除，不做兼容或迁移。原有搜索历史仍是本机历史，与官方联想词分开。

## 核对依据与验证范围

本轮直接读取官方搜索网页及其静态模块，确认 `/search/`、`/tag/` 路由、网页参数、默认排序、页面结构与联想接口的 `credentials: omit`。公开只读探测中，关键词及标签页均 HTTP 200，结果为每页 32 项；音乐分区／播放排序第 2 页和发布时间排序均返回对应的官方激活筛选；输入“初音”的联想接口 HTTP 200，返回 10 项，其中包含“初音ミク”。

单测覆盖身份捕获、响应 Cookie 隔离、失效登录、禁止跳转、网页参数、分页边界、遮罩页、旧响应丢弃、标签类型、联想取消／缓存／错误与响应大小。最终构建与实际仓库接口复测结果见 [修复与验证记录](verification.md)。公开接口探测不等同有效账号搜索或真机交互验收。
