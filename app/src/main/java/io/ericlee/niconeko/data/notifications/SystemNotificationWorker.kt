package io.ericlee.niconeko.data.notifications

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.ericlee.niconeko.data.account.AccountService
import io.ericlee.niconeko.data.account.SessionRejected
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Periodic authenticated inbox reads; the official service is never told to register push tokens. */
class SystemNotificationWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val userId = inputData.getString(SystemNotifications.EXTRA_USER_ID) ?: return@withContext Result.success()
        val epoch = inputData.getString(SystemNotifications.KEY_EPOCH) ?: return@withContext Result.success()
        val system = SystemNotifications(applicationContext)
        if (!system.canRun(userId, epoch)) return@withContext Result.success()
        val active = SystemNotifications.readActiveSession(applicationContext) ?: return@withContext Result.success()
        if (active.userId != userId) return@withContext Result.success()
        try {
            val verified = AccountService().verify(active.session)
            if (verified.userId != userId || !system.canRun(userId, epoch)) return@withContext Result.success()
            val repository = NotificationsRepository(sessionProvider = { active.session })
            val page = repository.page(sessionCookie = active.session)
            currentCoroutineContext().ensureActive()
            if (isStopped) return@withContext Result.success()
            val messages = page.items.map { SystemNotificationMessage(it.id, it.title, it.body, !it.read) }
            val delivered = system.deliverVerified(userId, epoch, active.session, messages)
            if (delivered || !system.canRun(userId, epoch) || runAttemptCount >= 2) Result.success() else Result.retry()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SessionRejected) {
            // Do not modify the shared encrypted account snapshot from a background worker.
            Result.success()
        } catch (_: Exception) {
            if (system.canRun(userId, epoch) && runAttemptCount < 2) Result.retry() else Result.success()
        }
    }
}
