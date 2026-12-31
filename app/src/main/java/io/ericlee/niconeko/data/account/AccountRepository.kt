package io.ericlee.niconeko.data.account

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

data class AccountState(
    val profile: AccountProfile? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val hasSession: Boolean = false,
    /** Changes when the verified credential changes; never exposes any part of the credential. */
    val revision: Long = 0,
    val savedAccounts: List<SavedAccount> = emptyList(),
)

class AccountRepository internal constructor(
    private val store: SessionStore,
    private val service: AccountService = AccountService(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(context: Context) : this(EncryptedSessionStore(context))

    private val lock = Any()
    private var savedSession: String? = null
    private var snapshot = SessionSnapshot()
    private var restored = false
    private var generation = 0L
    private var activeJob: Job? = null
    private val mutableState = MutableStateFlow(AccountState())
    val state: StateFlow<AccountState> = mutableState.asStateFlow()

    /** Returns only a remotely verified session; call refresh at application startup. */
    fun sessionCookie(): String? = synchronized(lock) { savedSession.takeIf { mutableState.value.hasSession } }

    /** Accepts only the raw session returned automatically by the official login page. */
    suspend fun completeLogin(session: String) = verify(session)
    suspend fun refresh() = verify()
    suspend fun switchAccount(userId: String) = verify(switchTo = userId)

    private suspend fun verify(session: String? = null, switchTo: String? = null) = coroutineScope {
        val job = currentCoroutineContext().job
        val operation = synchronized(lock) {
            activeJob?.cancel()
            activeJob = job
            generation += 1
            mutableState.value = mutableState.value.copy(loading = true, error = null)
            generation
        }
        try {
            withContext(ioDispatcher) {
                val (candidate, expectedUserId) = synchronized(lock) {
                    job.ensureActive()
                    if (operation != generation) return@withContext
                    restore()
                    val credential = when {
                        session != null -> SessionCookie.parse(session)
                        switchTo != null -> snapshot.accounts.firstOrNull { it.account.userId == switchTo }?.session
                            ?: throw IOException("该账号未保存，请重新登录。")
                        else -> snapshot.activeSession()
                    }
                    credential to if (session == null) switchTo ?: snapshot.activeUserId else null
                }
                if (candidate == null) return@withContext
                job.ensureActive()
                val profile = service.verify(candidate)
                if (expectedUserId != null && profile.userId != expectedUserId) {
                    if (switchTo == null) throw SessionRejected()
                    else throw IOException("账号凭据与保存的账号不一致，请重新登录。")
                }
                synchronized(lock) {
                    if (operation != generation) return@synchronized
                    job.ensureActive()
                    // Persist the entire verified account set before publishing the new active identity.
                    val metadata = SavedAccount(profile.userId, profile.nickname, profile.avatarUrl)
                    val oldIndex = snapshot.accounts.indexOfFirst { it.account.userId == profile.userId }
                    val accounts = snapshot.accounts.toMutableList()
                    val stored = StoredAccount(metadata, candidate)
                    if (oldIndex == -1) accounts.add(stored) else accounts[oldIndex] = stored
                    val updated = SessionSnapshot(accounts, profile.userId)
                    try { persist(updated) } catch (_: Exception) {
                        throw IOException("无法安全保存登录凭据，请检查设备存储空间后重试。")
                    }
                    val changed = !mutableState.value.hasSession || candidate != savedSession ||
                        profile.userId != mutableState.value.profile?.userId
                    savedSession = candidate
                    snapshot = updated
                    restored = true
                    mutableState.value = AccountState(profile = profile, hasSession = true,
                        revision = mutableState.value.revision + if (changed) 1 else 0,
                        savedAccounts = snapshot.metadata())
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            withContext(ioDispatcher) { synchronized(lock) {
                if (operation == generation) {
                    if (error is SessionRejected && session == null && switchTo == null) {
                        savedSession = null
                        restored = true
                        snapshot = SessionSnapshot(snapshot.accounts.filterNot { it.account.userId == snapshot.activeUserId })
                        val deleted = runCatching { persist(snapshot) }.isSuccess
                        mutableState.value = AccountState(error = if (deleted) error.message else
                            "登录已失效，但本机凭据未能删除，请重试退出登录。", revision = mutableState.value.revision + 1,
                            savedAccounts = snapshot.metadata())
                    } else {
                        mutableState.value = mutableState.value.copy(error = when (error) {
                            is IOException, is IllegalArgumentException -> error.message
                            else -> "登录验证失败，请稍后重试。"
                        })
                    }
                }
            } }
        } finally {
            synchronized(lock) {
                if (operation == generation) {
                    activeJob = null
                    mutableState.value = mutableState.value.copy(loading = false)
                }
            }
        }
    }

    /** Called with the repository lock held, on IO for verification operations. */
    private fun restore() {
        if (restored) return
        try {
            snapshot = SessionSnapshotCodec.decode(store.read())
            mutableState.value = mutableState.value.copy(savedAccounts = snapshot.metadata())
        } catch (_: Exception) {
            runCatching { store.clear() }
            snapshot = SessionSnapshot()
            throw IOException("无法恢复登录状态，请重新登录。")
        } finally {
            restored = true
        }
    }

    private fun persist(updated: SessionSnapshot) {
        if (updated.accounts.isEmpty()) store.clear() else store.write(SessionSnapshotCodec.encode(updated))
    }

    /** Invalidate the pending verification before cancelling its job; keep the current identity. */
    fun cancelPending() = synchronized(lock) {
        generation += 1
        activeJob?.cancel()
        activeJob = null
        mutableState.value = mutableState.value.copy(loading = false)
    }

    /** Removes only the current credential without invalidating any other saved account. */
    suspend fun logout() = coroutineScope {
        val job = currentCoroutineContext().job
        val operation = synchronized(lock) {
            generation += 1
            activeJob?.cancel()
            activeJob = job
            mutableState.value = mutableState.value.copy(loading = true, error = null)
            generation
        }
        try {
            withContext(ioDispatcher) {
                synchronized(lock) {
                    job.ensureActive()
                    if (operation != generation) return@synchronized
                    restore()
                    val updated = SessionSnapshot(snapshot.accounts.filterNot { it.account.userId == snapshot.activeUserId })
                    persist(updated)
                    snapshot = updated
                    savedSession = null
                    mutableState.value = AccountState(revision = mutableState.value.revision + 1,
                        savedAccounts = snapshot.metadata())
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            synchronized(lock) {
                if (operation == generation) mutableState.value = mutableState.value.copy(
                    error = "本机登录凭据未能删除，请检查存储空间后重试退出登录。")
            }
        } finally {
            synchronized(lock) {
                if (operation == generation) {
                    activeJob = null
                    mutableState.value = mutableState.value.copy(loading = false)
                }
            }
        }
    }
}
