package com.example.automediaplayer.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.automediaplayer.R
import com.example.automediaplayer.databinding.ItemRadioStationBinding
import com.example.automediaplayer.model.RadioStation

/**
 * v0.9.8 · 电台列表适配器。
 *
 * 与 [MusicListAdapter] 分开实现的原因：
 * - 电台行没有封面、没有时长（固定「直播」），字段结构完全不同；
 * - 电台 id 是字符串（url 派生），列表用 [RadioStation.stableNumericId] 做稳定 id，
 *   与媒体库的 MediaStore id 不共享命名空间。
 *
 * 选中态用播放中的 [com.example.automediaplayer.model.MusicData.id] 反查，
 * 切页签 / 搜索过滤后高亮仍跟随电台本身，不会因下标变化错位。
 */
class RadioAdapter(
    private val onClick: (RadioStation) -> Unit,
) : RecyclerView.Adapter<RadioAdapter.RadioViewHolder>() {

    private val items = mutableListOf<RadioStation>()
    private var selectedId: Long? = null

    init {
        setHasStableIds(true)
    }

    fun submitList(newItems: List<RadioStation>) {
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

    /** 高亮当前正在播放的电台；传 null 清除。 */
    fun setSelectedId(id: Long?) {
        if (selectedId == id) return
        val previous = items.indexOfFirst { it.stableId() == selectedId }
        selectedId = id
        val current = items.indexOfFirst { it.stableId() == id }
        if (previous >= 0) notifyItemChanged(previous)
        if (current >= 0 && current != previous) notifyItemChanged(current)
    }

    fun currentItems(): List<RadioStation> = items.toList()

    override fun getItemId(position: Int): Long = items[position].stableId()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RadioViewHolder {
        val binding = ItemRadioStationBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return RadioViewHolder(binding)
    }

    override fun onBindViewHolder(holder: RadioViewHolder, position: Int) {
        val station = items[position]
        holder.bind(station, station.stableId() == selectedId, onClick)
    }

    override fun getItemCount(): Int = items.size

    class RadioViewHolder(
        private val binding: ItemRadioStationBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            station: RadioStation,
            selected: Boolean,
            onClick: (RadioStation) -> Unit,
        ) {
            val context = binding.root.context
            binding.textRadioTitle.text = station.name
            binding.textRadioCategory.text = station.category
            // 自定义台用「自定义」角标替掉默认的「台」，让用户一眼看出不是内置清单。
            binding.textRadioBadge.text = if (station.id.startsWith(RadioStation.CUSTOM_ID_PREFIX)) {
                context.getString(R.string.radio_custom_badge)
            } else {
                context.getString(R.string.radio_badge)
            }
            binding.textRadioLive.text = context.getString(R.string.radio_live)
            binding.viewRadioPlayingBar.visibility = if (selected) View.VISIBLE else View.GONE

            binding.root.isActivated = selected
            binding.root.isSelected = selected
            binding.root.contentDescription = context.getString(
                R.string.cd_radio_live,
                station.name,
                station.category,
            )
            binding.root.setOnClickListener { onClick(station) }
        }
    }

    private fun RadioStation.stableId(): Long = RadioStation.stableNumericId(id)
}
