package com.github.andreyasadchy.xtra.repository

import android.net.http.HttpEngine
import java.util.concurrent.Executors
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HelixRepositoryTest {

    @Test
    fun `follow endpoint exposes HTTP authentication rate and server failures`() {
        val repository = repository()
        listOf(401, 403, 429, 500, 503).forEach { statusCode ->
            val error = runCatching {
                repository.ensureHelixSuccess(
                    statusCode = statusCode,
                    rateLimit = HelixRateLimit(null, null, 123L),
                    body = "{\"message\":\"failed\"}",
                )
            }.exceptionOrNull()

            assertTrue("status $statusCode", error is TwitchApiException)
            assertEquals(statusCode, (error as TwitchApiException).statusCode)
        }
    }

    private fun repository(): HelixRepository = HelixRepository(
        httpEngine = lazy<HttpEngine?> { null },
        httpExecutor = lazy { Executors.newSingleThreadExecutor() },
        okHttpClient = lazy { OkHttpClient() },
        json = Json { ignoreUnknownKeys = true },
    )
}
