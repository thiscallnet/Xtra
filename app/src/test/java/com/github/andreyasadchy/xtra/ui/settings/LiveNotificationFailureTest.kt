package com.github.andreyasadchy.xtra.ui.settings

import com.github.andreyasadchy.xtra.repository.GraphQLApiException
import com.github.andreyasadchy.xtra.util.sanitizeLiveNotificationTechnicalMessage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveNotificationFailureTest {

    private val stage = LiveNotificationSetupStage.INITIAL_LIVE_STREAM_BASELINE_FETCH

    @Test
    fun sanitizesCredentialRepresentationsBeforeTheyReachUiOrDiagnostics() {
        val samples = listOf(
            "\"access_token\": \"access-secret\"" to listOf("access-secret"),
            "\"access_token\":\"access-secret-no-space\"" to listOf("access-secret-no-space"),
            "\"refresh_token\": \"refresh-secret\"" to listOf("refresh-secret"),
            "\"oauth_token\": \"oauth-secret\"" to listOf("oauth-secret"),
            "\"client_secret\": \"client-secret\"" to listOf("client-secret"),
            "Authorization: Bearer authorization-secret" to listOf("authorization-secret"),
            "Authorization=Bearer authorization-equals-secret" to listOf("authorization-equals-secret"),
            "Cookie: foo=cookie-secret; bar=cookie-secret-2" to listOf("cookie-secret", "cookie-secret-2"),
            "Cookie: foo=cookie-comma-secret, bar=cookie-comma-secret-2" to listOf("cookie-comma-secret", "cookie-comma-secret-2"),
            "Set-Cookie: session=set-cookie-secret; Path=/" to listOf("set-cookie-secret"),
            "https://example/?access_token=query-secret" to listOf("query-secret"),
            "headers={Authorization=Bearer header-secret, Cookie=session-secret}" to listOf("header-secret", "session-secret"),
        )

        samples.forEach { (message, secrets) ->
            val sanitized = sanitizeLiveNotificationTechnicalMessage(message).orEmpty()
            secrets.forEach { secret ->
                assertFalse("Secret leaked from: $message", sanitized.contains(secret))
            }
        }

        assertTrue(sanitizeLiveNotificationTechnicalMessage("Authorization: Bearer secret").orEmpty().contains("<redacted>"))
    }

    @Test
    fun graphqlExceptionRedactsHeadersInItsMessage() {
        val error = GraphQLApiException(
            "GraphQL request headers={Authorization=Bearer oauth-secret, Cookie=session-secret}",
            operation = "UserFollowedUsers",
        )

        assertFalse(error.message.orEmpty().contains("oauth-secret"))
        assertFalse(error.message.orEmpty().contains("session-secret"))
        assertTrue(error.message.orEmpty().contains("headers=<redacted>"))

        val failure = classify(
            GraphQLApiException("service error", operation = "Authorization: Bearer operation-secret")
        )
        assertFalse(failure.operation.orEmpty().contains("operation-secret"))
    }

    private fun classify(error: Throwable): LiveNotificationFailure =
        LiveNotificationFailureClassifier.classify(stage, error)
}
