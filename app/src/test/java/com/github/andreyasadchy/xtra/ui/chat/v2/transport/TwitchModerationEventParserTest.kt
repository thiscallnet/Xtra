package com.github.andreyasadchy.xtra.ui.chat.v2.transport

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TwitchModerationEventParserTest {
    @Test
    fun nonPermanentBanWithoutTimestampsRemainsTimeoutWithoutInventedDuration() {
        val action = requireNotNull(
            TwitchChatEventParser.fromEventSubBan(
                JSONObject(timeoutPayload().toString()).put("is_permanent", false)
                    .put("banned_at", JSONObject.NULL).put("ends_at", JSONObject.NULL),
                "2025-01-02T03:04:05Z",
                "event-3",
            ),
        )

        assertEquals(TwitchModeratorActionKind.TIMEOUT, action.kind)
        assertNull(action.durationSeconds)
    }

    private fun timeoutPayload() = JSONObject(
        """
        {
          "user_id":"target-id",
          "user_login":"cool_user",
          "user_name":"Cool_User",
          "moderator_user_id":"mod-id",
          "moderator_user_login":"mod_user",
          "moderator_user_name":"Mod_User",
          "reason":"offensive language",
          "banned_at":"2025-01-02T03:04:05Z",
          "ends_at":"2025-01-02T03:05:05Z",
          "is_permanent":false
        }
        """.trimIndent(),
    )
}
