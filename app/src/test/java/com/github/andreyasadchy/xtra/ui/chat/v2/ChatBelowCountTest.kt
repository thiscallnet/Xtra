package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.ui.chat.v2.ui.countBelow
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatBelowCountTest {
    @Test fun liveWindowCountsOnlyRowsPastTheLastVisibleRow() {
        assertEquals(3L, countBelow(6, 10, null, 100, 10))
        assertEquals(0L, countBelow(9, 10, null, 100, 10))
        assertEquals(0L, countBelow(-1, 0, null, 100, 0))
    }

    @Test fun historyCountsAcrossOverlappingPagesAndEvictions() {
        assertEquals(105L, countBelow(4, 10, 200, 300, 10))
        assertEquals(105L, countBelow(1, 7, 203, 300, 10))
        assertEquals(106L, countBelow(1, 7, 203, 301, 10))
    }
}
