# 官方分区目录与搜索过滤

记录日期：2026-12-08。

## 数据来源

首页和搜索的分区目录来自以下真实接口，不再把兴趣标签或中文搜索词当作官方分区：

```text
GET https://nvapi.nicovideo.jp/v2/genres
```

请求使用 `Accept: application/json`、前端编号 `6`、前端版本 `0`，以及 Niconico 的 Origin/Referer 和 `X-Request-With`。该请求无需账号。2026-12-08 实测 HTTP 200，`data.genres` 返回 16 项 `key` / `label`：

| 官方 key | 官方原始 label |
| --- | --- |
| `entertainment` | エンターテイメント |
| `radio` | ラジオ |
| `music_sound` | 音楽・サウンド |
| `dance` | ダンス |
| `animal` | 動物 |
| `nature` | 自然 |
| `cooking` | 料理 |
| `traveling_outdoor` | 旅行・アウトドア |
| `vehicle` | 乗り物 |
| `sports` | スポーツ |
| `society_politics_news` | 社会・政治・時事 |
| `technology_craft` | 技術・工作 |
| `commentary_lecture` | 解説・講座 |
| `anime` | アニメ |
| `game` | ゲーム |
| `other` | その他 |

这是当日接口响应记录，不是应用内置的固定目录。应用每次取服务器目录，新增分区无需修改中文映射表。目录失败、为空或格式异常时显示错误和重试，不回退到伪造分区。“全部”仅表示不施加分区过滤，是本地操作项。

接口路径与结构同时参考 [niconicojs 的 genres.ts](https://github.com/kongyo2/niconicojs/blob/main/src/genres.ts)。首页/搜索分区与排行榜 BFF 的榜单目录不是同一份数据，不能用其中一份冒充另一份。

## 中文显示与请求原文

数据层保存服务器原始 `key` 和 `label`；分区的中文显示使用现有 Bilibili Index-Translate 翻译流程，受自动翻译开关控制。翻译失败保留原文，不生成假译名。翻译文本只影响显示，不能参与接口过滤，也不能替换用户自由输入的关键词。

Snapshot 使用原始 `label` 进行完全一致匹配，例如：

```text
filters[genre.keyword][0]=音楽・サウンド
```

实际请求由 HttpUrl 编码参数。这里不传 `music_sound`，也不把分区改写成 `filters[tagsExact][0]`。用户输入保留在 `q`，分区作为单独过滤条件；同一请求链的后续分页继续使用相同原文分区和发布时间窗口。

[Niconico 官方 Snapshot 文档](https://site.nicovideo.jp/search-api-docs/snapshot) 明列 `genre` 和 `genre.keyword`，其中后者是分区完全一致过滤字段。

## 真实过滤探测

2026-12-08 使用 Snapshot 真实搜索接口，空关键词、`_sort=-startTime`、`filters[startTime][gte]=2026-12-01T00:00:00Z`，分别加入下列原文分区过滤。探测额外请求 `genre` 字段以检查返回结果：

| 原文过滤值 | HTTP | 本次 totalCount | 检查的样本 |
| --- | --- | --- | --- |
| ゲーム | 200 | 8297 | 前 3 条 `genre` 均为 `ゲーム` |
| 音楽・サウンド | 200 | 3288 | 前 2 条 `genre` 均为 `音楽・サウンド` |
| 技術・工作 | 200 | 176 | 前 2 条 `genre` 均为 `技術・工作` |

数量反映当次索引结果，会随时间变化。没有逐一验证所有 16 个分区的内容。此探测确认了官方目录原文与 Snapshot 完全一致过滤的兼容方式，不代表所有返回视频均可播放或无账号限制。

单元测试覆盖目录原文/key 解析、新增分区兼容、异常及空目录拒绝、HTTP 失败后重试，以及 Snapshot 原文过滤、自由关键词保留、无分区请求和分页一致性。实际测试执行结果见 [VALIDATION.md](VALIDATION.md)。
