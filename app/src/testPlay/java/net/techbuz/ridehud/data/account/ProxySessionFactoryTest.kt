package net.techbuz.ridehud.data.account

import org.junit.Assert.assertEquals
import org.junit.Test

class ProxySessionFactoryTest {
    @Test
    fun `Play Integrity gets the project number from the app ID`() {
        val options = proxyFirebaseOptions("ridehud-test", "1:123456789012:android:abc123def456", "test-key")

        assertEquals("123456789012", options.gcmSenderId)
        assertEquals("ridehud-test", options.projectId)
        assertEquals("1:123456789012:android:abc123def456", options.applicationId)
    }
}
