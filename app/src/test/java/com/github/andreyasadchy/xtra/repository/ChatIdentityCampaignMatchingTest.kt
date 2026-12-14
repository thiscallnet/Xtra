package com.github.andreyasadchy.xtra.repository

import com.github.andreyasadchy.xtra.model.chat.ChatIdentityBadgeKey
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class ChatIdentityCampaignMatchingTest {
    private fun parse(vararg descriptions: String) = requireNotNull(
        ChatIdentityCampaignParser.parse(
            rewardCampaignsBody = """{"data":{"rewardCampaignsAvailableToUser":[
                {"id":"a","name":"Café Open","brand":"Arena"},
                {"id":"b","name":"Cafe-Open","brand":"ARENA"},
                {"id":"c","name":"Winter Cup"},
                {"id":"d","name":"Summer Cup"},
                {"id":"e","name":"Finals"},
                {"id":"f","name":"Open","status":"ENDED"}
            ]}}""",
            badgeCatalogBody = descriptions.mapIndexed { i, description ->
                """{"setID":"badge","version":"$i","imageURL":"image","description":"$description"}"""
            }.joinToString(prefix = """{"data":{"badges":[""", postfix = "]}}"),
            ownedBadges = setOf(ChatIdentityBadgeKey("badge", "1")),
            now = Instant.EPOCH,
        )
    )

    @Test
    fun combinesEquivalentCampaignsAndRequiresBrandOnlyForReorderedTerms() {
        val campaign = parse("CAFÉ / OPEN", "Open at Cafe Arena", "Open at Cafe").single()
        assertEquals(listOf("a", "b"), campaign.rewardCampaignIds)
        assertEquals(2, campaign.totalBadges)
        assertEquals(1, campaign.earnedBadges)
    }

    @Test
    fun oneAmbiguousBadgeExcludesEveryAffectedGroupIncludingEarlierMatches() {
        val campaigns = parse("Winter Cup", "Cafe Open, Winter Cup and Summer Cup", "Summer Cup", "Finals")
        assertEquals("Finals", campaigns.single().title)
    }
}
