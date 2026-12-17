@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.choplab.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

// Keep a stable state object while dragging. The shared editor owns previews and
// commits one document edit on release, including on a second thumb or after Undo.
@Composable
internal fun EditorValueSlider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier, enabled: Boolean,
    valueRange: ClosedFloatingPointRange<Float>, interactionSource: MutableInteractionSource,
    onValueChangeFinished: () -> Unit, colors: SliderColors, thumb: @Composable () -> Unit,
) {
    val state = remember(valueRange) { SliderState(value, 0, valueRange) }
    state.value = value
    Slider(state, onValueChange, modifier, enabled = enabled, interactionSource = interactionSource,
        onValueChangeFinished = onValueChangeFinished, colors = colors, thumb = { thumb() })
}

@Composable
internal fun EditorRangeSlider(
    value: ClosedFloatingPointRange<Float>, onValueChange: (ClosedFloatingPointRange<Float>) -> Unit,
    modifier: Modifier, enabled: Boolean, onValueChangeFinished: () -> Unit, colors: SliderColors,
    startInteractionSource: MutableInteractionSource, endInteractionSource: MutableInteractionSource,
    startThumb: @Composable () -> Unit, endThumb: @Composable () -> Unit,
) {
    val state = remember { RangeSliderState(value.start, value.endInclusive) }
    // Each setter clamps against the opposite thumb. Expand before shrinking when
    // a slice selection or Undo jumps to a non-overlapping interval.
    if (value.start > state.endValue) {
        state.endValue = value.endInclusive
        state.startValue = value.start
    } else {
        state.startValue = value.start
        state.endValue = value.endInclusive
    }
    RangeSlider(state, onValueChange, modifier, enabled = enabled, onValueChangeFinished = onValueChangeFinished,
        colors = colors, startThumbInteractionSource = startInteractionSource, endThumbInteractionSource = endInteractionSource,
        startThumb = { startThumb() }, endThumb = { endThumb() })
}
