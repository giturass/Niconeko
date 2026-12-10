package io.ericlee.niconeko.data.account

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class AccountSocialState(
    val userId: String? = null,
    val accountRevision: Long = 0,
    val counts: AccountSocialCounts? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

/** Main-thread owner; a public profile response always belongs to its selected account revision. */
class AccountSocialController(private val scope: CoroutineScope, private val source: AccountSocialSource) {
    private val mutableState = MutableStateFlow(AccountSocialState())
    val state = mutableState.asStateFlow()
    private var generation = 0L
    private var job: Job? = null

    fun select(userId: String?, accountRevision: Long) {
        if (state.value.userId == userId && state.value.accountRevision == accountRevision) return
        cancel()
        mutableState.value = AccountSocialState(userId = userId, accountRevision = accountRevision)
        if (userId != null) refresh()
    }

    fun refresh() {
        val current = state.value
        val userId = current.userId ?: return
        if (current.loading) return
        cancel()
        val operation = generation
        mutableState.value = current.copy(loading = true, error = null)
        job = scope.launch {
            try {
                val counts = source.counts(userId)
                if (operation == generation) mutableState.value = state.value.copy(counts = counts)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (operation == generation) mutableState.value = state.value.copy(counts = null,
                    error = "粉丝和关注数加载失败，请重试。")
            } finally {
                if (operation == generation) {
                    job = null
                    mutableState.value = state.value.copy(loading = false)
                }
            }
        }
    }

    fun cancel() {
        generation += 1
        job?.cancel()
        job = null
        mutableState.value = state.value.copy(loading = false)
    }
}
