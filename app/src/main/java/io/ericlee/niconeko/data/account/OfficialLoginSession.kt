package io.ericlee.niconeko.data.account

/** One-use in-memory handoff. Credentials never enter Activity results, Intent extras or saved state. */
internal object OfficialLoginSession {
    private val lock = Any()
    private var generation = 0L
    private var session: String? = null

    fun begin(): Long = synchronized(lock) {
        session = null
        generation += 1
        generation
    }

    fun isCurrent(attemptId: Long): Boolean = synchronized(lock) { attemptId > 0 && attemptId == generation }

    fun offer(attemptId: Long, cookieHeader: String?): Boolean {
        val candidate = OfficialLoginPolicy.sessionFromCookieHeader(cookieHeader) ?: return false
        return synchronized(lock) {
            if (attemptId <= 0 || attemptId != generation || session != null) false
            else { session = candidate; true }
        }
    }

    fun take(attemptId: Long): String? = synchronized(lock) {
        if (attemptId <= 0 || attemptId != generation) return@synchronized null
        val candidate = session
        session = null
        generation += 1
        candidate
    }

    fun cancel(attemptId: Long) = synchronized(lock) {
        if (attemptId > 0 && attemptId == generation) {
            session = null
            generation += 1
        }
    }

    fun discard() = synchronized(lock) {
        session = null
        generation += 1
    }
}
