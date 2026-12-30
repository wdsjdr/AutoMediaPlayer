package com.example.automediaplayer.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.automediaplayer.R
import com.example.automediaplayer.playback.CoverArtLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.example.automediaplayer.databinding.ItemMusicBinding
import com.example.automediaplayer.model.MusicData
import com.example.automediaplayer.util.TimeUtils

/**
 * 媒体库与播放队列共用的歌曲列表适配器。
 *
 * 使用 stable id（[MusicData.id]）+ selectedSongId 标记当前曲目，搜索/排序/刷新后
 * 高亮仍跟随歌曲本身，不会因列表下标变化而错位。
 */
class MusicListAdapter(
    private val coverArtLoader: CoverArtLoader? = null,
    private val onClick: (MusicData) -> Unit,
) : RecyclerView.Adapter<MusicListAdapter.MusicViewHolder>() {

    private val items = mutableListOf<MusicData>()
    private val missingCoverIds = mutableSetOf<Long>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var selectedSongId: Long? = null

    init {
        setHasStableIds(true)
    }

    fun submitList(newItems: List<MusicData>) {
        val oldItems = items.toList()
        val diff = DiffUtil.calculateDiff(
            object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldItems.size

                override fun getNewListSize(): Int = newItems.size

                override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                    oldItems[oldPos].id == newItems[newPos].id

                override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
                    oldItems[oldPos] == newItems[newPos]
            },
        )
        items.clear()
        items.addAll(newItems)
        diff.dispatchUpdatesTo(this)
    }

    fun setSelectedSongId(songId: Long?) {
        if (selectedSongId == songId) return
        val previousIndex = items.indexOfFirst { it.id == selectedSongId }
        selectedSongId = songId
        val currentIndex = items.indexOfFirst { it.id == songId }
        if (previousIndex >= 0) notifyItemChanged(previousIndex)
        if (currentIndex >= 0 && currentIndex != previousIndex) notifyItemChanged(currentIndex)
    }

    override fun getItemId(position: Int): Long = items[position].id

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MusicViewHolder {
        val binding = ItemMusicBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return MusicViewHolder(binding)
    }

    override fun onBindViewHolder(holder: MusicViewHolder, position: Int) {
        val song = items[position]
        holder.bind(song, song.id == selectedSongId, onClick, items)
        holder.bindCover(song, coverArtLoader, scope, missingCoverIds)
    }

    override fun onViewRecycled(holder: MusicViewHolder) {
        holder.clearCover()
        super.onViewRecycled(holder)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        scope.cancel()
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun getItemCount(): Int = items.size

    class MusicViewHolder(
        private val binding: ItemMusicBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        private var coverJob: Job? = null

        fun bind(
            song: MusicData,
            selected: Boolean,
            onClick: (MusicData) -> Unit,
            items: List<MusicData>,
        ) {
            binding.textItemTitle.text = song.title.ifBlank {
                binding.root.context.getString(R.string.unknown_title)
            }
            // v0.9.8：直播曲目在数据层不带艺术家，按语言回退为「网络电台」。
            val context = binding.root.context
            val artist = song.artist.takeIf { it.isNotBlank() }
                ?: context.getString(
                    if (song.isLive) R.string.radio_network else R.string.unknown_artist,
                )
            binding.textItemArtist.text = "$artist · ${song.album}"
            binding.textItemDuration.text = if (song.isLive) {
                context.getString(R.string.radio_live)
            } else {
                TimeUtils.formatDuration(song.duration)
            }
            // 序号列默认隐藏：激活态左侧已由 bg_track_item 的竖条承担定位提示。
            binding.textItemIndex.visibility = View.GONE
            // v0.9.1：有声书复用该列显示「书」角标；v0.9.8 电台显示「台」。
            val badge = when {
                song.isAudiobook -> context.getString(R.string.audiobook_badge)
                song.isLive -> context.getString(R.string.radio_badge)
                else -> null
            }
            if (badge != null) {
                binding.textItemIndex.text = badge
                binding.textItemIndex.visibility = View.VISIBLE
            } else {
                binding.textItemIndex.text = null
            }
            // 播放指示条与 bg_track_item 激活态左条视觉重复，保持 GONE 避免双竖条。
            binding.viewItemPlayingBar.visibility = View.GONE
            binding.root.isActivated = selected
            binding.root.isSelected = selected
            binding.root.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) {
                    items.getOrNull(position)?.let(onClick)
                }
            }
        }

        /** Load embedded art off the main thread; song id tag prevents recycled-row mismatches. */
        fun bindCover(
            song: MusicData,
            loader: CoverArtLoader?,
            scope: CoroutineScope,
            missingCoverIds: MutableSet<Long>,
        ) {
            coverJob?.cancel()
            binding.imageItemCover.tag = song.id
            binding.imageItemCover.setImageDrawable(null)
            binding.imageItemCover.visibility = View.GONE

            if (loader == null || song.id in missingCoverIds) return

            coverJob = scope.launch {
                val bitmap = loader.load(song)
                if (binding.imageItemCover.tag != song.id) return@launch
                if (bindingAdapterPosition == RecyclerView.NO_POSITION) return@launch
                if (bitmap == null) {
                    missingCoverIds.add(song.id)
                    return@launch
                }
                binding.imageItemCover.setImageBitmap(bitmap)
                binding.imageItemCover.visibility = View.VISIBLE
            }
        }

        fun clearCover() {
            coverJob?.cancel()
            coverJob = null
            binding.imageItemCover.tag = null
            binding.imageItemCover.setImageDrawable(null)
            binding.imageItemCover.visibility = View.GONE
        }
    }
}