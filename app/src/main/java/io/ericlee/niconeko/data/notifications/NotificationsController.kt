package io.ericlee.niconeko.data.notifications

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class NotificationsState(
    val accountRevision: Long = Long.MIN_VALUE,
    val items: List<NotificationItem> = emptyList(),
    val hasUnread: Boolean? = null,
    val unreadCount: Int? = null,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val requiresLogin: Boolean = false,
    val error: String? = null,
    val markingRead: Set<String> = emptySet(),
)

/** Main-thread owner; inbox reads and user-requested writes belong to one verified account revision. */
class NotificationsController(
    private val scope: CoroutineScope,
    private val source: NotificationSource,
    private val onReceived: (String, Long, List<NotificationItem>) -> Unit = { _, _, _ -> },
) {
    private val mutableState = MutableStateFlow(NotificationsState())
    val state = mutableState.asStateFlow()
    private var userId: String? = null
    private var revision = Long.MIN_VALUE
    private var selected = false
    private var foreground = false
    private var epoch = 0L
    private var pageGeneration = 0L
    private var bellGeneration = 0L
    private var nextOffset: Int? = null
    private var pagesRead = 0
    private var pageJob: Job? = null
    private var bellJob: Job? = null
    private var pollJob: Job? = null
    private val writes = mutableMapOf<String, Job>()

    fun accountChanged(userId: String?, accountRevision: Long) {
        if (this.userId == userId && revision == accountRevision) return
        cancelRequests()
        epoch += 1
        this.userId = userId
        revision = accountRevision
        nextOffset = null
        pagesRead = 0
        mutableState.value = NotificationsState(accountRevision = revision, requiresLogin = userId == null)
        if (foreground && userId != null) {
            refreshUnread()
            refresh()
        }
    }

    fun foregroundActive(active: Boolean) {
        if (foreground == active) return
        foreground = active
        pollJob?.cancel()
        pollJob = null
        if (!active) {
            cancelRequests()
            return
        }
        refreshUnread()
        if (selected || state.value.items.isEmpty()) refresh(preservePages = state.value.items.isNotEmpty())
        pollJob = scope.launch {
            while (true) {
                delay(60_000)
                refreshUnread()
                if (selected && pageJob?.isActive != true && writes.isEmpty()) refresh(preservePages = true)
            }
        }
    }

    fun select(active: Boolean) {
        if (selected == active) return
        selected = active
        cancelPage()
        if (active) {
            refreshUnread()
            refresh(preservePages = state.value.items.isNotEmpty())
        }
    }

    fun refreshUnread() {
        if (!foreground || userId == null || bellJob?.isActive == true) return
        val operation = ++bellGeneration
        val accountEpoch = epoch
        val session = source.captureSession()
        bellJob = scope.launch {
            try {
                val unread = source.bell(sessionCookie = session)
                if (accountEpoch == epoch && operation == bellGeneration) {
                    mutableState.value = state.value.copy(hasUnread = unread)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (accountEpoch == epoch && operation == bellGeneration) {
                    mutableState.value = state.value.copy(hasUnread = null,
                        requiresLogin = state.value.requiresLogin || (error as? NotificationsException)?.requiresLogin == true)
                }
            } finally { if (accountEpoch == epoch && operation == bellGeneration) bellJob = null }
        }
    }

    fun refresh(preservePages: Boolean = false) {
        if (!foreground || userId == null) return
        cancelPage()
        if (!preservePages) {
            nextOffset = null
            pagesRead = 0
        }
        readPage(0, reset = !preservePages, refreshHead = preservePages)
    }

    fun loadMore() {
        if (!foreground || !selected || userId == null || state.value.requiresLogin || pageJob?.isActive == true) return
        val offset = nextOffset ?: return
        if (pagesRead >= MAX_PAGES) {
            mutableState.value = state.value.copy(hasMore = false, error = "已达到消息通知的分页上限。")
            return
        }
        readPage(offset, reset = false)
    }

    private fun readPage(offset: Int, reset: Boolean, refreshHead: Boolean = false) {
        val requestedUser = userId ?: return
        val session = source.captureSession()
        val accountEpoch = epoch
        val operation = ++pageGeneration
        mutableState.value = state.value.copy(loading = reset, loadingMore = !reset && !refreshHead, error = null)
        pageJob = scope.launch {
            try {
                val page = source.page(offset = offset, sessionCookie = session)
                if (accountEpoch != epoch || operation != pageGeneration) return@launch
                if (page.nextOffset?.let { it <= offset || page.items.isEmpty() } == true) {
                    throw NotificationsException("消息通知分页数据异常，请刷新后重试。")
                }
                val previous = state.value.items
                if (refreshHead && pagesRead > 0) {
                    val oldIndexes = previous.withIndex().associate { it.value.id to it.index }
                    val anchor = page.items.withIndex().firstOrNull { it.value.id in oldIndexes }
                    nextOffset = if (anchor != null && nextOffset != null && page.nextOffset != null) {
                        (nextOffset!! + anchor.index - oldIndexes.getValue(anchor.value.id)).coerceAtLeast(page.nextOffset)
                    } else {
                        pagesRead = 1
                        page.nextOffset
                    }
                } else {
                    nextOffset = page.nextOffset
                    pagesRead += 1
                }
                val merged = if (reset) page.items else if (refreshHead) {
                    val old = previous.associateBy { it.id }
                    val oldIndexes = previous.withIndex().associate { it.value.id to it.index }
                    val covered = page.items.mapNotNull { oldIndexes[it.id] }.maxOrNull() ?: -1
                    val currentIds = page.items.map { it.id }.toSet()
                    page.items.map { item -> if (old[item.id]?.read == true) item.copy(read = true) else item } +
                        previous.filterIndexed { index, item -> index > covered || item.id in currentIds }
                } else previous + page.items
                val items = merged.distinctBy { it.id }.sortedByDescending {
                    runCatching { java.time.OffsetDateTime.parse(it.createdAt).toInstant().toEpochMilli() }.getOrDefault(Long.MIN_VALUE)
                }
                mutableState.value = state.value.copy(items = items.take(2_000), hasMore = nextOffset != null, requiresLogin = false)
                onReceived(requestedUser, revision, page.items)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (accountEpoch == epoch && operation == pageGeneration) mutableState.value = state.value.copy(
                    error = (error as? NotificationsException)?.message ?: "消息通知加载失败，请重试。",
                    requiresLogin = (error as? NotificationsException)?.requiresLogin == true)
            } finally {
                if (accountEpoch == epoch && operation == pageGeneration) {
                    pageJob = null
                    mutableState.value = state.value.copy(loading = false, loadingMore = false)
                }
            }
        }
    }

    fun markRead(id: String) {
        if (!foreground || userId == null || state.value.requiresLogin || id in writes) return
        val item = state.value.items.firstOrNull { it.id == id } ?: return
        if (item.read) return
        cancelPage()
        val accountEpoch = epoch
        val requestedUser = userId ?: return
        val session = source.captureSession()
        mutableState.value = state.value.copy(markingRead = state.value.markingRead + id, error = null)
        val write = scope.launch(start = CoroutineStart.LAZY) {
            try {
                source.markRead(id, sessionCookie = session)
                if (accountEpoch != epoch) return@launch
                val updated = item.copy(read = true)
                mutableState.value = state.value.copy(items = state.value.items.map { if (it.id == id) updated else it })
                onReceived(requestedUser, revision, listOf(updated))
                bellGeneration += 1
                bellJob?.cancel()
                bellJob = null
                refreshUnread()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (accountEpoch == epoch) mutableState.value = state.value.copy(
                    error = (error as? NotificationsException)?.message ?: "未能确认消息已读，请重试。",
                    requiresLogin = state.value.requiresLogin || (error as? NotificationsException)?.requiresLogin == true)
            } finally {
                if (accountEpoch == epoch) {
                    writes.remove(id)
                    mutableState.value = state.value.copy(markingRead = state.value.markingRead - id)
                }
            }
        }
        writes[id] = write
        write.start()
    }

    private fun cancelPage() {
        pageGeneration += 1
        pageJob?.cancel()
        pageJob = null
        mutableState.value = state.value.copy(loading = false, loadingMore = false)
    }

    private fun cancelRequests() {
        epoch += 1
        cancelPage()
        bellGeneration += 1
        bellJob?.cancel()
        bellJob = null
        writes.values.toList().forEach { it.cancel() }
        writes.clear()
        mutableState.value = state.value.copy(markingRead = emptySet())
    }

    companion object { private const val MAX_PAGES = 100 }
}
