package com.github.andreyasadchy.xtra.ui.player

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.ToggleButton
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatClipHeaderTest {
    @Test
    fun narrowPanelKeepsActionsAndDragAreaThenRestoresTheChannelLabel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.DarkTheme)
            val root = LayoutInflater.from(context).inflate(R.layout.dialog_chat_clip, null)
            val header = root.findViewById<View>(R.id.clipHeader)
            val close = root.findViewById<View>(R.id.closeClipWindow)
            val video = root.findViewById<View>(R.id.openClipVideo)
            val audio = root.findViewById<ToggleButton>(R.id.streamAudio)
            val channel = "LongChannelNameForTesting"
            audio.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_clip_muted, 0, 0, 0)
            video.visibility = View.VISIBLE
            val target = close.layoutParams.width
            for (dp in listOf(216, 360, 216)) {
                val width = (dp * context.resources.displayMetrics.density).roundToInt()
                fitClipAudioLabel(root, width, channel)
                audio.toggle()
                header.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(target, View.MeasureSpec.EXACTLY),
                )
                header.layout(0, 0, width, target)
                assertEquals(if (dp == 216) "" else channel, audio.text.toString())
                for (control in listOf(video, audio, close, root.findViewById<View>(R.id.clipTitle))) {
                    assertTrue(control.left >= 0 && control.right <= width)
                    assertTrue(control.width >= target)
                }
            }
        }
    }
}
