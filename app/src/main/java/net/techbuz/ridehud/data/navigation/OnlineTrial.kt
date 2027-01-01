package net.techbuz.ridehud.data.navigation

import android.content.SharedPreferences
import java.time.Instant

interface UsedUpTrialStore {
    // When the account's used-up limit resets, or null while it has requests left.
    fun resetAt(account: String): Long?
    fun save(account: String, resetAtEpochMs: Long?)
}

// Remembers when the server says this account has no free online requests left this month. Unknown counts as "some left".
class OnlineTrial(
    private val store: UsedUpTrialStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val account: suspend () -> String?,
) {
    suspend fun record(remaining: String?, resetAt: String?) {
        // Errors from other places carry no count and say nothing about it.
        if (remaining == null) return
        val until = resetAt?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
        store.save(account() ?: return, until.takeIf { remaining == "0" })
    }

    // Guests cannot go online at all, so they have nothing to spend.
    suspend fun hasRequestsLeft(): Boolean {
        val current = account() ?: return false
        return store.resetAt(current)?.let { now() < it } != true
    }
}

class PreferencesUsedUpTrialStore(preferences: Lazy<SharedPreferences>) : UsedUpTrialStore {
    private val preferences by preferences

    override fun resetAt(account: String): Long? = if (preferences.contains(account)) preferences.getLong(account, 0L) else null

    override fun save(account: String, resetAtEpochMs: Long?) =
        preferences.edit().run { if (resetAtEpochMs == null) remove(account) else putLong(account, resetAtEpochMs) }.apply()
}
