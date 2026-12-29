package com.github.andreyasadchy.xtra.repository

import android.net.http.HttpEngine
import com.github.andreyasadchy.xtra.model.helix.clip.Clip
import java.util.concurrent.Executors
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HelixRepositoryTest {

    @Test
    fun `clip offsets use whole seconds and preserve missing fields`() {
        fun offset(body: String) = Json.decodeFromString<Clip>(body).videoOffsetSeconds()

        assertEquals(7, offset("""{"vod_offset":10,"duration":3.9}"""))
        assertEquals(0, offset("""{"vod_offset":2,"duration":3}"""))
        assertEquals(10, offset("""{"vod_offset":10}"""))
        assertNull(offset("""{"duration":3}"""))
    }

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
