package com.github.andreyasadchy.xtra.repository.datasource

import com.github.andreyasadchy.xtra.util.C
import org.junit.Assert.assertNull
import org.junit.Test

class StreamFeedPageLoaderTest {

    @Test
    fun `next cursor rejects repeated cursor`() {
        assertNull(
            nextStreamFeedCursor(
                api = C.GQL,
                currentCursor = "same",
                candidate = "same",
                hasNextPage = true,
            )
        )
    }
}
