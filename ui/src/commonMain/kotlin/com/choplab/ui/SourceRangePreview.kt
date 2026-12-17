package com.choplab.ui

import kotlin.math.abs
import kotlin.math.roundToLong

/** Keep native frames authoritative, including the stationary endpoint beyond Float precision. */
internal data class SelectionBounds(val start: Long, val end: Long) {
    fun thumbs(frames: Long) = (start.toDouble() / frames).toFloat()..(end.toDouble() / frames).toFloat()

    fun move(value: ClosedFloatingPointRange<Float>, frames: Long): SelectionBounds {
        val prior = thumbs(frames)
        val startDelta = abs(value.start - prior.start)
        val endDelta = abs(value.endInclusive - prior.endInclusive)
        // The slider converts both endpoints through pixels. Ignore rounding on the stationary one.
        return when {
            startDelta == 0f && endDelta == 0f -> this
            startDelta > endDelta -> copy(start = (value.start.toDouble() * frames).roundToLong().coerceIn(0L, end - 1))
            else -> copy(end = (value.endInclusive.toDouble() * frames).roundToLong().coerceIn(start + 1, frames))
        }
    }
}

/**
 * A release predicts one document revision. Compose may display several replies together, or
 * receive the first during another drag. Keep newer gestures only while their predecessor matches.
 */
internal data class SourceRangePreview(
    val revision: Long,
    val confirmed: SelectionBounds,
    val submitted: List<SelectionBounds> = emptyList(),
    val dragging: SelectionBounds? = null,
) {
    val latest get() = submitted.lastOrNull() ?: confirmed
    val visible get() = dragging ?: latest

    fun reconcile(current: Long, bounds: SelectionBounds): SourceRangePreview {
        if (revision == current && bounds == confirmed) return this
        val count = current - revision
        if (count !in 1L..submitted.size.toLong() || submitted[count.toInt() - 1] != bounds) {
            return SourceRangePreview(current, bounds)
        }
        return copy(revision = current, confirmed = bounds, submitted = submitted.drop(count.toInt()))
    }

    fun move(value: ClosedFloatingPointRange<Float>, frames: Long) =
        copy(dragging = visible.move(value, frames))

    fun release(): SourceRangePreview {
        val selection = dragging ?: return this
        return if (selection == latest) copy(dragging = null)
            else copy(dragging = null, submitted = submitted + selection)
    }
}
