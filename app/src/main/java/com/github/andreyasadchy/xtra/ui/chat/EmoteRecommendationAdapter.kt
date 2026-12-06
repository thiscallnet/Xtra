package com.github.andreyasadchy.xtra.ui.chat

import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.accessibility.AccessibilityViewCommand
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.ItemEmoteRecommendationBinding
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetState
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.EmoteRecommendation

class EmoteRecommendationAdapter(
    private val assets: ChatAssetRepository,
    private val clickListener: (EmoteRecommendation) -> Unit,
    private val favoriteToggleListener: (EmoteRecommendation) -> Unit,
    private val favoriteStatus: (EmoteRecommendation) -> Boolean,
) : ListAdapter<EmoteRecommendation, EmoteRecommendationAdapter.ViewHolder>(DIFF_CALLBACK) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder = ViewHolder(
        ItemEmoteRecommendationBinding.inflate(LayoutInflater.from(parent.context), parent, false),
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it === FAVORITE_ACTIONS_PAYLOAD }) {
            holder.bindFavoriteAction(getItem(position))
        } else {
            holder.bind(getItem(position))
        }
    }

    fun refreshFavoriteActions() {
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount, FAVORITE_ACTIONS_PAYLOAD)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.unbind()
        super.onViewRecycled(holder)
    }

    inner class ViewHolder(
        private val binding: ItemEmoteRecommendationBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        private var observedKey: com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey? = null
        private var observer: (() -> Unit)? = null
        private var favoriteAccessibilityActionId: Int? = null

        fun bind(item: EmoteRecommendation) {
            unbind()
            val emoji = item.emoji
            if (emoji != null) {
                binding.image.isVisible = false
                binding.emoji.isVisible = true
                binding.emoji.text = emoji.value
                binding.name.text = emoji.alias
                binding.root.contentDescription = binding.root.context.getString(R.string.use_emoji, emoji.alias)
                binding.root.setOnClickListener { clickListener(item) }
                bindFavoriteAction(item)
                val key = Twemoji.asset(emoji.value).key
                observedKey = key
                binding.image.tag = key
                val updateImage: () -> Unit = {
                    binding.image.post {
                        if (binding.image.tag != key) return@post
                        when (val state = assets.peek(key)) {
                            is ChatAssetState.Ready -> {
                                val drawable = state.image.newDrawable()
                                if (drawable == null) {
                                    assets.retryIfDrawableUnavailable(key)
                                    binding.image.setImageDrawable(null)
                                    binding.image.isVisible = false
                                    binding.emoji.isVisible = true
                                } else {
                                    binding.image.setImageDrawable(drawable)
                                    binding.image.isVisible = true
                                    binding.emoji.isVisible = false
                                }
                            }
                            else -> {
                                binding.image.setImageDrawable(null)
                                binding.image.isVisible = false
                                binding.emoji.isVisible = true
                            }
                        }
                    }
                }
                observer = updateImage
                assets.observe(key, updateImage)
                updateImage()
                return
            }
            val key = item.emote.asset.key
            observedKey = key
            binding.emoji.isVisible = false
            binding.name.text = item.emote.name
            binding.root.contentDescription = binding.root.context.getString(R.string.use_emote, item.emote.name)
            binding.root.setOnClickListener { clickListener(item) }
            bindFavoriteAction(item)
            binding.image.setImageDrawable(null)
            binding.image.tag = key
            val updateImage: () -> Unit = {
                binding.image.post {
                    if (binding.image.tag != key) return@post
                    when (val state = assets.peek(key)) {
                        is ChatAssetState.Ready -> {
                            val drawable = state.image.newDrawable()
                            if (drawable == null) {
                                assets.retryIfDrawableUnavailable(key)
                                binding.image.setImageDrawable(null)
                                binding.image.isVisible = false
                            } else {
                                binding.image.setImageDrawable(drawable)
                                binding.image.isVisible = true
                            }
                        }
                        else -> {
                            binding.image.setImageDrawable(null)
                            binding.image.isVisible = false
                        }
                    }
                }
            }
            observer = updateImage
            assets.observe(key, updateImage)
            updateImage()
        }

        fun bindFavoriteAction(item: EmoteRecommendation) {
            favoriteAccessibilityActionId?.let {
                ViewCompat.removeAccessibilityAction(binding.root, it)
                favoriteAccessibilityActionId = null
            }
            val isFavorite = favoriteStatus(item)
            val actionLabel = when {
                item.emoji != null && isFavorite -> R.string.remove_emoji_from_favorites
                item.emoji != null -> R.string.add_emoji_to_favorites
                isFavorite -> R.string.remove_emote_from_favorites
                else -> R.string.add_emote_to_favorites
            }
            binding.root.setOnLongClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                favoriteToggleListener(item)
                true
            }
            favoriteAccessibilityActionId = ViewCompat.addAccessibilityAction(
                binding.root,
                binding.root.context.getString(actionLabel),
                AccessibilityViewCommand { _, _ ->
                    favoriteToggleListener(item)
                    true
                },
            )
        }

        fun unbind() {
            observer?.let { callback -> observedKey?.let { assets.removeObserver(it, callback) } }
            observer = null
            observedKey = null
            favoriteAccessibilityActionId?.let { ViewCompat.removeAccessibilityAction(binding.root, it) }
            favoriteAccessibilityActionId = null
            binding.image.tag = null
            binding.image.setImageDrawable(null)
            binding.image.isVisible = false
            binding.emoji.isVisible = false
            binding.emoji.text = null
            binding.root.setOnClickListener(null)
            binding.root.setOnLongClickListener(null)
        }
    }

    private companion object {
        val FAVORITE_ACTIONS_PAYLOAD = Any()

        val DIFF_CALLBACK = object : DiffUtil.ItemCallback<EmoteRecommendation>() {
            override fun areItemsTheSame(oldItem: EmoteRecommendation, newItem: EmoteRecommendation): Boolean =
                if (oldItem.emoji != null || newItem.emoji != null) {
                    oldItem.emoji?.alias == newItem.emoji?.alias
                } else {
                    oldItem.emote.provider == newItem.emote.provider &&
                            oldItem.emote.id == newItem.emote.id &&
                            oldItem.emote.scope == newItem.emote.scope
                }

            override fun areContentsTheSame(oldItem: EmoteRecommendation, newItem: EmoteRecommendation): Boolean =
                oldItem == newItem
        }
    }
}
