package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameCallbackSamplesTest {
    @Test
    fun emptyPollsExcludeTransfersOfHeldBuffersAndIntentionalDeferrals() {
        val samples = CodecPollSamples()
        fun pass(work: CodecPollSamples.() -> Unit) {
            samples.begin()
            samples.input(empty = true)
            samples.work()
            samples.end()
        }
        pass { output(empty = true, buffer = false) }
        pass { release(render = true) }
        pass { release(render = false) }
        pass { queue() }
        pass { output(empty = false, buffer = false) } // Format change.
        pass { output(empty = false, buffer = true) }
        pass { excludePass() } // Deliberate deferral, no actual output poll.
        assertTrue(samples.report().contains("inputPolls=7 inputEmpty=7 queued=1"))
        assertTrue(samples.report().contains("outputPolls=3 outputEmpty=1 outputBuffers=1"))
        assertTrue(samples.report().contains("immediate=1 discards=1 emptyOnlyPasses=1"))
    }

    @Test
    fun earlyReleaseTargetIsSeparateFromCallbackDispatch() {
        val samples = FrameCallbackSamples(60f)
        samples.submit(1, 0)
        // A 13 ms offset plus 15 ms dispatch should trip neither threshold.
        assertFalse(samples.rendered(1, 13_000_000, 28_000_000))
        samples.submit(2, 50_000_000)
        assertTrue(samples.rendered(2, 50_000_000, 76_000_000))
        assertTrue(samples.report().contains("overPeriod=0 delayedCallbacks=1"))
        assertTrue(samples.report().contains("meanRenderOffsetUs=6500 meanDispatchUs=20500"))
    }

    @Test
    fun thresholdsFollowDisplayPeriod() {
        val samples = FrameCallbackSamples(120f)
        samples.submit(1, 0)
        assertTrue(samples.rendered(1, 9_000_000, 9_000_000))
        assertTrue(samples.report().contains("overPeriod=1 delayedCallbacks=0"))
    }

    @Test
    fun ringWrapAndFlushAccountForEveryTargetAndUnmatchedCallback() {
        val samples = FrameCallbackSamples(60f)
        repeat(31) { samples.submit(it.toLong(), 0) }
        samples.submit(99, 100_000_000)
        samples.submit(99, 200_000_000)
        assertTrue(samples.rendered(99, 119_000_000, 119_000_000))
        assertFalse(samples.rendered(99, 200_000_000, 200_000_000))
        assertFalse(samples.rendered(0, 0, 0))
        samples.resetPending()
        assertFalse(samples.rendered(1, 0, 0))
        assertTrue(samples.report().contains("matched=2 unmatched=2 overwritten=1 discardedTargets=30"))
    }
}
