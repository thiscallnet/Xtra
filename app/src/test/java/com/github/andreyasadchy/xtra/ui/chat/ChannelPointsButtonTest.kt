package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.gql.chat.ChannelPointContextResponse
import com.github.andreyasadchy.xtra.model.ui.ChannelPoints
import kotlinx.serialization.json.Json
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ChannelPointsButtonTest {
    @Test
    fun `channel setting controls visibility even at zero balance`() {
        val points = ChannelPoints(0)
        fun button(settings: String): ChannelPoints? {
            val channel = Json.decodeFromString<ChannelPointContextResponse.Channel>(
                """{"self":{"communityPoints":{"balance":0}},"communityPointsSettings":$settings}""",
            )
            return channelPointsForButton(points, channel.communityPointsSettings?.isEnabled)
        }
        assertSame(points, button("""{"isEnabled":true}"""))
        assertNull(button("""{"isEnabled":false}"""))
        assertSame(points, button("{}"))
        assertSame(points, button("""{"isEnabled":true}"""))
        assertNull(channelPointsForButton(null, true))
    }
}
