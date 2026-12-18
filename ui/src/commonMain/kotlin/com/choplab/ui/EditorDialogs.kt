package com.choplab.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private val LocalEditorDialogs = staticCompositionLocalOf<EditorDialogs?> { null }

/**
 * A Compose dialog may share the editor's native window. A native focus listener cannot
 * see it. Track each mounted dialog, including nested discard prompts, in its own window.
 */
@Stable
class EditorDialogs {
    private var visible by mutableIntStateOf(0)
    private var editors by mutableIntStateOf(0)
    val open: Boolean get() = visible > 0
    val protectsEdits: Boolean get() = editors > 0

    @Composable
    fun Host(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalEditorDialogs provides this, content = content)
    }

    @Composable
    internal fun register(protectsEdits: Boolean) {
        DisposableEffect(this, protectsEdits) {
            visible++
            if (protectsEdits) editors++
            onDispose {
                visible--
                if (protectsEdits) editors--
            }
        }
    }
}

@Composable
internal fun CEDialog(
    onDismissRequest: () -> Unit,
    protectsEdits: Boolean = false,
    content: @Composable () -> Unit,
) {
    LocalEditorDialogs.current?.register(protectsEdits)
    Dialog(onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false), content = content)
}

@Composable
internal fun CEAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    containerColor: Color = AlertDialogDefaults.containerColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    protectsEdits: Boolean = false,
) {
    LocalEditorDialogs.current?.register(protectsEdits)
    AlertDialog(
        onDismissRequest = onDismissRequest, confirmButton = confirmButton, modifier = modifier,
        dismissButton = dismissButton, title = title, text = text, containerColor = containerColor,
        titleContentColor = titleContentColor, textContentColor = textContentColor,
    )
}
