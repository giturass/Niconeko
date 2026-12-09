package io.ericlee.niconeko.data.account

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
)

class AccountRepository internal constructor(
    private val store: SessionStore,
    private val service: AccountService = AccountService(),
) {
    constructor(context: Context) : this(EncryptedSessionStore(context))

    private val lock = Any()
    private var savedSession: String? = null
    private var restored = false
    private var generation = 0L
    private var activeJob: Job? = null
    private val mutableState = MutableStateFlow(AccountState())
    val state: StateFlow<AccountState> = mutableState.asStateFlow()

    /** Returns only a remotely verified session; call refresh at application startup. */
    fun sessionCookie(): String? = synchronized(lock) { savedSession.takeIf { mutableState.value.hasSession } }

    suspend fun login(cookieInput: String) = verify(cookieInput)
    suspend fun refresh() = verify(null)

    private suspend fun verify(cookieInput: String?) = coroutineScope {
        val job = currentCoroutineContext().job
        val operation = synchronized(lock) {
            activeJob?.cancel()
            activeJob = job
            generation += 1
            mutableState.value = mutableState.value.copy(loading = true, error = null)
            generation
        }
        try {
            withContext(Dispatchers.IO) {
                val candidate = if (cookieInput != null) SessionCookie.parse(cookieInput) else synchronized(lock) {
                    if (!restored) {
                        savedSession = try {
                            store.read()?.let(SessionCookie::parse)
                        } catch (_: Exception) {
                            runCatching { store.clear() }
                            throw IOException("无法恢复本机登录凭据，请重新导入 Cookie。")
                        }
                        restored = true
                    }
                    savedSession
                }
                if (candidate == null) return@withContext
                val profile = service.verify(candidate)
                synchronized(lock) {
                    if (operation != generation) return@synchronized
                    job.ensureActive()
                    // Only a verified import is persisted. Failed imports leave an existing login intact.
                    if (cookieInput != null) {
                        try { store.write(candidate) } catch (_: Exception) {
                            throw IOException("无法安全保存登录凭据，请检查设备存储空间后重试。")
                        }
                    }
                    val changed = !mutableState.value.hasSession || candidate != savedSession ||
                        profile.userId != mutableState.value.profile?.userId
                    savedSession = candidate
                    restored = true
                    mutableState.value = AccountState(profile = profile, hasSession = true,
                        revision = mutableState.value.revision + if (changed) 1 else 0)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            synchronized(lock) {
                if (operation == generation) {
                    if (error is SessionRejected && cookieInput == null) {
                        savedSession = null
                        restored = true
                        val deleted = runCatching { store.clear() }.isSuccess
                        mutableState.value = AccountState(error = if (deleted) error.message else
                            "登录已失效，但本机凭据未能删除，请重试退出登录。", revision = mutableState.value.revision + 1)
                    } else {
                        mutableState.value = mutableState.value.copy(error = when (error) {
                            is IOException, is IllegalArgumentException -> error.message
                            else -> "登录验证失败，请稍后重试。"
                        })
                    }
                }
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

    /** Invalidate the pending verification before cancelling its job; keep the current identity. */
    fun cancelPending() = synchronized(lock) {
        generation += 1
        activeJob?.cancel()
        activeJob = null
        mutableState.value = mutableState.value.copy(loading = false)
    }

    /** Removes only this application's credential; does not revoke the browser's Niconico login. */
    fun logout() = synchronized(lock) {
        generation += 1
        activeJob?.cancel()
        activeJob = null
        savedSession = null
        restored = true
        val deleted = runCatching { store.clear() }.isSuccess
        mutableState.value = AccountState(revision = mutableState.value.revision + 1,
            error = if (deleted) null else "本机登录凭据未能删除，请检查存储空间后重试退出登录。")
    }
}
