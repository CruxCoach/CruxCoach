package com.cruxcoach.android.communityclient

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.snapshots.Snapshot

/**
 * Every layout a lazy list makes, taken as it is made. A frame draws the list's last layout before
 * it; an effect that moves the list runs after that frame, and its layout is drawn in the next. A
 * test that reads the list after a frame sees where such an effect moved it, not what was drawn:
 * this sees both. Close it at the end of the test.
 */
internal class ListLayouts(private val list: () -> LazyListState?) : AutoCloseable {
    /** One layout as made: its rows (index, top, height), their number, the list's lower edge for rows and the list's own height. */
    data class Layout(val rows: List<Triple<Int, Int, Int>>, val total: Int, val end: Int, val stage: String = "", val height: Int = 0) {
        /** The newest row is drawn in full, with nothing below it: the list holds the newest row. */
        val atNewest: Boolean get() = rows.lastOrNull()?.let { (index, top, height) -> index == total - 1 && top + height == end } == true

        /** For messages: where it was made, its rows and how far the newest one reaches past the end. */
        val brief: String get() = "$stage: ${rows.firstOrNull()?.first}-${rows.lastOrNull()?.first}" + rows.lastOrNull()?.let { (_, top, size) -> " +${top + size - end}" }.orEmpty() + " h$height"

        /** The top of row [index] in this layout; null when it is not on screen. */
        fun topOf(index: Int): Int? = rows.firstOrNull { it.first == index }?.second
    }

    private val made = mutableListOf<Layout>()

    /** Where the test is (a frame, the wait before it): written into each layout, for the messages. */
    var stage = ""
    private var last: LazyListLayoutInfo? = null

    // A lazy list writes its layout as it measures, outside any composition: every write shows here,
    // and a new layout is a new object (taken apart at once: a later scroll moves its rows in place).
    private val handle = Snapshot.registerGlobalWriteObserver {
        val info = Snapshot.withoutReadObservation { list()?.layoutInfo } ?: return@registerGlobalWriteObserver
        if (info !== last) {
            last = info
            made += Layout(info.visibleItemsInfo.map { Triple(it.index, it.offset, it.size) }, info.totalItemsCount, info.viewportEndOffset - info.afterContentPadding, stage, info.viewportSize.height)
        }
    }

    /** How many layouts were made so far. */
    fun mark(): Int = made.size

    /** The layouts with rows made since [mark]. */
    fun since(mark: Int): List<Layout> = made.drop(mark).filter { it.total > 0 }

    /** The layouts with rows made from mark [from] to mark [to]. */
    fun between(from: Int, to: Int): List<Layout> = made.subList(from, to).filter { it.total > 0 }

    override fun close() = handle.dispose()
}
