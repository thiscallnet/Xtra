package com.github.andreyasadchy.xtra.util

import org.junit.Assert.assertNull
import org.junit.Test

class TwitchApiHelperTest {

    @Test
    fun `anonymous recommendation headers never carry an authorization token`() {
        val headers = TwitchApiHelper.buildRecommendationGQLHeaders(
            clientId = "public-gql-client",
            accessToken = null,
            deviceId = "stable-device",
            clientSessionId = "session-1",
        )

        assertNull(headers[C.HEADER_TOKEN])
    }

    @Test
    fun `legacy Helix token is suppressed while a Gecko session is active`() {
        val headers = TwitchApiHelper.buildHelixHeaders(
            helixToken = "legacy-helix-token",
            clientId = "legacy-helix-client",
            webSessionActive = true,
        )

        assertNull(headers[C.HEADER_TOKEN])
    }
}
