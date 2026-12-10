package io.ericlee.niconeko.data.account

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Account picker metadata. Credentials are never included in UI state. */
data class SavedAccount(val userId: String, val nickname: String, val avatarUrl: String?)

internal class StoredAccount(val account: SavedAccount, val session: String)

internal class SessionSnapshot(
    val accounts: List<StoredAccount> = emptyList(),
    val activeUserId: String? = null,
    /** A previous official single session awaits verification before it can acquire an identity. */
    val legacySession: String? = null,
) {
    fun activeSession(): String? = accounts.firstOrNull { it.account.userId == activeUserId }?.session ?: legacySession
    fun metadata(): List<SavedAccount> = accounts.map { it.account }
}

internal object SessionSnapshotCodec {
    fun decode(value: String?): SessionSnapshot {
        if (value == null) return SessionSnapshot()
        if (!value.startsWith("{")) return SessionSnapshot(legacySession = SessionCookie.parse(value))
        val root = Json.parseToJsonElement(value) as? JsonObject ?: error("Invalid account storage")
        require((root["version"] as? JsonPrimitive)?.contentOrNull == "1") { "Invalid account storage" }
        val entries = root["accounts"] as? JsonArray ?: error("Invalid account storage")
        val accounts = entries.map { entry ->
            val item = entry as? JsonObject ?: error("Invalid account storage")
            fun string(name: String) = (item[name] as? JsonPrimitive)?.contentOrNull
            val id = string("userId")?.takeIf { it.toLongOrNull()?.let { n -> n > 0 } == true }
                ?: error("Invalid account storage")
            val nickname = string("nickname")?.takeIf(String::isNotBlank) ?: error("Invalid account storage")
            val avatar = string("avatarUrl")?.takeIf { it.toHttpUrlOrNull()?.isHttps == true }
            StoredAccount(SavedAccount(id, nickname, avatar), SessionCookie.parse(string("session").orEmpty()))
        }
        require(accounts.map { it.account.userId }.distinct().size == accounts.size) { "Invalid account storage" }
        val active = (root["activeUserId"] as? JsonPrimitive)?.contentOrNull
        require(active == null || accounts.any { it.account.userId == active }) { "Invalid account storage" }
        return SessionSnapshot(accounts, active)
    }

    fun encode(snapshot: SessionSnapshot): String = buildJsonObject {
        put("version", 1)
        put("activeUserId", snapshot.activeUserId?.let(::JsonPrimitive) ?: JsonNull)
        put("accounts", buildJsonArray {
            snapshot.accounts.forEach { stored ->
                add(buildJsonObject {
                    put("userId", stored.account.userId)
                    put("nickname", stored.account.nickname)
                    put("avatarUrl", stored.account.avatarUrl?.let(::JsonPrimitive) ?: JsonNull)
                    put("session", stored.session)
                })
            }
        })
    }.toString()
}
