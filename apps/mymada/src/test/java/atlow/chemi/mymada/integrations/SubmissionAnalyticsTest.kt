package atlow.chemi.mymada.integrations

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ExecutionException

class SubmissionAnalyticsTest {
    @Test fun classifiesOnlyKnownEvidenceAndKeepsAmbiguousChatFailuresRetryable() {
        for ((status, expected) in mapOf(302 to "invalid_response", 400 to "client", 401 to "auth",
            403 to "auth", 408 to "timeout", 409 to "client", 429 to "client", 503 to "server", 504 to "timeout")) {
            val error = AccessApiException(status, "private")
            assertEquals(expected, submissionFailure(ExecutionException(error)).name.lowercase())
            assertEquals(status in setOf(400, 401, 403, 409), error.terminalChatDenial())
            assertFalse(error.toString().contains("private"))
        }
        assertEquals(SubmissionFailure.TIMEOUT, submissionFailure(java.net.SocketTimeoutException()))
        assertEquals(SubmissionFailure.NETWORK, submissionFailure(java.net.UnknownHostException()))
        assertEquals(SubmissionFailure.STORAGE, submissionFailure(IdentityStorageException()))
        assertEquals(SubmissionFailure.INTERNAL, submissionFailure(IllegalStateException("timeout 403 network")))
        assertEquals(SubmissionFailure.INTERNAL, submissionFailure(null))
    }
}
