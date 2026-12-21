package com.github.andreyasadchy.xtra.ui.chat.v2.domain

import kotlinx.serialization.Serializable

@Serializable
@JvmInline
value class ChatMessageId(val value: String)

@Serializable
@JvmInline
value class ChatAssetKey(val value: String)

data class ChatSessionKey(val channelId: String, val generation: Long)
