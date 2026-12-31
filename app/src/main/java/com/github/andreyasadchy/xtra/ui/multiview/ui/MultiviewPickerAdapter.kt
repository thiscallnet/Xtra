package com.github.andreyasadchy.xtra.ui.multiview.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.MultiviewPickerListItemBinding
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.common.streamContentsSame
import com.github.andreyasadchy.xtra.ui.common.setVerifiedPartnerName
import com.github.andreyasadchy.xtra.ui.multiview.MultiviewSessionReducer.stableIdentity

class MultiviewPickerAdapter(
    private val isExcluded: (Stream) -> Boolean,
    private val canAdd: () -> Boolean,
    private val isSelected: (Stream) -> Boolean,
    private val onClick: (Stream) -> Unit,
) : PagingDataAdapter<Stream, MultiviewPickerAdapter.ViewHolder>(DIFF_CALLBACK) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return ViewHolder(MultiviewPickerListItemBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        getItem(position)?.let(holder::bind)
    }

    fun refreshSelection() {
        notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
    }

    inner class ViewHolder(
        private val binding: MultiviewPickerListItemBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(stream: Stream) {
            val excluded = isExcluded(stream)
            binding.channelName.setVerifiedPartnerName(
                stream.channelName ?: stream.channelLogin.orEmpty(),
                stream.broadcasterType,
            )
            binding.streamTitle.text = stream.title.orEmpty()
            binding.streamTitle.visibility = if (stream.title.isNullOrBlank()) android.view.View.GONE else android.view.View.VISIBLE
            binding.metadata.text = listOfNotNull(
                stream.gameName,
                stream.viewerCount?.let { binding.root.resources.getQuantityString(R.plurals.viewers, it, it.toString()) },
            ).joinToString(" · ")
            binding.metadata.visibility = if (binding.metadata.text.isNullOrBlank()) android.view.View.GONE else android.view.View.VISIBLE
            binding.selected.isChecked = isSelected(stream)
            val enabled = !excluded && (binding.selected.isChecked || canAdd())
            binding.root.alpha = if (!enabled) 0.55f else 1f
            binding.root.isEnabled = enabled
            binding.root.contentDescription = if (excluded) {
                "${binding.channelName.contentDescription}, ${binding.root.context.getString(R.string.multiview_already_added)}"
            } else {
                binding.channelName.contentDescription
            }
            binding.root.setOnClickListener { if (enabled) onClick(stream) }
        }
    }

    companion object {
        private val PAYLOAD_SELECTION = Any()
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<Stream>() {
            override fun areItemsTheSame(oldItem: Stream, newItem: Stream): Boolean {
                return stableIdentity(oldItem) == stableIdentity(newItem)
            }

            override fun areContentsTheSame(oldItem: Stream, newItem: Stream): Boolean {
                return streamContentsSame(oldItem, newItem)
            }
        }
    }
}
