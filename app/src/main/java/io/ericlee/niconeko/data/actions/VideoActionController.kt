package io.ericlee.niconeko.data.actions

import io.ericlee.niconeko.data.Video
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive

data class VideoActionState(
    val video: Video,
    val liked: Boolean? = null,
    val watchLater: Boolean? = null,
    val favorite: Boolean? = null,
    val loading: Boolean = false,
    val updating: Boolean = false,
    val error: String? = null,
    val requiresLogin: Boolean = false,
)

data class FavoriteDialogState(
    val video: Video,
    val loading: Boolean = false,
    val updating: Boolean = false,
    val lists: List<FavoriteList> = emptyList(),
    val memberships: Set<String> = emptySet(),
    val error: String? = null,
)

data class ActionFeedback(val message: String, val requiresLogin: Boolean = false)

/** Main-thread state owner. Unknown or canceled writes must be queried again before toggling. */
class VideoActionController(
    private val scope: CoroutineScope,
    private val source: VideoActionSource,
    private val onChanged: () -> Unit = {},
) {
    private val mutableState = MutableStateFlow<Map<String, VideoActionState>>(emptyMap())
    val state = mutableState.asStateFlow()
    private val mutableDialog = MutableStateFlow<FavoriteDialogState?>(null)
    val favoriteDialog = mutableDialog.asStateFlow()
    private val mutableFeedback = MutableStateFlow<ActionFeedback?>(null)
    val feedback = mutableFeedback.asStateFlow()
    private var revision = -1L
    private var authenticated = false
    private var selected: Video? = null
    private var generation = 0L
    private var favoritesRevision = 0L
    private var job: Job? = null
    private var favoriteOnlyJob = false

    fun accountChanged(revision: Long, authenticated: Boolean) {
        if (this.revision == revision && this.authenticated == authenticated) return
        invalidate()
        this.revision = revision
        this.authenticated = authenticated
        mutableState.value = emptyMap()
        mutableDialog.value = null
        mutableFeedback.value = null
        selected?.let(::refresh)
    }

    fun select(video: Video?) {
        if (selected?.id == video?.id) { selected = video; return }
        invalidate()
        mutableDialog.value = null
        selected = video
        if (video != null) refresh(video)
    }

    fun refresh(video: Video) {
        if (job?.isActive == true) return
        if (!authenticated) {
            put(VideoActionState(video, requiresLogin = true))
            return
        }
        val operation = ++generation
        put(VideoActionState(video, loading = true))
        job = scope.launch {
            try {
                coroutineScope {
                    launch { readStatus(video, operation, "点赞") { source.statusLike(video.id) } }
                    launch { readStatus(video, operation, "稍后再看") { source.statusWatchLater(video.id) } }
                    launch { readStatus(video, operation, "收藏") { source.statusFavorite(video.id) } }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { fail(video, operation, error, "视频操作状态加载失败，请重试。", notify = false) }
            finally { finish(video.id, operation) }
        }
    }

    fun toggleLike(video: Video) = toggle(video, like = true)
    fun toggleWatchLater(video: Video) = toggle(video, like = false)
    fun setWatchLater(video: Video, desired: Boolean) = toggle(video, like = false, explicitDesired = desired)

    fun seedLiked(video: Video, liked: Boolean) {
        if (!authenticated) return
        val current = state.value[video.id]
        if (current?.updating == true) return
        val base = current ?: VideoActionState(video)
        if (base.liked == null) {
            put(base.copy(liked = liked, requiresLogin = false))
        }
    }

    private fun toggle(video: Video, like: Boolean, explicitDesired: Boolean? = null) {
        if (!requireLogin() || job?.isActive == true) return
        val operation = ++generation
        val current = state.value[video.id] ?: VideoActionState(video)
        put(current.copy(updating = true, error = null))
        job = scope.launch {
            var attemptedWrite = false
            try {
                var known = current
                val desired = if (explicitDesired != null) {
                    explicitDesired
                } else {
                    val existing = if (like) known.liked else known.watchLater
                    if (existing == null) {
                        val remote = if (like) source.statusLike(video.id) else source.statusWatchLater(video.id)
                        ensureActive()
                        known = if (like) known.copy(liked = remote) else known.copy(watchLater = remote)
                        if (remote) {
                            if (operation == generation) {
                                known = known.copy(favorite = state.value[video.id]?.favorite)
                                put(known.copy(updating = true, requiresLogin = false, error = null))
                                mutableFeedback.value = ActionFeedback(
                                    if (like) "该视频已点赞，再次点击可取消"
                                    else "已在账号稍后再看，再次点击可移出",
                                )
                            }
                            return@launch
                        }
                        true
                    } else {
                        !existing
                    }
                }
                ensureActive()
                attemptedWrite = true
                val confirmed = if (like) source.setLike(video.id, desired) else source.setWatchLater(video.id, desired)
                if (operation == generation) {
                    known = known.copy(favorite = state.value[video.id]?.favorite)
                    put(if (like) known.copy(liked = confirmed, updating = true, requiresLogin = false, error = null)
                        else known.copy(watchLater = confirmed, updating = true, requiresLogin = false, error = null))
                    onChanged()
                    mutableFeedback.value = ActionFeedback(if (like) {
                        if (confirmed) "已点赞" else "已取消点赞"
                    } else if (confirmed) "已加入账号稍后再看" else "已移出账号稍后再看")
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                fail(video, operation, error, "未能确认操作结果，请刷新状态后重试。")
                if (attemptedWrite && operation == generation) onChanged()
            }
            finally { finish(video.id, operation) }
        }
    }

    fun openFavorites(video: Video) {
        if (!requireLogin() || job?.isActive == true) return
        mutableDialog.value = FavoriteDialogState(video, loading = true)
        loadFavorites(video)
    }

    private fun loadFavorites(video: Video) {
        val operation = ++generation
        job = scope.launch {
            try {
                val snapshot = source.favoriteLists(video.id)
                if (operation == generation) {
                    mutableDialog.value = FavoriteDialogState(video, lists = snapshot.lists, memberships = snapshot.memberships)
                    put((state.value[video.id] ?: VideoActionState(video)).copy(favorite = snapshot.memberships.isNotEmpty(), error = null, requiresLogin = false))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (operation == generation) mutableDialog.value = mutableDialog.value?.copy(error = message(error, "收藏夹加载失败，请重试。"))
            } finally {
                finish(video.id, operation)
                if (operation == generation) mutableDialog.value = mutableDialog.value?.copy(loading = false)
            }
        }
    }

    fun toggleFavoriteList(listId: String) {
        val current = favoriteDialog.value ?: return
        if (!requireLogin() || current.loading || current.updating || current.error != null || job?.isActive == true ||
            current.lists.none { it.id == listId }) return
        val operation = ++generation
        mutableDialog.value = current.copy(updating = true)
        put((state.value[current.video.id] ?: VideoActionState(current.video)).copy(updating = true))
        job = scope.launch {
            try {
                val desired = listId !in current.memberships
                source.setFavorite(current.video.id, listId, desired)
                // Query all lists again: cancellation and membership changes cannot be inferred locally.
                val snapshot = source.favoriteLists(current.video.id)
                if (operation == generation) {
                    mutableDialog.value = current.copy(lists = snapshot.lists, memberships = snapshot.memberships)
                    put((state.value[current.video.id] ?: VideoActionState(current.video)).copy(favorite = snapshot.memberships.isNotEmpty(), requiresLogin = false, error = null))
                    onChanged()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                fail(current.video, operation, error, "未能确认收藏结果，请重新加载收藏夹。", notify = false)
                if (operation == generation) {
                    mutableDialog.value = current.copy(error = message(error, "未能确认收藏结果，请重新加载收藏夹。"))
                    onChanged()
                }
            } finally {
                finish(current.video.id, operation)
                if (operation == generation) mutableDialog.value = mutableDialog.value?.copy(updating = false)
            }
        }
    }

    fun createFavoriteList(name: String) {
        val current = favoriteDialog.value ?: return
        if (!requireLogin() || current.loading || current.updating || current.error != null || job?.isActive == true) return
        val operation = ++generation
        mutableDialog.value = current.copy(updating = true)
        job = scope.launch {
            var created: FavoriteList? = null
            try {
                val confirmed = source.createFavoriteList(name)
                created = confirmed
                ensureActive()
                val snapshot = source.favoriteLists(current.video.id)
                if (snapshot.lists.none { it.id == confirmed.id }) {
                    throw VideoActionException("新收藏夹尚未出现在列表中。")
                }
                if (operation == generation) {
                    mutableDialog.value = current.copy(lists = snapshot.lists, memberships = snapshot.memberships)
                    onChanged()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (operation == generation) {
                    mutableDialog.value = current.copy(error = if (created != null) {
                        "收藏夹已创建，但列表读取失败，请重新读取收藏夹。\n${message(error, "收藏夹列表暂不可用。")}"
                    } else message(error, "未能确认新建收藏夹结果，请重新读取收藏夹。"))
                    onChanged()
                }
            } finally {
                finish(current.video.id, operation)
                if (operation == generation) mutableDialog.value = mutableDialog.value?.copy(updating = false)
            }
        }
    }

    fun deleteFavoriteList(listId: String) {
        val current = favoriteDialog.value ?: return
        val list = current.lists.firstOrNull { it.id == listId } ?: return
        if (!requireLogin() || current.loading || current.updating || current.error != null || job?.isActive == true) return
        val operation = ++generation
        invalidateFavoriteCache()
        favoriteOnlyJob = true
        mutableDialog.value = current.copy(updating = true)
        put((state.value[current.video.id] ?: VideoActionState(current.video)).copy(updating = true))
        job = scope.launch {
            try {
                source.deleteFavoriteList(listId)
                ensureActive()
                val snapshot = source.favoriteLists(current.video.id)
                if (snapshot.lists.any { it.id == listId }) {
                    throw VideoActionException("收藏夹删除结果尚未确认，请重新加载收藏夹。")
                }
                if (operation == generation) {
                    invalidateFavoriteCache()
                    mutableDialog.value = current.copy(lists = snapshot.lists, memberships = snapshot.memberships)
                    put((state.value[current.video.id] ?: VideoActionState(current.video)).copy(
                        favorite = snapshot.memberships.isNotEmpty(), error = null, requiresLogin = false))
                    mutableFeedback.value = ActionFeedback("已删除收藏夹“${list.name}”")
                    onChanged()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (operation == generation) {
                    invalidateFavoriteCache()
                    put((state.value[current.video.id] ?: VideoActionState(current.video)).copy(favorite = null,
                        error = message(error, "收藏夹删除结果未确认，请重新加载。"),
                        requiresLogin = (error as? VideoActionException)?.requiresLogin == true))
                    mutableDialog.value = current.copy(error = message(error, "收藏夹删除结果未确认，请重新加载。"))
                    mutableFeedback.value = ActionFeedback(message(error, "收藏夹删除结果未确认，请重新加载。"),
                        (error as? VideoActionException)?.requiresLogin == true)
                    onChanged()
                }
            } finally {
                finish(current.video.id, operation)
                if (operation == generation) mutableDialog.value = mutableDialog.value?.copy(updating = false)
            }
        }
    }

    /** Remote list management invalidates only membership; delayed old reads cannot restore it. */
    fun invalidateFavorites() {
        invalidateFavoriteCache()
        val video = selected ?: return
        if (!authenticated || job?.isActive == true) return
        val operation = ++generation
        favoriteOnlyJob = true
        put((state.value[video.id] ?: VideoActionState(video)).copy(loading = true))
        job = scope.launch {
            try { readStatus(video, operation, "收藏") { source.statusFavorite(video.id) } }
            finally { finish(video.id, operation) }
        }
    }

    private fun invalidateFavoriteCache() {
        favoritesRevision += 1
        mutableState.value = state.value.mapValues { (_, value) -> value.copy(favorite = null) }
    }

    fun dismissFavoriteDialog() {
        if (favoriteDialog.value != null) { invalidate(); mutableDialog.value = null }
    }
    fun dismissFeedback() { mutableFeedback.value = null }

    fun cancel() { invalidate(); mutableDialog.value = null }

    private fun requireLogin(): Boolean {
        if (!authenticated) mutableFeedback.value = ActionFeedback("点赞、发送弹幕、稍后再看和账号收藏需要登录。", true)
        return authenticated
    }
    private suspend fun readStatus(video: Video, operation: Long, label: String, read: suspend () -> Boolean) {
        val favoriteOperation = favoritesRevision
        try {
            val value = read()
            if (operation == generation && (label != "收藏" || favoriteOperation == favoritesRevision)) {
                val current = state.value[video.id] ?: return
                put(when (label) {
                    "点赞" -> current.copy(liked = value)
                    "稍后再看" -> current.copy(watchLater = value)
                    else -> current.copy(favorite = value)
                })
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (operation == generation && (label != "收藏" || favoriteOperation == favoritesRevision)) {
                val current = state.value[video.id] ?: return
                val detail = "$label：${message(error, "状态读取失败，请重试。") }"
                put(current.copy(error = listOfNotNull(current.error, detail).joinToString("\n"),
                    requiresLogin = current.requiresLogin || (error as? VideoActionException)?.requiresLogin == true))
            }
        }
    }
    private fun fail(video: Video, operation: Long, error: Exception, fallback: String, notify: Boolean = true) {
        if (operation != generation) return
        val message = message(error, fallback)
        val requiresLogin = (error as? VideoActionException)?.requiresLogin == true
        put(VideoActionState(video, error = message, requiresLogin = requiresLogin))
        if (notify) mutableFeedback.value = ActionFeedback(message, requiresLogin)
    }
    private fun message(error: Exception, fallback: String) = (error as? IOException)?.message ?: fallback

    private fun finish(id: String, operation: Long) {
        if (operation != generation) return
        job = null
        favoriteOnlyJob = false
        state.value[id]?.let { put(it.copy(loading = false, updating = false)) }
    }
    private fun invalidate() {
        generation += 1
        val onlyFavorite = favoriteOnlyJob
        favoriteOnlyJob = false
        if (state.value.values.any { it.updating } || favoriteDialog.value?.updating == true) onChanged()
        job?.cancel()
        job = null
        mutableState.value = state.value.mapValues { (_, value) ->
            if (value.loading || value.updating) {
                if (onlyFavorite) value.copy(favorite = null, loading = false, updating = false)
                else VideoActionState(value.video)
            } else value
        }
    }
    private fun put(value: VideoActionState) {
        mutableState.value = (state.value.filterKeys { it != value.video.id } + (value.video.id to value)).entries
            .toList().takeLast(256).associate { it.toPair() }
    }
}
