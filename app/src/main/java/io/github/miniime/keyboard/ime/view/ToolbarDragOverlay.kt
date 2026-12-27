package io.github.miniime.keyboard.ime.view

import android.content.Context
import android.view.MotionEvent
import android.widget.FrameLayout
import io.github.miniime.keyboard.data.ImeSettings
import io.github.miniime.keyboard.data.ToolbarActionId

enum class ToolbarDropMode {
    SWAP,
    INSERT_BEFORE,
    INSERT_AFTER
}

data class ToolbarDropTarget(
    val action: ToolbarActionId,
    val mode: ToolbarDropMode
)

/**
 * Pure helper for swapping, inserting between slots, and toggling toolbar actions via
 * long-press drag-and-drop (in both the IME All Tools panel and the Settings screen).
 */
object ToolbarOrderHelper {

    const val TOP_ROW_SLOTS = 6

    /**
     * Classifies a pointer's horizontal fraction within a slot `[0f..1f]` into:
     * - `[0.00..0.28)` -> [ToolbarDropMode.INSERT_BEFORE]
     * - `[0.28..0.72]` -> [ToolbarDropMode.SWAP]
     * - `(0.72..1.00]` -> [ToolbarDropMode.INSERT_AFTER]
     */
    fun classifySlotDropMode(relativeX: Float): ToolbarDropMode = when {
        relativeX < 0.28f -> ToolbarDropMode.INSERT_BEFORE
        relativeX > 0.72f -> ToolbarDropMode.INSERT_AFTER
        else -> ToolbarDropMode.SWAP
    }

    fun reorderOnDrop(
        settings: ImeSettings,
        dragged: ToolbarActionId,
        target: ToolbarActionId?,
        targetIsTopBar: Boolean,
        dropMode: ToolbarDropMode = ToolbarDropMode.SWAP
    ): ImeSettings {
        if (dragged == target) return settings

        val ordered = settings.normalizedToolbarItems().toMutableList()
        val hidden = settings.hiddenToolbarItems.toMutableSet()
        val visibleTop = settings.visibleToolbarItems().take(TOP_ROW_SLOTS)

        // Appending onto empty space in top bar when fewer than 6 visible icons exist
        if (target == null) {
            if (!targetIsTopBar || dragged in visibleTop || visibleTop.size >= TOP_ROW_SLOTS) {
                return settings
            }
            hidden.remove(dragged)
            val newTop = visibleTop + dragged
            val rest = ordered.filterNot { it in newTop }
            return settings.copy(
                toolbarItems = newTop + rest,
                hiddenToolbarItems = hidden
            )
        }

        // Insert-between mode: smoothly shifts following items instead of swapping
        if (dropMode == ToolbarDropMode.INSERT_BEFORE || dropMode == ToolbarDropMode.INSERT_AFTER) {
            if (targetIsTopBar || target !in hidden) {
                hidden.remove(dragged)
            }
            ordered.remove(dragged)
            val targetIdx = ordered.indexOf(target)
            if (targetIdx < 0) return settings
            val insertIdx = if (dropMode == ToolbarDropMode.INSERT_BEFORE) targetIdx else targetIdx + 1
            ordered.add(insertIdx.coerceIn(0, ordered.size), dragged)
            val navKeys = ToolbarActionId.entries.filter { it.isNavigationEditKey }
            return settings.copy(
                toolbarItems = ordered,
                hiddenToolbarItems = hidden,
                toolbarEditKeysEnabled = navKeys.all { it !in hidden }
            )
        }

        val draggedInTop = dragged in visibleTop
        val targetInTop = target in visibleTop

        return when {
            // 1. Both in Row 1 -> exact swap
            draggedInTop && targetInTop -> {
                val i = ordered.indexOf(dragged)
                val j = ordered.indexOf(target)
                if (i >= 0 && j >= 0) {
                    ordered[i] = target
                    ordered[j] = dragged
                }
                settings.copy(toolbarItems = ordered, hiddenToolbarItems = hidden)
            }
            // 2. Dragged from All Tools grid onto a Row 1 slot -> dragged replaces target in Row 1
            !draggedInTop && targetInTop -> {
                hidden.remove(dragged)
                val newTop = visibleTop.map { if (it == target) dragged else it }
                val rest = ordered.filterNot { it in newTop }
                settings.copy(
                    toolbarItems = newTop + rest,
                    hiddenToolbarItems = hidden
                )
            }
            // 3. Dragged from Row 1 onto an All Tools grid item -> swap them so grid item enters Row 1
            draggedInTop && !targetInTop -> {
                hidden.remove(target)
                val newTop = visibleTop.map { if (it == dragged) target else it }
                val rest = ordered.filterNot { it in newTop }
                settings.copy(
                    toolbarItems = newTop + rest,
                    hiddenToolbarItems = hidden
                )
            }
            // 4. Both in All Tools grid -> swap positions in overall list
            else -> {
                val i = ordered.indexOf(dragged)
                val j = ordered.indexOf(target)
                if (i >= 0 && j >= 0) {
                    ordered[i] = target
                    ordered[j] = dragged
                }
                settings.copy(toolbarItems = ordered, hiddenToolbarItems = hidden)
            }
        }
    }

    /**
     * Reorders the visible toolbar list by moving the visible item at [fromVisibleIndex]
     * to [toVisibleIndex] (inserting between items cleanly) while preserving hidden items separately.
     */
    fun moveVisibleItem(
        settings: ImeSettings,
        fromVisibleIndex: Int,
        toVisibleIndex: Int
    ): ImeSettings {
        val visible = settings.visibleToolbarItems().toMutableList()
        if (fromVisibleIndex !in visible.indices) return settings
        val clampedTo = toVisibleIndex.coerceIn(0, visible.lastIndex)
        if (fromVisibleIndex == clampedTo) return settings
        val moved = visible.removeAt(fromVisibleIndex)
        visible.add(clampedTo, moved)
        val rest = settings.normalizedToolbarItems().filterNot { it in visible }
        return settings.copy(toolbarItems = visible + rest)
    }

    /**
     * Shows or hides [action] in the toolbar. Showing appends it cleanly to the end of
     * currently visible items so it appears predictably in the visible list.
     */
    fun setItemVisible(
        settings: ImeSettings,
        action: ToolbarActionId,
        visible: Boolean
    ): ImeSettings {
        val nextHidden = settings.hiddenToolbarItems.toMutableSet()
        val ordered = settings.normalizedToolbarItems().toMutableList()
        if (visible) {
            nextHidden.remove(action)
            val currentVisible = settings.visibleToolbarItems().filterNot { it == action }
            ordered.remove(action)
            val newVisible = currentVisible + action
            val rest = ordered.filterNot { it in newVisible }
            val navKeys = ToolbarActionId.entries.filter { it.isNavigationEditKey }
            return settings.copy(
                toolbarItems = newVisible + rest,
                hiddenToolbarItems = nextHidden,
                toolbarEditKeysEnabled = navKeys.all { it !in nextHidden }
            )
        } else {
            nextHidden.add(action)
            val navKeys = ToolbarActionId.entries.filter { it.isNavigationEditKey }
            return settings.copy(
                hiddenToolbarItems = nextHidden,
                toolbarEditKeysEnabled = navKeys.all { it !in nextHidden }
            )
        }
    }
}

/**
 * Root FrameLayout for the IME window that transparently tracks raw pointer coordinates
 * and takes over touch delivery ONLY while an in-window toolbar drag is active.
 * Avoids Android's TYPE_INPUT_METHOD restrictions on platform startDragAndDrop().
 */
class DragAwareFrameLayout(context: Context) : FrameLayout(context) {

    interface DragTouchDelegate {
        val isToolbarDragActive: Boolean
        fun onRecordTouchPosition(rawX: Float, rawY: Float)
        fun onDragMove(rawX: Float, rawY: Float)
        fun onDragDrop(rawX: Float, rawY: Float)
        fun onDragCancel()
    }

    var dragDelegate: DragTouchDelegate? = null
    private var trackedPointerId: Int = MotionEvent.INVALID_POINTER_ID

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val delegate = dragDelegate
        if (delegate == null) {
            return super.dispatchTouchEvent(ev)
        }

        if (!delegate.isToolbarDragActive) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                trackedPointerId = ev.getPointerId(0)
                delegate.onRecordTouchPosition(ev.rawX, ev.rawY)
            } else if (ev.actionMasked == MotionEvent.ACTION_MOVE) {
                val idx = ev.findPointerIndex(trackedPointerId).takeIf { it >= 0 } ?: 0
                delegate.onRecordTouchPosition(ev.getRawX(idx), ev.getRawY(idx))
            } else if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                trackedPointerId = MotionEvent.INVALID_POINTER_ID
            }
            return super.dispatchTouchEvent(ev)
        }

        val activeIdx = ev.findPointerIndex(trackedPointerId)
        val coordIdx = if (activeIdx >= 0) activeIdx else 0
        val rx = ev.getRawX(coordIdx)
        val ry = ev.getRawY(coordIdx)

        return when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                delegate.onDragMove(rx, ry)
                true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val liftedId = ev.getPointerId(ev.actionIndex)
                if (liftedId == trackedPointerId) {
                    trackedPointerId = MotionEvent.INVALID_POINTER_ID
                    delegate.onDragDrop(rx, ry)
                    val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                trackedPointerId = MotionEvent.INVALID_POINTER_ID
                delegate.onDragDrop(rx, ry)
                val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                trackedPointerId = MotionEvent.INVALID_POINTER_ID
                delegate.onDragCancel()
                super.dispatchTouchEvent(ev)
            }
            else -> true
        }
    }
}
