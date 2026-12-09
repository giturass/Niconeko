package io.ericlee.niconeko.data

/** Explicit topic shortcuts; free-form search text is never silently translated. */
data class SearchTopic(val label: String, val query: String)

val suggestedSearchTopics = listOf(
    SearchTopic("初音未来", "初音ミク"),
    SearchTopic("东方", "東方"),
    SearchTopic("翻唱", "歌ってみた"),
    SearchTopic("术力口", "VOCALOID"),
    SearchTopic("游戏实况", "ゲーム実況"),
    SearchTopic("音 MAD", "音MAD"),
    SearchTopic("动画", "アニメ"),
    SearchTopic("舞蹈", "踊ってみた"),
    SearchTopic("虚拟主播", "VTuber"),
    SearchTopic("重音 Teto", "重音テト"),
)

/** Call only after the user picks a curated suggestion, rather than on arbitrary input. */
fun queryForTopic(topic: SearchTopic): String = topic.query.trim()
