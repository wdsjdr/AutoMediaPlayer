package com.example.automediaplayer.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.automediaplayer.databinding.ItemAudiobookBookBinding
import com.example.automediaplayer.databinding.ItemAudiobookChapterBinding

/**
 * v0.9.5 · 有声书二级列表：一级书目、二级章节。
 *
 * 两级共用同一个 RecyclerView 与 adapter，通过 [submitBooks] / [submitChapters] 切换；
 * 行内容全部由 Activity 预先本地化好再传入，adapter 只负责绑定，方便复用既有视觉。
 */
class AudiobookLibraryAdapter(
    private val onBookClick: (BookRow) -> Unit,
    private val onChapterClick: (ChapterRow) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** 书目行：meta 形如「共 3 章 · 已听至 第2章 3:20」。 */
    data class BookRow(
        val key: String,
        val title: String,
        val meta: String,
        val chapterCountText: String,
    )

    /** 章节行：meta 形如「第1章 · 已听至 3:20」。 */
    data class ChapterRow(
        val trackId: Long,
        val indexText: String,
        val title: String,
        val meta: String,
        val durationText: String,
        val current: Boolean,
    )

    private sealed interface Row {
        val stableId: Long
    }

    private data class BookItem(val row: BookRow) : Row {
        override val stableId: Long = row.key.hashCode().toLong()
    }

    private data class ChapterItem(val row: ChapterRow) : Row {
        override val stableId: Long = row.trackId
    }

    private val rows = mutableListOf<Row>()

    init {
        setHasStableIds(true)
    }

    fun submitBooks(books: List<BookRow>) {
        submit(books.map(::BookItem))
    }

    fun submitChapters(chapters: List<ChapterRow>) {
        submit(chapters.map(::ChapterItem))
    }

    private fun submit(newRows: List<Row>) {
        val old = rows.toList()
        val diff = DiffUtil.calculateDiff(
            object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = old.size

                override fun getNewListSize(): Int = newRows.size

                override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                    old[oldPos].stableId == newRows[newPos].stableId

                override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
                    old[oldPos] == newRows[newPos]
            },
        )
        rows.clear()
        rows.addAll(newRows)
        diff.dispatchUpdatesTo(this)
    }

    override fun getItemId(position: Int): Long = rows[position].stableId

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is BookItem -> TYPE_BOOK
        is ChapterItem -> TYPE_CHAPTER
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_BOOK) {
            BookViewHolder(ItemAudiobookBookBinding.inflate(inflater, parent, false))
        } else {
            ChapterViewHolder(ItemAudiobookChapterBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is BookItem -> (holder as BookViewHolder).bind(row.row, onBookClick)
            is ChapterItem -> (holder as ChapterViewHolder).bind(row.row, onChapterClick)
        }
    }

    override fun getItemCount(): Int = rows.size

    private class BookViewHolder(
        private val binding: ItemAudiobookBookBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(row: BookRow, onClick: (BookRow) -> Unit) {
            binding.textBookTitle.text = row.title
            binding.textBookMeta.text = row.meta
            binding.textBookChapterCount.text = row.chapterCountText
            binding.root.contentDescription = row.title
            binding.root.setOnClickListener {
                if (bindingAdapterPosition != RecyclerView.NO_POSITION) onClick(row)
            }
        }
    }

    private class ChapterViewHolder(
        private val binding: ItemAudiobookChapterBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(row: ChapterRow, onClick: (ChapterRow) -> Unit) {
            binding.textChapterIndex.text = row.indexText
            binding.textChapterTitle.text = row.title
            binding.textChapterMeta.text = row.meta
            binding.textChapterDuration.text = row.durationText
            binding.root.isActivated = row.current
            binding.root.isSelected = row.current
            binding.textChapterIndex.visibility = View.VISIBLE
            binding.root.contentDescription = row.meta.ifBlank { row.title }
            binding.root.setOnClickListener {
                if (bindingAdapterPosition != RecyclerView.NO_POSITION) onClick(row)
            }
        }
    }

    private companion object {
        const val TYPE_BOOK = 0
        const val TYPE_CHAPTER = 1
    }
}
