package com.github.andreyasadchy.xtra.ui.chat.v2

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.ChannelPointsDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatActivityCardsTest {
    @Test
    fun liveCardsStayFirstAndHistoryOpensReadOnly() {
        ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val cards = activity.findViewById<LinearLayout>(R.id.happeningCards)
                assertEquals(3, cards.childCount)
                assertTrue(cards.getChildAt(0).findViewById<View>(R.id.predictionTrackAction).isShown)
                assertTrue(cards.getChildAt(1).findViewById<View>(R.id.happeningTimer).isShown)
                cards.getChildAt(2).performClick()
                assertEquals(5, cards.childCount)
                cards.getChildAt(4).findViewById<View>(R.id.happeningAction).performClick()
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
    fun pointsOpensBothLiveEventsWithoutExpandingTheOverlay() {
        ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
            for ((shortcut, card) in listOf(R.id.livePoll to R.id.pollCard, R.id.livePrediction to R.id.predictionCard)) {
                scenario.onActivity { it.findViewById<View>(R.id.channelPoints).performClick() }
                scenario.checkDialog { root ->
                    assertTrue(root.findViewById<View>(R.id.livePoll).isShown)
                    assertTrue(root.findViewById<View>(R.id.livePrediction).isShown)
                    root.findViewById<View>(shortcut).performClick()
                }
                scenario.checkDialog { root ->
                    assertTrue(root.findViewById<View>(card).isShown)
                    assertFalse(root.findViewById<View>(R.id.rewardContent).isShown)
                    root.findViewById<View>(R.id.close).performClick()
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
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
