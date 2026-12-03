package org.nirobo.browser

import android.annotation.SuppressLint
import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView

/**
 * The cards of the tab screen: 2 columns (4 on a wide screen).
 * Hold a card, then drag it up, down or sideways to move that tab.
 * Child number N is always card number N; dragging never changes the child order.
 */
internal class TabGrid(
    context: Context,
    private val scroll: ScrollView,
    private val onMove: (Int, Int) -> Unit
) : ViewGroup(context) {

    /** Off while the search box is filtering, because hidden cards would confuse the order. */
    var canDrag = true

    private val gap = (14 * resources.displayMetrics.density).toInt()
    private var cols = 2
    private var cellW = 0
    private var cellH = 0

    private var dragged: View? = null
    private var target = 0
    private var rawX = 0f
    private var rawY = 0f
    private var startX = 0f
    private var startY = 0f
    private var startScroll = 0

    private fun visibleCards(): List<View> = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        cols = if (w / resources.displayMetrics.density > 600) 4 else 2
        cellW = maxOf(0, (w - gap * (cols + 1)) / cols)
        cellH = (cellW * 1.3f).toInt()
        val cards = visibleCards()
        for (c in cards) {
            c.measure(
                MeasureSpec.makeMeasureSpec(cellW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(cellH, MeasureSpec.EXACTLY)
            )
        }
        val rows = (cards.size + cols - 1) / cols
        setMeasuredDimension(w, rows * (cellH + gap) + gap)
    }

    private fun colX(i: Int): Int = gap + (i % cols) * (cellW + gap)
    private fun rowY(i: Int): Int = gap + (i / cols) * (cellH + gap)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for ((i, c) in visibleCards().withIndex()) c.layout(colX(i), rowY(i), colX(i) + cellW, rowY(i) + cellH)
    }

    /** Adds a card and wires up hold-and-drag. The card keeps its own click listener. */
    @SuppressLint("ClickableViewAccessibility")
    fun addCard(card: View) {
        addView(card)
        card.setOnTouchListener { v, e ->
            rawX = e.rawX
            rawY = e.rawY
            if (dragged !== v) return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> drag(v)
                MotionEvent.ACTION_UP -> drop(v, true)
                MotionEvent.ACTION_CANCEL -> drop(v, false)
            }
            true
        }
        card.setOnLongClickListener { v ->
            if (canDrag) {
                dragged = v
                target = indexOfChild(v)
                startX = rawX
                startY = rawY
                startScroll = scroll.scrollY
                parent.requestDisallowInterceptTouchEvent(true)
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                v.translationZ = gap.toFloat()
                v.animate().scaleX(1.06f).scaleY(1.06f).setDuration(120).start()
            }
            true
        }
    }

    private fun drag(v: View) {
        // near the top or bottom edge: scroll the list so far-away places can be reached
        val at = IntArray(2)
        scroll.getLocationOnScreen(at)
        val edge = cellH / 3
        if (rawY < at[1] + edge) scroll.scrollBy(0, -gap)
        else if (rawY > at[1] + scroll.height - edge) scroll.scrollBy(0, gap)

        v.translationX = rawX - startX
        v.translationY = rawY - startY + (scroll.scrollY - startScroll)

        val cx = v.left + v.translationX + cellW / 2f
        val cy = v.top + v.translationY + cellH / 2f
        val col = ((cx - gap / 2f) / (cellW + gap)).toInt().coerceIn(0, cols - 1)
        val row = maxOf(0, ((cy - gap / 2f) / (cellH + gap)).toInt())
        val now = (row * cols + col).coerceIn(0, childCount - 1)
        if (now == target) return
        target = now
        // the other cards slide aside to show where this one will land
        val from = indexOfChild(v)
        for (i in 0 until childCount) {
            if (i == from) continue
            val slot = when {
                from < target && i > from && i <= target -> i - 1
                from > target && i >= target && i < from -> i + 1
                else -> i
            }
            getChildAt(i).animate()
                .translationX((colX(slot) - colX(i)).toFloat())
                .translationY((rowY(slot) - rowY(i)).toFloat())
                .setDuration(160).start()
        }
    }

    private fun drop(v: View, keep: Boolean) {
        dragged = null
        v.isPressed = false
        val from = indexOfChild(v)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            c.animate().cancel()
            c.translationX = 0f
            c.translationY = 0f
            c.translationZ = 0f
            c.scaleX = 1f
            c.scaleY = 1f
        }
        if (keep && from >= 0 && target != from) onMove(from, target)
    }
}
