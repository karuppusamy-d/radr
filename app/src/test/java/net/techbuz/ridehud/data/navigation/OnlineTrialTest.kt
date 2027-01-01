package net.techbuz.ridehud.data.navigation

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

internal class MemoryUsedUpTrialStore : UsedUpTrialStore {
    private val resets = mutableMapOf<String, Long?>()
    override fun resetAt(account: String) = resets[account]
    override fun save(account: String, resetAtEpochMs: Long?) { resets[account] = resetAtEpochMs }
}

class OnlineTrialTest {
    private val reset = "2027-01-01T00:00:00.000Z"
    private val resetMs = Instant.parse(reset).toEpochMilli()
    private val store = MemoryUsedUpTrialStore()

    @Test
    fun remembersAUsedUpLimitUntilItResets() = runTest {
        var now = resetMs - 1
        val trial = OnlineTrial(store, now = { now }) { "rider" }
        assertTrue(trial.hasRequestsLeft())
        trial.record("0", reset)
        assertFalse(trial.hasRequestsLeft())
        // The app can restart many times before the month ends.
        assertFalse(OnlineTrial(store, now = { now }) { "rider" }.hasRequestsLeft())
        // A server error without a count changes nothing.
        trial.record(null, null)
        assertFalse(trial.hasRequestsLeft())
        now = resetMs
        assertTrue(trial.hasRequestsLeft())
        now = resetMs - 1
        trial.record("3", reset)
        assertTrue(trial.hasRequestsLeft())
        trial.record("0", "soon")
        assertTrue(trial.hasRequestsLeft())
    }

    @Test
    fun countsPerAccountAndGuestsHaveNothingToSpend() = runTest {
        var account: String? = "first"
        val trial = OnlineTrial(store, now = { resetMs - 1 }) { account }
        trial.record("0", reset)
        account = "second"
        assertTrue(trial.hasRequestsLeft())
        trial.record("4", reset)
        account = "first"
        assertFalse(trial.hasRequestsLeft())
        account = null
        assertFalse(trial.hasRequestsLeft())
    }
}
