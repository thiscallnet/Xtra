package com.github.andreyasadchy.xtra.ui.player

import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnPreDraw
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.util.applyTheme
import java.io.File

/** Shows the last full-size Xtra screen while the original player continues in PiP. */
internal class PipTaskActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyTheme()
        val preview = intent.getStringExtra(PipRecentsTask.EXTRA_PREVIEW_PATH)
            ?.let(::File)
            ?.takeIf(File::isFile)
            ?.let { BitmapFactory.decodeFile(it.absolutePath) }
        if (preview == null) {
            returnToStream()
            return
        }

        val sendTaskToBackAfterDraw = savedInstanceState == null &&
            intent.getBooleanExtra(PipRecentsTask.EXTRA_SEND_TASK_TO_BACK_AFTER_DRAW, false)
        intent.removeExtra(PipRecentsTask.EXTRA_SEND_TASK_TO_BACK_AFTER_DRAW)
        setIntent(intent)

        window.setBackgroundDrawable(BitmapDrawable(resources, preview))
        setContentView(R.layout.activity_pip_recents)
        val previewView = findViewById<ImageView>(R.id.recentsPreview).apply {
            contentDescription = getString(R.string.pip_recents_preview_description)
            setImageBitmap(preview)
            setOnClickListener { returnToStream() }
        }
        if (sendTaskToBackAfterDraw) {
            previewView.doOnPreDraw {
                previewView.postOnAnimation {
                    previewView.postOnAnimation {
                        if (!isFinishing) moveTaskToBack(true)
                    }
                }
            }
        }
    }

    private fun returnToStream() {
        startActivity(
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ),
        )
        finishAndRemoveTask()
    }
}
