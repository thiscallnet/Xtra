package com.github.andreyasadchy.xtra.ui

import android.content.res.Configuration
import android.graphics.Color
import android.widget.ImageView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.SearchView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class LegibilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun searchIconsContrastWithTheirFields() = instrumentation.runOnMainSync {
        for (theme in listOf(R.style.ExpressiveLightTheme, R.style.ExpressiveDarkTheme)) {
            val themed = ContextThemeWrapper(context, theme)
            for (layout in listOf(R.layout.fragment_search, R.layout.activity_settings)) {
                // Use the real attributes without creating the settings navigation host.
                themed.resources.getLayout(layout).use { xml ->
                    do {
                        val event = xml.next()
                        check(event != XmlPullParser.END_DOCUMENT) { "SearchView missing in $layout" }
                    } while (xml.name != SearchView::class.java.name)
                    assertEquals(XmlPullParser.START_TAG, xml.eventType)
                    val field = SearchView(themed, xml)
                    val image = requireNotNull(field.findViewById<ImageView>(androidx.appcompat.R.id.search_mag_icon))
                    val icon = image.drawable.toBitmap(64, 64)
                    val pixels = IntArray(64 * 64)
                    icon.getPixels(pixels, 0, 64, 0, 0, 64, 64)
                    val stroke = pixels.first { Color.alpha(it) == 255 }
                    val surface = field.background.toBitmap(360, 120).getPixel(180, 60)
                    val contrast = ColorUtils.calculateContrast(stroke, surface)
                    assertTrue("layout=$layout theme=$theme contrast=$contrast", contrast >= 3.0)
                }
            }
        }
    }

    @Test fun singularAndPluralAnnouncementsRespectTheLocale() {
        fun resources(language: String) = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) },
        ).resources
        fun gift(language: String, count: Int) = resources(language).getQuantityString(
            R.plurals.chat_accessibility_community_gift, count, "Reed", count, "Tier 1",
        )
        assertEquals("Reed gifted 1 Tier 1 subscription to the community.", gift("en", 1))
        assertEquals("Reed gifted 2 Tier 1 subscriptions to the community.", gift("en", 2))
        assertTrue(gift("sk", 2).contains("2 predplatné"))
        assertTrue(gift("sk", 5).contains("5 predplatných"))
        assertEquals("1 viewer", resources("en").getQuantityString(R.plurals.viewers, 1, "1"))
        assertEquals("2 viewers", resources("en").getQuantityString(R.plurals.viewers, 2, "2"))
    }
}
