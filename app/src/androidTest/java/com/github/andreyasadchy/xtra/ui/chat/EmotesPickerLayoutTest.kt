package com.github.andreyasadchy.xtra.ui.chat

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import com.google.android.material.tabs.TabLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.view.GridAutofitLayoutManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmotesPickerLayoutTest {

    @Test
    fun narrowPickerLabelsFitAndContrastAcrossThemes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            for (theme in listOf(
                R.style.BaseLightTheme, R.style.BaseDarkTheme, R.style.BaseAmoledTheme, R.style.BaseBlueTheme,
                R.style.ModernTheme, R.style.ModernAmoledTheme, R.style.ExpressiveLightTheme,
                R.style.ExpressiveDarkTheme, R.style.ExpressiveAmoledTheme, R.style.ExpressiveBlueTheme,
            )) {
                val context = ContextThemeWrapper(instrumentation.targetContext, theme)
                val inflater = LayoutInflater.from(context)
                val bar = inflater.inflate(R.layout.view_compact_emote_tabs, null)
                val tabs = bar.findViewById<TabLayout>(R.id.compactTabLayout)
                repeat(6) { tabs.addTab(tabs.newTab().setIcon(R.drawable.ic_picker_grid_24)) }
                val name = bar.findViewById<TextView>(R.id.compactTabName)
                name.text = "7TV/BTTV/FFZ"
                val header = inflater.inflate(R.layout.fragment_emotes_section_header, null)
                val title = header.findViewById<TextView>(R.id.title)
                title.text = context.getString(R.string.picker_scope_personal, "7TV")
                val width = (288 * context.resources.displayMetrics.density).toInt()
                for (view in listOf(bar, header)) {
                    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    view.layout(0, 0, width, view.measuredHeight)
                }
                for (label in listOf(title, name)) {
                    val attr = if (label === title) com.google.android.material.R.attr.colorSurface
                        else com.google.android.material.R.attr.colorSurfaceContainer
                    val background = MaterialColors.getColor(label, attr)
                    val ratio = ColorUtils.calculateContrast(label.currentTextColor, background)
                    assertTrue("${context.resources.getResourceEntryName(theme)} ${label.text} contrast $ratio", ratio >= 4.5)
                    assertEquals(1, label.lineCount)
                    assertEquals(0, label.layout.getEllipsisCount(0))
                }
                assertEquals(bar.height, tabs.height)
                assertTrue(tabs.getTabAt(5)!!.view.right <= width)
            }
        }
    }

    @Test
    fun pickerImageScalesSmallEmotesToTheCell() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val item = LayoutInflater.from(context)
            .inflate(R.layout.fragment_emotes_list_item, null)
        val imageButton = item.findViewById<ImageButton>(R.id.emote)
        val size = (48 * context.resources.displayMetrics.density).toInt()
        imageButton.setImageDrawable(
            BitmapDrawable(
                context.resources,
                Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
            ),
        )
        imageButton.measure(
            View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
        )
        imageButton.layout(0, 0, size, size)

        val matrixValues = FloatArray(9)
        imageButton.imageMatrix.getValues(matrixValues)

        assertEquals(ImageView.ScaleType.FIT_CENTER, imageButton.scaleType)
        assertTrue(matrixValues[Matrix.MSCALE_X] > 1f)
        assertTrue(matrixValues[Matrix.MSCALE_Y] > 1f)
    }

    @Test
    fun pickerCellsStayInsideTheRightEdge() {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.DarkTheme)
        val pickerWidth = (640 * context.resources.displayMetrics.density).toInt()
        val pickerHeight = (150 * context.resources.displayMetrics.density).toInt()
        val pickerRoot = LayoutInflater.from(context)
            .inflate(R.layout.fragment_emotes, null)
        val picker = pickerRoot.findViewById<RecyclerView>(R.id.emotesRecyclerView).apply {
            layoutManager = GridAutofitLayoutManager(context, (50 * context.resources.displayMetrics.density).toInt())
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    return object : RecyclerView.ViewHolder(
                        LayoutInflater.from(parent.context)
                            .inflate(R.layout.fragment_emotes_list_item, parent, false),
                    ) {}
                }

                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit

                override fun getItemCount(): Int = 24
            }
        }

        pickerRoot.measure(
            View.MeasureSpec.makeMeasureSpec(pickerWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(pickerHeight, View.MeasureSpec.EXACTLY),
        )
        pickerRoot.layout(0, 0, pickerWidth, pickerHeight)

        val rightmostDecoratedEdge = (0 until picker.childCount)
            .maxOf { childIndex ->
                picker.layoutManager!!.getDecoratedRight(picker.getChildAt(childIndex))
            }
        assertTrue(
            "An emote cell extends past the picker: $rightmostDecoratedEdge > $pickerWidth",
            rightmostDecoratedEdge <= pickerWidth,
        )
    }
}
