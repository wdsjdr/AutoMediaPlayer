package com.example.automediaplayer.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/**
 * v0.8.0 · UI fix — always lays out as a square.
 *
 * The player stage on this head unit is only ~400dp tall, so a fixed 236dp
 * cover used to be squeezed into a 2.4:1 letterbox by the parent row. The
 * side is now the smaller of the requested width and the height offered by
 * the parent, which keeps the artwork 1:1 at any viewport height while still
 * capping the size at [dimen/cover_frame].
 */
class SquareFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val requested = MeasureSpec.getSize(widthMeasureSpec)
        val offered = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> requested
            else -> MeasureSpec.getSize(heightMeasureSpec)
        }
        val side = minOf(requested, offered).coerceAtLeast(0)
        val exact = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
        super.onMeasure(exact, exact)
    }
}