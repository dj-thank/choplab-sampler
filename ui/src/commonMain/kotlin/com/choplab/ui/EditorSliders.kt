package com.choplab.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.SliderColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Only the custom thumb API differs between AndroidX and Compose Multiplatform.
 * Gesture previews, semantics and the single document edit on release stay shared.
 */
@Composable
internal expect fun EditorValueSlider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier, enabled: Boolean,
    valueRange: ClosedFloatingPointRange<Float>, interactionSource: MutableInteractionSource,
    onValueChangeFinished: () -> Unit, colors: SliderColors, thumb: @Composable () -> Unit,
)

@Composable
internal expect fun EditorRangeSlider(
    value: ClosedFloatingPointRange<Float>, onValueChange: (ClosedFloatingPointRange<Float>) -> Unit,
    modifier: Modifier, enabled: Boolean, onValueChangeFinished: () -> Unit, colors: SliderColors,
    startInteractionSource: MutableInteractionSource, endInteractionSource: MutableInteractionSource,
    startThumb: @Composable () -> Unit, endThumb: @Composable () -> Unit,
)
