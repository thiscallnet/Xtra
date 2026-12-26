package com.github.andreyasadchy.xtra.ui.settings

import android.content.DialogInterface
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.core.view.allViews
import androidx.test.core.app.ActivityScenario
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorPickerDialogTest {
    @Test
    fun draftAndLastValidColorSurviveRecreationWithoutCommitting() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            var result: String? = null
            lateinit var session: ColorPickerDialog.Session
            fun showPicker(saved: Bundle? = null) {
                scenario.onActivity { activity ->
                    val context = ContextThemeWrapper(activity, R.style.DarkTheme).apply {
                        applyOverrideConfiguration(Configuration().apply { setLocale(Locale.GERMAN) })
                    }
                    session = ColorPickerDialog.create(
                        context, context.getString(R.string.chat_alternate_color), Color.WHITE, Color.WHITE,
                        allowAlpha = true,
                        onColorSelected = {
                            result = it
                            true
                        },
                        savedState = saved,
                        previewAlternateRows = true,
                    )
                    session.dialog.show()
                }
            }

            // Let Android dispatch onShow and install the validation listener before pressing Apply.
            showPicker()
            val saved = Bundle()
            scenario.onActivity {
                session.dialog.hex().setText("802264ac")
                session.dialog.hex().setText("802")
                session.dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
                assertTrue(session.dialog.isShowing)
                session.saveState(saved)
                session.dialog.dismiss()
            }
            showPicker(saved)
            scenario.onActivity {
                assertEquals("802", session.dialog.hex().text.toString())
                assertTrue(session.dialog.window!!.decorView.allViews.any {
                    it.contentDescription?.contains("#802264AC") == true
                })
                assertNull(result)
                session.dialog.hex().setText("00123456")
                session.dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
                assertEquals("#00123456", result)
            }
        }
    }

    @Test
    fun textOnlyPickerRejectsAlphaAndCancelDiscardsValidDraft() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            var result: String? = null
            lateinit var dialog: AlertDialog
            scenario.onActivity { activity ->
                dialog = ColorPickerDialog.show(
                    activity, activity.getString(R.string.settings_chat_message_text), Color.WHITE, Color.WHITE,
                    allowAlpha = false,
                    onColorSelected = {
                        result = it
                        true
                    },
                )
            }
            scenario.onActivity {
                dialog.hex().setText("#8000FF00")
                dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
                assertTrue(dialog.isShowing)
                dialog.hex().setText("#00FF00")
                dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
            }
            scenario.onActivity {
                assertTrue(!dialog.isShowing)
                assertNull(result)
            }
        }
    }

    private fun AlertDialog.hex() = window!!.decorView.allViews.filterIsInstance<EditText>().single()
}
