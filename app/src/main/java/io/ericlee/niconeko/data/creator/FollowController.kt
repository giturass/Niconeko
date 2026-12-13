package io.ericlee.niconeko.data.creator

import io.ericlee.niconeko.data.Creator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class FollowState(
    val creator: Creator? = null,
    val following: Boolean? = null,
    val loading: Boolean = false,
    val updating: Boolean = false,
    val error: String? = null,
    val requiresLogin: Boolean = false,
    val supported: Boolean = false,
)

/** Main-thread owner. Every selection/account change invalidates outstanding results. */
class FollowController(
    private val scope: CoroutineScope,
    private val source: FollowSource,
    private val onFollowUpdated: (Creator, Boolean) -> Unit = { _, _ -> },
    private val onChanged: () -> Unit = {},
) {
    private val mutableState = MutableStateFlow(FollowState())
    val state: StateFlow<FollowState> = mutableState.asStateFlow()
    private var revision = -1L
    private var authenticated = false
    private var generation = 0L
    private var job: Job? = null

    fun select(creator: Creator?, accountRevision: Long, authenticated: Boolean) {
        val current = state.value
        if (current.creator?.id == creator?.id && current.creator?.type == creator?.type &&
            revision == accountRevision && this.authenticated == authenticated) {
            mutableState.value = current.copy(creator = creator)
            return
        }
        invalidate()
        revision = accountRevision
        this.authenticated = authenticated
        val supported = creator != null && creator.isValid
        mutableState.value = FollowState(creator = creator, supported = supported,
            requiresLogin = supported && !authenticated)
        if (supported && authenticated) refresh()
    }

    fun refresh() {
        val current = state.value
        if (!current.supported || !authenticated || current.loading || current.updating) return
        val creator = current.creator ?: return
        invalidate()
        val operation = generation
        mutableState.value = current.copy(following = null, loading = true, error = null, requiresLogin = false)
        job = scope.launch {
            try {
                val following = source.status(creator)
                if (operation == generation) mutableState.value = state.value.copy(following = following)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { fail(operation, error, mutation = false) }
            finally { if (operation == generation) { job = null; mutableState.value = state.value.copy(loading = false) } }
        }
    }

    fun toggle() {
        val current = state.value
        if (!current.supported || !authenticated || current.requiresLogin || current.loading || current.updating) return
        val creator = current.creator ?: return
        val desired = !(current.following ?: return)
        invalidate()
        val operation = generation
        mutableState.value = current.copy(updating = true, error = null)
        job = scope.launch {
            try {
                val confirmed = source.setFollowing(creator, desired)
                if (operation == generation) {
                    mutableState.value = state.value.copy(following = confirmed)
                    onFollowUpdated(creator, confirmed)
                    onChanged()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { fail(operation, error, mutation = true) }
            finally { if (operation == generation) { job = null; mutableState.value = state.value.copy(updating = false) } }
        }
    }

    private fun fail(operation: Long, error: Exception, mutation: Boolean) {
        if (operation != generation) return
        mutableState.value = state.value.copy(following = null,
            error = (error as? FollowException)?.message ?: if (mutation)
                "未能确认关注操作结果，请刷新状态后重试。" else "关注状态加载失败，请稍后重试。",
            requiresLogin = (error as? FollowException)?.requiresLogin == true)
        if (mutation) onChanged()
    }

    fun cancel() {
        invalidate()
        // A canceled write might already have reached the server; re-query before offering another toggle.
        mutableState.value = state.value.copy(following = null, loading = false, updating = false)
    }

    fun reset() {
        invalidate()
        revision = -1L
        authenticated = false
        mutableState.value = FollowState()
    }

    private fun invalidate() {
        generation += 1
        if (state.value.updating) onChanged()
        job?.cancel()
        job = null
    }
}
