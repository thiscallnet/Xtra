package com.github.andreyasadchy.xtra.ui.player

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.ToggleButton
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.DialogFragment
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.color.MaterialColors

class ChatClipDialog : DialogFragment(R.layout.dialog_chat_clip) {
    private var muted = true
    private var horizontal = 0.5f
    private var vertical = 0.5f
    private var replayVisible = false
    private var portrait = true
    internal var replayWidth = 0
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, 0)
        horizontal = savedInstanceState?.getFloat(X, 0.5f) ?: 0.5f
        vertical = savedInstanceState?.getFloat(Y, 0.5f) ?: 0.5f
        muted = savedInstanceState?.getBoolean(MUTED, true) ?: true
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<View>(R.id.closeClipWindow).setOnClickListener { dismiss() }
        view.findViewById<TextView>(R.id.clipTitle).text = arguments?.getString(CLIP_TITLE)
        val audio = view.findViewById<ToggleButton>(R.id.streamAudio)
        val channel = streamName
        audio.textOn = channel
        audio.textOff = channel
        audio.text = channel
        audio.contentDescription = "$channel, ${getString(R.string.volume)}"
        audio.isChecked = !muted
        fun renderAudio() {
            val icon = if (muted) R.drawable.ic_clip_muted else R.drawable.ic_pref_volume
            val color = if (muted) com.google.android.material.R.attr.colorOnSurfaceVariant
                else androidx.appcompat.R.attr.colorPrimary
            val tint = MaterialColors.getColor(audio, color)
            audio.setTextColor(tint)
            val drawable = requireContext().getDrawable(icon)?.mutate()?.apply { setTint(tint) }
            audio.setCompoundDrawablesRelativeWithIntrinsicBounds(drawable, null, null, null)
        }
        renderAudio()
        audio.setOnCheckedChangeListener { _, checked ->
            muted = !checked
            renderAudio()
            syncAudio()
        }
        val panel = view.findViewById<View>(R.id.clipPanel)
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> resizePanel() }
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionPanel(view, panel) }
        installDrag(view, panel)
        view.setOnClickListener { dismiss() }
        if (savedInstanceState == null) {
            childFragmentManager.beginTransaction()
                .add(R.id.clipWindowPlayer, Media3Fragment::class.java, Bundle(requireArguments()))
                .commitNow()
        }
    }

    internal fun bindVideoAction(button: View, belowReplay: Boolean) {
        val action = requireView().findViewById<View>(R.id.openClipVideo)
        action.visibility = if (belowReplay) View.GONE else View.VISIBLE
        button.visibility = if (belowReplay) View.VISIBLE else View.GONE
        action.setOnClickListener { button.performClick() }
        resizePanel()
    }

    internal fun setReplayVisible(visible: Boolean, isPortrait: Boolean) {
        replayVisible = visible
        portrait = isPortrait
        resizePanel()
    }

    private val streamName get() = arguments?.getString(STREAM_NAME) ?: getString(R.string.live)

    private fun resizePanel() {
        val root = view ?: return
        if (root.width == 0 || root.height == 0) return
        val panel = root.findViewById<View>(R.id.clipPanel)
        val header = root.findViewById<View>(R.id.clipHeader).layoutParams.height
        val reserveReplay = replayVisible && (portrait || !phoneChatOverlayEnabled(requireContext()))
        val size = clipPanelSize(
            root.width, root.height, header, portrait, reserveReplay,
            requireContext().prefs().getInt(C.CHAT_WIDTH_PERCENT, 30),
        )
        fitClipAudioLabel(panel, size.width, streamName)
        if (replayWidth != size.replayWidth) {
            replayWidth = size.replayWidth
            (childFragmentManager.findFragmentById(R.id.clipWindowPlayer) as? Media3PlayerFragment)
                ?.refreshWindowReplayWidth()
        }
        if (panel.layoutParams.width != size.width || panel.layoutParams.height != size.height) {
            panel.updateLayoutParams {
                width = size.width
                height = size.height
            }
        }
        positionPanel(root, panel)
    }

    private fun positionPanel(root: View, panel: View) {
        panel.x = horizontal * (root.width - panel.width).coerceAtLeast(0)
        panel.y = vertical * (root.height - panel.height).coerceAtLeast(0)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installDrag(root: View, panel: View) {
        var offsetX = 0f
        var offsetY = 0f
        panel.findViewById<View>(R.id.clipHeader).setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    offsetX = event.rawX - panel.x
                    offsetY = event.rawY - panel.y
                }
                MotionEvent.ACTION_MOVE -> {
                    horizontal = clipPosition(event.rawX - offsetX, root.width - panel.width)
                    vertical = clipPosition(event.rawY - offsetY, root.height - panel.height)
                    positionPanel(root, panel)
                }
            }
            true
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.28f)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        syncAudio()
    }

    internal fun syncAudio() {
        (parentFragment as? Media3Fragment)?.setStreamMutedForClip(muted)
    }

    override fun onStop() {
        (parentFragment as? Media3Fragment)?.setStreamMutedForClip(null)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(MUTED, muted)
        outState.putFloat(X, horizontal)
        outState.putFloat(Y, vertical)
    }

    companion object {
        const val TAG = "chatClipWindow"
        const val CLIP_TITLE = "clipWindowTitle"
        private const val X = "panelX"
        private const val Y = "panelY"
        const val STREAM_NAME = "streamName"
        private const val MUTED = "streamMuted"
    }
}

internal fun fitClipAudioLabel(panel: View, width: Int, streamName: String) {
    val bar = panel.findViewById<View>(R.id.clipHeader)
    val audio = panel.findViewById<ToggleButton>(R.id.streamAudio)
    val video = panel.findViewById<View>(R.id.openClipVideo)
    val close = panel.findViewById<View>(R.id.closeClipWindow)
    val space = width - bar.paddingLeft - bar.paddingRight - close.layoutParams.width -
        (if (video.visibility == View.VISIBLE) video.layoutParams.width else 0)
    // Keep a full touch target for dragging even when the channel fills its maximum width.
    val iconOnly = space < audio.maxWidth + bar.layoutParams.height
    val label = if (iconOnly) "" else streamName
    if (audio.textOn == label) return
    audio.textOn = label
    audio.textOff = label
    audio.text = label
    audio.updateLayoutParams {
        this.width = if (iconOnly) bar.layoutParams.height else ViewGroup.LayoutParams.WRAP_CONTENT
    }
    val padding = if (iconOnly) bar.layoutParams.height / 4 else bar.layoutParams.height / 6
    audio.setPaddingRelative(padding, audio.paddingTop, padding, audio.paddingBottom)
}
