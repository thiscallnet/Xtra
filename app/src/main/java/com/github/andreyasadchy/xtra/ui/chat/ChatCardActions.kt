package com.github.andreyasadchy.xtra.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.view.View
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat.getSystemService
import androidx.core.view.isVisible
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.DialogChatMessageClickBinding
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.prefs
import com.google.mlkit.nl.translate.TranslateLanguage
import java.util.Locale

internal class ChatCardActions {
    private var selectedLanguage: String? = null

    fun bind(
        binding: DialogChatMessageClickBinding,
        chatMessage: ChatMessage,
        dismiss: () -> Unit,
        onTranslate: (ChatMessage, String?) -> Unit,
    ) {
        with(binding) {
            val clipboard = getSystemService(root.context, ClipboardManager::class.java)
            copyClip.isVisible = !chatMessage.message.isNullOrBlank()
            copyClip.setOnClickListener {
                clipboard?.setPrimaryClip(ClipData.newPlainText("label", chatMessage.message))
                dismiss()
            }
            val prefs = root.context.prefs()
            val debugCopy = prefs.getBoolean(C.DEBUG_CHAT_FULL_MSG, false)
            val translate = prefs.getBoolean(C.CHAT_TRANSLATE, false) &&
                (chatMessage.message != null || chatMessage.systemMsg != null) &&
                Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a"
            moreActions.isVisible = debugCopy || translate
            moreActions.setOnClickListener { anchor ->
                val popup = PopupMenu(anchor.context, anchor)
                if (debugCopy) {
                    popup.menu.add(R.string.copy_fullmsg).setOnMenuItemClickListener {
                        clipboard?.setPrimaryClip(ClipData.newPlainText("label", chatMessage.fullMsg))
                        dismiss()
                        true
                    }
                }
                if (translate) {
                    popup.menu.add(R.string.translate_message).setOnMenuItemClickListener {
                        onTranslate(chatMessage, null)
                        true
                    }
                    popup.menu.add(R.string.translate_from_selected).setOnMenuItemClickListener {
                        chooseLanguage(anchor, chatMessage, onTranslate)
                        true
                    }
                }
                popup.show()
            }
        }
    }

    private fun chooseLanguage(anchor: View, chatMessage: ChatMessage, onTranslate: (ChatMessage, String?) -> Unit) {
        val languages = TranslateLanguage.getAllLanguages()
        val names = languages.map { Locale.forLanguageTag(it).displayName }.toTypedArray()
        anchor.context.getAlertDialogBuilder()
            .setSingleChoiceItems(names, languages.indexOf(selectedLanguage)) { _, which ->
                languages.getOrNull(which)?.let { language ->
                    selectedLanguage = language
                }
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                selectedLanguage?.let {
                    onTranslate(chatMessage, it)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
