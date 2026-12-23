package io.ericlee.niconeko.data.notifications

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class NotificationErrorKind {
    Refresh,
    LoadMore,
    MarkRead,
}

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
    val errorKind: NotificationErrorKind? = null,
    val markingRead: Set<String> = emptySet(),
)

/** Main-thread owner; inbox reads and user-requested writes belong to one verified account revision. */
class NotificationsController(
    private val scope: CoroutineScope,
    private val source: NotificationSource,
    private val onReceived: (String, List<NotificationItem>) -> Unit = { _, _ -> },
) {
    private enum class PageLoadMode {
        Reset,
        Append,
        HeadSync,
    }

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
    private val confirmedReadIds = LinkedHashSet<String>()

    fun accountChanged(userId: String?, accountRevision: Long) {
        if (this.userId == userId && revision == accountRevision) return
        cancelRequests()
        epoch += 1
        this.userId = userId
        revision = accountRevision
        nextOffset = null
        pagesRead = 0
        confirmedReadIds.clear()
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
        if (selected || state.value.items.isEmpty()) refresh()
        pollJob = scope.launch {
            while (true) {
                delay(60_000)
                refreshUnread()
                if (selected && pageJob?.isActive != true && writes.isEmpty()) refreshHead()
            }
        }
    }

    fun select(active: Boolean) {
        if (selected == active) return
        selected = active
        cancelPage()
        if (active) {
            refreshUnread()
            refresh()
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

    fun refresh() {
        if (!foreground || userId == null) return
        cancelPage()
        readPage(0, PageLoadMode.Reset)
    }

    private fun refreshHead() {
        if (!foreground || userId == null || pageJob?.isActive == true) return
        if (state.value.items.isEmpty()) {
            readPage(0, PageLoadMode.Reset)
        } else {
            readPage(0, PageLoadMode.HeadSync)
        }
    }

    fun loadMore() {
        if (!foreground || !selected || userId == null || state.value.requiresLogin || pageJob?.isActive == true) return
        val offset = nextOffset ?: return
        if (pagesRead >= MAX_PAGES) {
            mutableState.value = state.value.copy(
                hasMore = false,
                error = "已达到消息通知的分页上限。",
                errorKind = NotificationErrorKind.LoadMore,
            )
            return
        }
        readPage(offset, PageLoadMode.Append)
    }

    private fun readPage(offset: Int, mode: PageLoadMode) {
        val requestedUser = userId ?: return
        val session = source.captureSession()
        val accountEpoch = epoch
        val operation = ++pageGeneration
        when (mode) {
            PageLoadMode.Reset -> mutableState.value = state.value.copy(
                loading = true,
                loadingMore = false,
                error = null,
                errorKind = null,
            )
            PageLoadMode.Append -> mutableState.value = state.value.copy(
                loading = false,
                loadingMore = true,
                error = null,
                errorKind = null,
            )
            PageLoadMode.HeadSync -> Unit
        }
        pageJob = scope.launch {
            try {
                val page = source.page(offset = offset, sessionCookie = session)
                if (accountEpoch != epoch || operation != pageGeneration) return@launch
                if (page.nextOffset?.let { it <= offset || page.items.isEmpty() } == true) {
                    throw NotificationsException("消息通知分页数据异常，请刷新后重试。")
                }
                val normalized = applyConfirmedReads(page.items)
                when (mode) {
                    PageLoadMode.Reset -> {
                        nextOffset = page.nextOffset
                        pagesRead = 1
                        val existingReadIds = state.value.items.asSequence().filter { it.read }.map { it.id }.toHashSet()
                        val merged = normalized.map { item ->
                            if (!item.read && item.id in existingReadIds) item.copy(read = true) else item
                        }.distinctBy { it.id }
                        mutableState.value = state.value.copy(
                            items = merged,
                            hasMore = nextOffset != null,
                            requiresLogin = false,
                            error = null,
                            errorKind = null,
                        )
                        onReceived(requestedUser, merged)
                    }
                    PageLoadMode.Append -> {
                        nextOffset = page.nextOffset
                        pagesRead += 1
                        val merged = mergeAppended(state.value.items, normalized)
                        mutableState.value = state.value.copy(
                            items = merged,
                            hasMore = nextOffset != null,
                            requiresLogin = false,
                            error = null,
                            errorKind = null,
                        )
                        onReceived(requestedUser, normalized)
                    }
                    PageLoadMode.HeadSync -> {
                        val existing = state.value.items
                        val existingById = existing.associateBy { it.id }
                        val head = normalized.map { incoming ->
                            val prev = existingById[incoming.id]
                            if (prev != null && prev.read && !incoming.read) incoming.copy(read = true) else incoming
                        }.distinctBy { it.id }
                        val headIds = head.mapTo(HashSet()) { it.id }
                        val tail = existing.filterNot { it.id in headIds }
                        val inserted = head.count { it.id !in existingById }
                        if (pagesRead <= 1) {
                            nextOffset = page.nextOffset
                            pagesRead = 1
                        } else {
                            nextOffset = nextOffset?.let { it + inserted }
                        }
                        mutableState.value = state.value.copy(
                            items = head + tail,
                            hasMore = nextOffset != null,
                            requiresLogin = false,
                        )
                        onReceived(requestedUser, head)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (accountEpoch == epoch && operation == pageGeneration) {
                    val requiresLogin = (error as? NotificationsException)?.requiresLogin == true
                    val message = (error as? NotificationsException)?.message ?: "消息通知加载失败，请重试。"
                    when (mode) {
                        PageLoadMode.Reset -> mutableState.value = state.value.copy(
                            error = message,
                            errorKind = NotificationErrorKind.Refresh,
                            requiresLogin = requiresLogin,
                        )
                        PageLoadMode.Append -> mutableState.value = state.value.copy(
                            error = message,
                            errorKind = NotificationErrorKind.LoadMore,
                            requiresLogin = requiresLogin,
                        )
                        PageLoadMode.HeadSync -> if (requiresLogin) {
                            mutableState.value = state.value.copy(
                                error = message,
                                errorKind = NotificationErrorKind.Refresh,
                                requiresLogin = true,
                            )
                        }
                    }
                }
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
        val clearActionError = state.value.errorKind == NotificationErrorKind.MarkRead
        mutableState.value = state.value.copy(
            markingRead = state.value.markingRead + id,
            error = if (clearActionError) null else state.value.error,
            errorKind = if (clearActionError) null else state.value.errorKind,
        )
        val write = scope.launch(start = CoroutineStart.LAZY) {
            try {
                source.markRead(id, sessionCookie = session)
                if (accountEpoch != epoch) return@launch
                recordConfirmedRead(id)
                val latest = state.value.items.firstOrNull { it.id == id } ?: item
                val updated = latest.copy(read = true)
                mutableState.value = state.value.copy(
                    items = state.value.items.map { if (it.id == id) it.copy(read = true) else it },
                )
                onReceived(requestedUser, listOf(updated))
                bellGeneration += 1
                bellJob?.cancel()
                bellJob = null
                refreshUnread()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (accountEpoch == epoch) mutableState.value = state.value.copy(
                    error = (error as? NotificationsException)?.message ?: "未能确认消息已读，请重试。",
                    errorKind = NotificationErrorKind.MarkRead,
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

    private fun recordConfirmedRead(id: String) {
        confirmedReadIds.remove(id)
        confirmedReadIds.add(id)
        while (confirmedReadIds.size > MAX_CONFIRMED_READ_IDS) {
            val iterator = confirmedReadIds.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
    }

    private fun applyConfirmedReads(items: List<NotificationItem>): List<NotificationItem> {
        if (confirmedReadIds.isEmpty()) return items
        return items.map { item ->
            if (!item.read && item.id in confirmedReadIds) item.copy(read = true) else item
        }
    }

    private fun mergeAppended(
        existing: List<NotificationItem>,
        incoming: List<NotificationItem>,
    ): List<NotificationItem> {
        val incomingReadIds = incoming.asSequence().filter { it.read }.map { it.id }.toHashSet()
        val updatedExisting = if (incomingReadIds.isEmpty()) existing else existing.map { item ->
            if (!item.read && item.id in incomingReadIds) item.copy(read = true) else item
        }
        val existingIds = updatedExisting.mapTo(HashSet()) { it.id }
        val additions = incoming.filterNot { it.id in existingIds }.distinctBy { it.id }
        return updatedExisting + additions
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

    companion object {
        private const val MAX_PAGES = 100
        private const val MAX_CONFIRMED_READ_IDS = 2048
    }
}
