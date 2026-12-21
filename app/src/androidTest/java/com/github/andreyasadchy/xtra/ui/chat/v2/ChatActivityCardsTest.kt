package com.github.andreyasadchy.xtra.ui.chat.v2

import android.content.Intent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.ChannelPointsDialog
import com.github.andreyasadchy.xtra.util.chat.PredictionHistory
import com.github.andreyasadchy.xtra.util.chat.PredictionSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatActivityCardsTest {
    @Test
    fun longPinnedSenderLeavesRoomForTimeAndControls() {
        ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val sender = activity.findViewById<TextView>(R.id.pinnedMessageSender)
                sender.text = "LongDisplayName".repeat(4)
                val badges = activity.findViewById<LinearLayout>(R.id.pinnedMessageSenderBadges)
                val size = (21 * activity.resources.displayMetrics.density).toInt()
                repeat(2) { badges.addView(View(activity), size, size) }
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                val sender = activity.findViewById<TextView>(R.id.pinnedMessageSender)
                val time = activity.findViewById<TextView>(R.id.pinnedMessageSentAt)
                assertTrue(sender.width > 0)
                assertTrue(time.width > 0)
                assertEquals(0, time.layout.getEllipsisCount(0))
                assertTrue(time.right <= (time.parent as View).width)
                assertTrue(activity.findViewById<View>(R.id.pinnedMessageMinimize).isShown)
            }
        }
    }

    @Test
    fun narrowPinKeepsSenderAndTimeVisibleWithFourBadges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, ChatEventFixtureActivity::class.java).putExtra("narrow_pin", true)
        ActivityScenario.launch<ChatEventFixtureActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                val sender = activity.findViewById<TextView>(R.id.pinnedMessageSender)
                val time = activity.findViewById<TextView>(R.id.pinnedMessageSentAt)
                val badges = activity.findViewById<LinearLayout>(R.id.pinnedMessageSenderBadges)
                assertEquals(4, badges.childCount)
                assertTrue(sender.width >= sender.paint.measureText("Very..."))
                assertTrue(time.width >= time.paint.measureText(time.text.toString()))
                assertEquals(0, time.layout.getEllipsisCount(0))
                assertTrue(time.bottom <= (time.parent as View).height)
                assertTrue(time.right <= (time.parent as View).width)
            }
        }
    }

    @Test
    fun collapsedPinKeepsOnlyThePreviewAndControls() {
        ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val author = activity.findViewById<View>(R.id.pinnedMessageAuthor)
                val footer = activity.findViewById<View>(R.id.pinnedMessageFooter)
                val body = activity.findViewById<TextView>(R.id.pinnedMessageText)
                val preview = activity.findViewById<TextView>(R.id.pinnedMessageCollapsedPreview)
                val toggle = activity.findViewById<View>(R.id.pinnedMessageMinimize)
                toggle.performClick()
                assertFalse(author.isShown)
                assertFalse(footer.isShown)
                assertFalse(body.isShown)
                assertTrue(preview.isShown)
                assertEquals(body.text.toString(), preview.text.toString())
                assertTrue(activity.findViewById<View>(R.id.pinnedMessageSeen).isShown)
                toggle.performClick()
                assertTrue(author.isShown)
                assertTrue(footer.isShown)
                assertTrue(body.isShown)
                assertFalse(preview.isShown)
            }
        }
    }

    @Test
    fun giftAppearsOnceDirectlyUnderTheHeader() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, ChatEventFixtureActivity::class.java).putExtra("gift_only", true)
        ActivityScenario.launch<ChatEventFixtureActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                val cards = activity.findViewById<LinearLayout>(R.id.happeningCards)
                val header = activity.findViewById<View>(R.id.happeningHeader)
                assertEquals(1, cards.childCount)
                assertTrue(cards.findViewById<View>(R.id.happeningGiftText).isShown)
                header.performClick()
                assertFalse(cards.isShown)
                header.performClick()
                assertEquals(1, cards.childCount)
                cards.findViewById<View>(R.id.happeningMore).performClick()
                assertFalse(header.isShown)
            }
        }
    }

    @Test
    fun liveCardsStayFirstAndHistoryOpensReadOnly() {
        ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val cards = activity.findViewById<LinearLayout>(R.id.happeningCards)
                assertEquals(4, cards.childCount)
                assertTrue(cards.getChildAt(0).findViewById<View>(R.id.predictionTrackAction).isShown)
                assertTrue(cards.getChildAt(1).findViewById<View>(R.id.happeningTimer).isShown)
                assertTrue(cards.getChildAt(2).findViewById<View>(R.id.happeningGiftText).isShown)
                cards.getChildAt(3).findViewById<View>(R.id.happeningAction).performClick()
            }
            scenario.checkDialog { root ->
                assertTrue(root.findViewById<View>(R.id.predictionCard).isShown)
                assertFalse(root.findViewById<View>(R.id.predictionBetRow).isShown)
                assertFalse(root.findViewById<View>(R.id.pollCard).isShown)
                assertFalse(root.findViewById<View>(R.id.rewardContent).isShown)
            }
        }
    }

    @Test
    fun confirmedHistoryIsScopedAndReplacesEarlierTotals() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val user = "test-${java.util.UUID.randomUUID()}"
        val channel = "fixture"
        try {
            PredictionHistory.record(context, user, channel, PredictionSample("one", 5000, 100000))
            PredictionHistory.record(context, user, channel, PredictionSample("one", 10000, 95000))
            assertEquals(
                listOf(PredictionSample("one", 10000, 100000)),
                PredictionHistory.load(context, user, channel),
            )
            assertTrue(PredictionHistory.load(context, user, "other").isEmpty())
            assertTrue(PredictionHistory.load(context, "other", channel).isEmpty())
        } finally {
            context.getSharedPreferences("prediction_shortcuts", android.content.Context.MODE_PRIVATE)
                .edit().remove("$user:$channel").apply()
        }
    }

    private fun ActivityScenario<ChatEventFixtureActivity>.openPrediction() {
        onActivity { activity ->
            activity.findViewById<LinearLayout>(R.id.happeningCards)
                .getChildAt(0).findViewById<View>(R.id.happeningAction).performClick()
        }
    }

    @Test
    fun addingAfterReopeningUsesTheCumulativeEventLimit() {
        ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
            scenario.openPrediction()
            scenario.checkDialog { root ->
                val options = root.findViewById<LinearLayout>(R.id.predictionPresets)
                val input = root.findViewById<TextView>(R.id.predictionBetAmount)
                options.getChildAt(0).performClick()
                assertEquals("10000", input.text.toString())
                root.findViewById<LinearLayout>(R.id.predictionOutcomes).getChildAt(0).performClick()
                input.text = "5000"
                root.findViewById<View>(R.id.predictionSubmit).performClick()
            }
            scenario.checkDialog { root ->
                assertFalse(root.findViewById<View>(R.id.predictionSubmit).isEnabled)
                root.findViewById<View>(R.id.close).performClick()
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.openPrediction()
            scenario.checkDialog { root ->
                val input = root.findViewById<TextView>(R.id.predictionBetAmount)
                val options = root.findViewById<LinearLayout>(R.id.predictionPresets)
                options.getChildAt(options.childCount - 1).performClick()
                assertEquals("245000", input.text.toString())
                options.getChildAt(0).performClick()
                assertEquals("5000", input.text.toString())
                assertTrue(root.findViewById<TextView>(R.id.predictionAmountLabel).text.contains("\u2192"))
                assertFalse(root.findViewById<LinearLayout>(R.id.predictionOutcomes).getChildAt(1).isEnabled)
                assertTrue(root.findViewById<LinearLayout>(R.id.predictionOutcomes).getChildAt(0).isSelected)
                root.findViewById<View>(R.id.predictionSubmit).performClick()
            }
            scenario.checkDialog { root ->
                val options = root.findViewById<LinearLayout>(R.id.predictionPresets)
                options.getChildAt(options.childCount - 1).performClick()
                assertEquals("240000", root.findViewById<TextView>(R.id.predictionBetAmount).text.toString())
                root.findViewById<View>(R.id.predictionSubmit).performClick()
            }
            scenario.checkDialog { root ->
                assertFalse(root.findViewById<View>(R.id.predictionBetRow).isShown)
            }
        }
    }

    @Test
    fun reopeningPredictionKeepsTheDraftWithoutSubmittingIt() {
        ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
            scenario.openPrediction()
            scenario.checkDialog { root ->
                val presets = root.findViewById<LinearLayout>(R.id.predictionPresets)
                val amount = root.findViewById<TextView>(R.id.predictionBetAmount)
                presets.getChildAt(presets.childCount - 1).performClick()
                assertEquals("250000", amount.text.toString())
                assertFalse(root.findViewById<View>(R.id.predictionSubmit).isEnabled)
                root.findViewById<LinearLayout>(R.id.predictionOutcomes).getChildAt(1).performClick()
                amount.text = "250001"
                assertFalse(root.findViewById<View>(R.id.predictionSubmit).isEnabled)
                amount.text = "327"
                root.findViewById<View>(R.id.close).performClick()
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.openPrediction()
            scenario.checkDialog { root ->
                val outcomes = root.findViewById<LinearLayout>(R.id.predictionOutcomes)
                assertTrue(outcomes.getChildAt(0).isEnabled)
                assertTrue(outcomes.getChildAt(1).isSelected)
                assertEquals("327", root.findViewById<TextView>(R.id.predictionBetAmount).text.toString())
                assertTrue(root.findViewById<View>(R.id.predictionSubmit).isEnabled)
            }
        }
    }

    @Test
    fun hidingAndRestoringThePollKeepsTheVote() {
        ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
            fun openPoll() {
                scenario.onActivity { activity ->
                    activity.findViewById<LinearLayout>(R.id.happeningCards)
                        .getChildAt(1).findViewById<View>(R.id.happeningAction).performClick()
                }
            }
            openPoll()
            scenario.checkDialog { root ->
                assertTrue(root.findViewById<View>(R.id.pollCard).isShown)
                assertFalse(root.findViewById<View>(R.id.predictionCard).isShown)
                assertFalse(root.findViewById<View>(R.id.rewardContent).isShown)
                root.findViewById<LinearLayout>(R.id.pollChoices).getChildAt(0).performClick()
            }
            scenario.checkDialog { it.findViewById<View>(R.id.pollDismiss).performClick() }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                val cards = activity.findViewById<LinearLayout>(R.id.happeningCards)
                cards.children.filterIsInstance<TextView>().first {
                    it.text.contains(activity.getString(R.string.search_history_undo))
                }.performClick()
            }
            openPoll()
            scenario.checkDialog { root ->
                val choices = root.findViewById<LinearLayout>(R.id.pollChoices)
                val voted = choices.getChildAt(0) as TextView
                assertTrue(voted.text.contains("Pog"))
                assertFalse(voted.isEnabled)
            }
        }
    }

    @Test
    fun dismissingAllCardsHidesHeaderAndLeavesActionsInPoints() {
        ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val cards = activity.findViewById<LinearLayout>(R.id.happeningCards)
                val header = activity.findViewById<View>(R.id.happeningHeader)
                header.performClick()
                assertTrue(header.isShown)
                assertFalse(cards.isShown)
                header.performClick()
                repeat(4) { index ->
                    cards.children.firstNotNullOf { it.findViewById<View>(R.id.happeningMore) }.performClick()
                    if (index < 3) {
                        assertEquals(activity.getString(R.string.happening_now_title, 3 - index),
                            activity.findViewById<TextView>(R.id.happeningTitle).text)
                    }
                }
                assertFalse(header.isShown)
                assertEquals(0, cards.childCount)
                activity.findViewById<View>(R.id.channelPoints).performClick()
            }
            scenario.checkDialog { root ->
                assertTrue(root.findViewById<View>(R.id.rewardContent).isShown)
                assertTrue(root.findViewById<View>(R.id.pollCard).isShown)
                assertFalse(root.findViewById<View>(R.id.pollDismiss).isShown)
                assertTrue(root.findViewById<View>(R.id.predictionBetRow).isShown)
                val amount = root.findViewById<TextView>(R.id.predictionBetAmount)
                val choices = root.findViewById<LinearLayout>(R.id.predictionOutcomes)
                amount.text = "0"
                choices.getChildAt(0).performClick()
                val submit = root.findViewById<TextView>(R.id.predictionSubmit)
                assertFalse(submit.isEnabled)
                amount.text = "100"
                assertTrue(choices.getChildAt(0).isEnabled)
                assertTrue(submit.isEnabled)
                assertTrue(submit.text.contains("100"))
                submit.performClick()
            }
            scenario.checkDialog { root ->
                assertTrue(root.findViewById<TextView>(R.id.predictionAmountLabel).text.contains("100"))
                assertFalse(root.findViewById<LinearLayout>(R.id.predictionOutcomes).getChildAt(1).isEnabled)
                root.findViewById<LinearLayout>(R.id.pollChoices).getChildAt(0).performClick()
            }
            scenario.checkDialog { root ->
                assertFalse(root.findViewById<LinearLayout>(R.id.pollChoices).getChildAt(0).isEnabled)
                assertTrue(root.findViewById<View>(R.id.rewardContent).isShown)
            }
        }
    }

    @Test
    fun lastPollCanBeRestoredWithoutKeepingAnEmptyHeader() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(instrumentation.targetContext, ChatEventFixtureActivity::class.java)
            .putExtra("poll_only", true)
        ActivityScenario.launch<ChatEventFixtureActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.happeningMore).performClick()
                assertFalse(activity.findViewById<View>(R.id.happeningHeader).isShown)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                val undo = activity.findViewById<View>(com.google.android.material.R.id.snackbar_action)
                assertTrue(undo.isShown)
                undo.performClick()
                assertTrue(activity.findViewById<View>(R.id.happeningHeader).isShown)
                assertEquals(1, activity.findViewById<LinearLayout>(R.id.happeningCards).childCount)
            }
        }
    }

    @Test
    fun finishedPredictionExpandsReadOnlyInsideRewards() {
        ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.channelPoints).performClick() }
            scenario.checkDialog { assertTrue(it.findViewById<View>(R.id.predictionBetRow).isShown) }
            scenario.onActivity {
                (it.supportFragmentManager.findFragmentByTag("points") as PointsFixtureHost).finishPrediction()
            }
            scenario.checkDialog { root ->
                val card = root.findViewById<View>(R.id.predictionCard)
                val toggle = root.findViewById<View>(R.id.lastPrediction)
                assertFalse(card.isShown)
                assertTrue(toggle.isShown)
                toggle.performClick()
                assertTrue(card.isShown)
                assertFalse(root.findViewById<View>(R.id.predictionBetRow).isShown)
                assertTrue(root.findViewById<View>(R.id.pollCard).isShown)
                assertTrue(root.findViewById<View>(R.id.rewardContent).isShown)
                toggle.performClick()
                assertFalse(card.isShown)
            }
        }
    }

    private fun ActivityScenario<ChatEventFixtureActivity>.checkDialog(check: (View) -> Unit) {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        onActivity { activity ->
            val host = activity.supportFragmentManager.findFragmentByTag("points")!!
            val dialog = host.childFragmentManager.findFragmentByTag(ChannelPointsDialog.TAG) as ChannelPointsDialog
            check(dialog.requireDialog().window!!.decorView)
        }
    }
}
