package com.github.andreyasadchy.xtra.ui.player

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import androidx.fragment.app.DialogFragment
import com.github.andreyasadchy.xtra.R

class ChatClipDialog : DialogFragment(R.layout.dialog_chat_clip) {
    private var muted = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, 0)
        muted = savedInstanceState?.getBoolean(MUTED, true) ?: true
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<View>(R.id.closeClipWindow).setOnClickListener { dismiss() }
        view.findViewById<CompoundButton>(R.id.streamAudio).apply {
            text = listOfNotNull(arguments?.getString(STREAM_NAME), getString(R.string.volume)).joinToString(" \u00b7 ")
            isChecked = !muted
            setOnCheckedChangeListener { _, checked ->
                muted = !checked
                syncAudio()
            }
        }
        if (savedInstanceState == null) {
            childFragmentManager.beginTransaction()
                .add(R.id.clipWindowPlayer, Media3Fragment::class.java, Bundle(requireArguments()))
                .commitNow()
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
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
    }

    companion object {
        const val TAG = "chatClipWindow"
        const val STREAM_NAME = "streamName"
        private const val MUTED = "streamMuted"
    }
}
