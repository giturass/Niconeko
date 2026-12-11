package io.ericlee.niconeko.data

import io.ericlee.niconeko.data.translation.TranslationApiConfig
import kotlinx.serialization.Serializable

@Serializable
enum class CreatorType { User, Channel }

/** Stable service identity. Names may be absent in Snapshot search results until resolved. */
@Serializable
data class Creator(
    val id: String,
    val name: String,
    val iconUrl: String = "",
    val type: CreatorType = CreatorType.User,
) {
    val key: String get() = "${type.name}:$id"
    val isValid: Boolean get() = id.matches(Regex("[1-9][0-9]{0,18}")) && id.toLongOrNull() != null
}

@Serializable
data class Video(
    val id: String,
    val title: String,
    val thumbnailUrl: String,
    val description: String = "",
    val tags: List<String> = emptyList(),
    val viewCount: Long = 0,
    val commentCount: Long = 0,
    val likeCount: Long = 0,
    val durationSeconds: Int = 0,
    val publishedAt: String = "",
    val author: String = "",
    val countsKnown: Boolean = true,
    val creator: Creator? = null,
) {
    /** Shared display record for the single playback slot; live IDs never enter video action APIs. */
    val isLive: Boolean get() = Regex("lv[1-9][0-9]{0,18}").matches(id) && id.drop(2).toLongOrNull() != null
    val watchUrl: String get() = if (isLive) "https://live.nicovideo.jp/watch/$id" else "https://www.nicovideo.jp/watch/$id"
}

enum class SearchScope(val label: String) {
    Keyword("关键词"),
    Tag("标签"),
}

enum class VideoSort(val label: String, val sortKey: String, val sortOrder: String) {
    Hot("综合热门", "hot", "none"),
    Popular("播放最多", "viewCount", "desc"),
    Newest("最新发布", "registeredAt", "desc"),
    Comments("评论最多", "commentCount", "desc"),
    Likes("点赞最多", "likeCount", "desc"),
}

enum class ThemeMode(val label: String) {
    System("跟随系统"), Light("浅色"), Dark("深色")
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.System,
    val dynamicColor: Boolean = true,
    val autoTranslate: Boolean = true,
    val compactCards: Boolean = true,
    val translationApi: TranslationApiConfig = TranslationApiConfig(),
    val translateComments: Boolean = false,
    val translateOutgoingToJapanese: Boolean = false,
)

data class FeedState(
    val videos: List<Video> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val hasMore: Boolean = false,
    val totalCount: Int = 0,
    val query: String = "",
    val scope: SearchScope = SearchScope.Keyword,
    val category: String = "全部",
    val sort: VideoSort = VideoSort.Hot,
)

internal val videoIdPattern = Regex("(?:sm|nm|so)?[0-9]+")
