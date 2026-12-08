package ai.andmore

import ai.andmore.agent.sameApiOrigin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiKeyOriginTest {
    @Test fun routeOnlyChangesKeepTheSameOrigin() {
        assertTrue(sameApiOrigin("https://EXAMPLE.test/v1", "https://example.test:443/v2"))
    }

    @Test fun hostOrPortChangesRequireANewCredential() {
        assertFalse(sameApiOrigin("https://one.example.test/v1", "https://two.example.test/v1"))
        assertFalse(sameApiOrigin("https://example.test/v1", "https://example.test:444/v1"))
        assertFalse(sameApiOrigin("https://example.test/v1", "http://example.test/v1"))
    }
}
