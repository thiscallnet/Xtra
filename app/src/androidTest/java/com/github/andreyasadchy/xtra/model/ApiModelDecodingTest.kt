package com.github.andreyasadchy.xtra.model

import com.github.andreyasadchy.xtra.model.gql.chat.SendChatMessageResponse
import com.github.andreyasadchy.xtra.model.helix.clip.ClipsResponse
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ApiModelDecodingTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun helixClipsDecodeSerialNamesAndOptionalOffsets() {
        val clips = json.decodeFromString<ClipsResponse>(
            """{"data":[{"video_id":"42","duration":3.9,"vod_offset":10},{"duration":5}]}""",
        ).data
        assertEquals("42", clips.first().videoId)
        assertEquals(7, clips.first().videoOffsetSeconds())
        assertNull(clips.last().videoOffsetSeconds())
    }

    @Test
    fun graphQlChatResultPreservesRejectionReason() {
        val response = json.decodeFromString<SendChatMessageResponse>(
            """{"data":{"sendChatMessage":{"dropReason":"MESSAGE_REJECTED","message":null}}}""",
        )
        val result = response.result()
        assertFalse(result.isSent)
        assertEquals("MESSAGE_REJECTED", result.dropReasonCode)
    }
}
