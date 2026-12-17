@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.choplab.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
internal actual fun EditorValueSlider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier, enabled: Boolean,
    valueRange: ClosedFloatingPointRange<Float>, interactionSource: MutableInteractionSource,
    onValueChangeFinished: () -> Unit, colors: SliderColors, thumb: @Composable () -> Unit,
) {
    Slider(value, onValueChange, modifier, enabled = enabled, valueRange = valueRange,
        interactionSource = interactionSource, onValueChangeFinished = onValueChangeFinished,
        colors = colors, thumb = { thumb() })
}

@Composable
internal actual fun EditorRangeSlider(
    value: ClosedFloatingPointRange<Float>, onValueChange: (ClosedFloatingPointRange<Float>) -> Unit,
    modifier: Modifier, enabled: Boolean, onValueChangeFinished: () -> Unit, colors: SliderColors,
    startInteractionSource: MutableInteractionSource, endInteractionSource: MutableInteractionSource,
    startThumb: @Composable () -> Unit, endThumb: @Composable () -> Unit,
) {
    RangeSlider(value, onValueChange, modifier, enabled = enabled, onValueChangeFinished = onValueChangeFinished,
        colors = colors, startInteractionSource = startInteractionSource, endInteractionSource = endInteractionSource,
        startThumb = { startThumb() }, endThumb = { endThumb() })
}
