package com.choplab.desktop.next

import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.choplab.core.*
import com.choplab.desktop.DesktopProfile
import com.choplab.desktop.applyMacOsHostProperties
import com.choplab.desktop.prepareDesktopOnnxRuntime
import com.choplab.jvm.FileQuickStartStore
import com.choplab.jvm.OutputRecovery
import com.choplab.jvm.closeAfterAutosave
import com.choplab.jvm.ai.*
import com.choplab.jvm.separation.*
import com.choplab.ui.*
import com.choplab.ui.vocal.*
import com.choplab.ui.onboarding.QuickStartController
import com.choplab.ui.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.*
import java.awt.Desktop
import java.awt.Rectangle
import java.awt.Window as AwtWindow
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JOptionPane
import javax.swing.SwingUtilities

// Compose Desktop window bounds already use AWT logical units, including on Retina displays.
@Composable internal fun rememberNextWindowState(workArea: Rectangle) = rememberWindowState(
    position = WindowPosition(Alignment.Center),
    width = workArea.width.coerceAtMost(1440).dp,
    height = workArea.height.coerceAtMost(1024).dp,
)

/** Development Preview entry; the existing production/default launcher remains unchanged. */
fun main() {
    check(java.lang.Boolean.getBoolean("choplab.preview")) { "Linked editor requires the isolated Preview profile" }
    val directory = DesktopProfile.dataDirectory(preview = true).toPath().resolve("next-v10")
    val display = NextDisplaySettings(directory.resolve("ui/display.properties"))
    val title = if (Locale.getDefault().language == "ja") "おとひろい NEXT" else "Earth Song NEXT"
    applyMacOsHostProperties(title)
    val backend = startNextWithRecovery(directory) {
        prepareDesktopOnnxRuntime()
        if (java.lang.Boolean.getBoolean("choplab.silentSmoke"))
            NextBackend.create(directory, sinkFactory = { error("Audio disabled for isolated lifecycle verification") }, microphone = { null })
        else NextBackend.create(directory)
    } ?: run { display.close(); return }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val parent = AtomicReference<AwtWindow?>(null)
    val ports = DesktopEditorPorts(backend) { parent.get() }
    val presenter = ContinuousEditorPresenter(backend.studio, scope, ports)
    val inception = com.choplab.ui.inception.InceptionController(
        com.choplab.jvm.inception.FileInceptionStore(directory.resolve("inception-v1")), scope, backend.studio,
        com.choplab.core.ai.GoogleLyricSession(System::currentTimeMillis),
        { com.choplab.jvm.inception.GeminiInceptionProvider() },
        canApply = { presenter.state.value.permits(ContinuousCapability.LYRICS_EDIT) })
    fun editorAction(action: ContinuousEditorAction) {
        if (action == ContinuousEditorAction.StopAll) scope.launch { inception.stop() }
        presenter.onAction(action)
    }
    val guideStore = FileQuickStartStore(directory.resolve("ui"))
    val quickStart = QuickStartController(scope, autoShow = backend.studio.document.value.revision == 0L,
        guideStore::completed, guideStore::complete)
    // A device change or a stalled driver drops output to editing-only; bring it back while the window is open.
    val recovery = if (backend.windowsAudio == null) OutputRecovery(backend.engine, scope).apply { start() } else null
    val closedWithoutAutosave = AtomicBoolean(false)
    try {
        // Let Compose close the window, then release recording and document ownership before JVM exit.
        application(exitProcessOnExit = false) {
            val dialogs = remember { EditorDialogs() }
            var closing by remember { mutableStateOf(false) }
            val requestClose: () -> Unit = {
                if (!closing) {
                    closing = true
                    val editing = dialogs.protectsEdits || presenter.state.value.editingPanel
                    scope.launch {
                        val closed = try {
                            if (editing) {
                                // Cancel an owned file picker before opening a native confirmation. The
                                // song's autosave cannot include text still being edited in a panel.
                                presenter.prepareToClose()
                                if (!ports.confirmDiscardPanelEdits()) {
                                    presenter.cancelClose()
                                    closing = false
                                    return@launch
                                }
                            }
                            inception.stop()
                            val readiness = presenter.prepareForQuit()
                            if (readiness == ContinuousEditorPresenter.QuitReadiness.WRITING_FILE) {
                                ports.showOutputInProgress()
                                false
                            } else {
                                val recordingPending = readiness == ContinuousEditorPresenter.QuitReadiness.RECORDING_UNSAVED
                                closeAfterAutosave({ check(!recordingPending); backend.flushAutosave() },
                                    { ports.confirmCloseWithoutAutosave(recordingPending).also { if (it) closedWithoutAutosave.set(true) } }) {
                                    presenter.close(); exitApplication()
                                }
                            }
                        } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { false }
                        if (!closed) { presenter.cancelClose(); closing = false }
                    }
                }
            }
            val currentRequestClose by rememberUpdatedState(requestClose)
            DisposableEffect(Unit) {
                // Command-Q in the macOS application menu otherwise exits the JVM before the final autosave.
                val desktop = if (Desktop.isDesktopSupported()) {
                    Desktop.getDesktop().takeIf { it.isSupported(Desktop.Action.APP_QUIT_HANDLER) }
                } else {
                    null
                }
                desktop?.setQuitHandler { _, response ->
                    response.cancelQuit()
                    currentRequestClose()
                }
                onDispose { desktop?.setQuitHandler(null) }
            }
            val displayValue by display.preferences.collectAsState()
            val windowTitle = remember(displayValue.language) { if (Locale.getDefault().language == "ja") "おとひろい NEXT" else "Earth Song NEXT" }
            val initialWorkArea = remember { nextWorkArea() }
            Window(title = windowTitle,
                state = rememberNextWindowState(initialWorkArea),
                onCloseRequest = requestClose) {
                NextDisplayEnvironment {
                SideEffect { parent.set(window) }
                DisposableEffect(window) {
                    val dialogOwner = NextDialogOwners.register(window) { editorAction(ContinuousEditorAction.StopAll) }
                    onDispose { dialogOwner.close() }
                }
                var editorDialogOpen by remember { mutableStateOf(false) }
                DisposableEffect(window) {
                    // Java Sound reports no device changes: coming back to the window tries a lost output once more.
                    val focus = object : WindowAdapter() {
                        override fun windowGainedFocus(event: WindowEvent) { editorDialogOpen = false; recovery?.retry() }
                        override fun windowLostFocus(event: WindowEvent) {
                            // A background launch can have no focus event at all. Only an owned dialog
                            // suppresses the editor's commands; switching apps does not change readiness.
                            editorDialogOpen = window.ownedWindows.filterIsInstance<java.awt.Dialog>().any { it.isVisible }
                        }
                    }
                    window.addWindowFocusListener(focus)
                    onDispose { window.removeWindowFocusListener(focus) }
                }
                val state by presenter.state.collectAsState()
                val refresh by presenter.refreshKey.collectAsState()
                val lyricProposal by presenter.lyricProposal.collectAsState()
                val vocalPractice by presenter.vocalPractice.collectAsState()
                val vocalPitch by presenter.vocalPitch.collectAsState()
                val vocalCoach by presenter.vocalCoach.collectAsState()
                val beatStretch by presenter.beatStretch.collectAsState()
                val stepPatterns by presenter.stepPatterns.collectAsState()
                val vocalGuide by presenter.vocalGuide.collectAsState()
                val fourStems by presenter.fourStems.collectAsState()
                val onlineSource by presenter.onlineSource.collectAsState()
                val autoChop by presenter.autoChop.collectAsState()
                val sourceAnalysis by presenter.sourceAnalysis.collectAsState()
                val vocalTakes by presenter.vocalTakes.collectAsState()
                val vocalPunch by presenter.vocalPunch.collectAsState()
                val currentState by rememberUpdatedState(state)
                val guide by quickStart.state.collectAsState()
                val dialogOpen = editorDialogOpen || dialogs.open || guide.open || state.confirmingProjectSwitch || state.editingPanel
                val blocked = closing || dialogOpen
                val currentBlocked by rememberUpdatedState(blocked)
                // Read the controller too. A native command can arrive before recomposition.
                fun canEdit() = !currentBlocked && !dialogs.open && !quickStart.state.value.open &&
                    !presenter.state.value.confirmingProjectSwitch && !presenter.state.value.editingPanel &&
                    window.ownedWindows.filterIsInstance<java.awt.Dialog>().none { it.isVisible }
                val dropHelp = stringResource(Res.string.next_drop_help)
                val dropTitle = stringResource(Res.string.ce_load_audio)
                DisposableEffect(window, dropHelp, dropTitle) {
                    val drop = installNextFileDrop(window, { currentState }, backend.files, ::canEdit, {
                        if (canEdit()) presenter.onAction(it)
                    }, {
                        SwingUtilities.invokeLater { JOptionPane.showMessageDialog(window, dropHelp, dropTitle, JOptionPane.INFORMATION_MESSAGE) }
                    })
                    onDispose { drop.close() }
                }
                MenuBar {
                    NextDesktopMenus(state, closing, onAction = { action ->
                        // A text editor/dialog keeps its own shortcuts and pending edits.
                        if (action == ContinuousEditorAction.StopAll || canEdit()) editorAction(action)
                    }, dialogOpen = dialogOpen)
                    NextDisplayMenu(display, blocked)
                    NextMacAudioMenus(backend, state, blocked)
                    backend.windowsAudio?.let { audio ->
                        val route by audio.route.collectAsState()
                        var changing by remember { mutableStateOf(false) }
                        val menu = stringResource(Res.string.next_audio_menu)
                        val wasapi = stringResource(Res.string.next_audio_wasapi)
                        val javaSound = stringResource(Res.string.next_audio_java_sound)
                        val retry = stringResource(Res.string.next_audio_retry)
                        val refusal = stringResource(Res.string.next_audio_refused)
                        val allowed = !blocked && !changing && !state.recordingVoice && !state.startingVoiceRecording && !state.recordingSource &&
                            !state.startingSourceRecording && !state.recordingSystemAudio && !state.recordingHits && !state.liveChopping && !state.vocalPreview
                        fun choose(next: NextAudioRoute) {
                            if (!allowed || !canEdit()) return
                            changing = true
                            scope.launch {
                                try {
                                    if (!backend.chooseAudioRoute(next)) SwingUtilities.invokeLater {
                                        JOptionPane.showMessageDialog(window, refusal, menu, JOptionPane.INFORMATION_MESSAGE)
                                    }
                                } finally { changing = false }
                            }
                        }
                        Menu(menu) {
                            CheckboxItem(wasapi, checked = route == NextAudioRoute.WASAPI, enabled = allowed, onCheckedChange = { choose(NextAudioRoute.WASAPI) })
                            CheckboxItem(javaSound, checked = route == NextAudioRoute.JAVA_SOUND, enabled = allowed, onCheckedChange = { choose(NextAudioRoute.JAVA_SOUND) })
                            Separator()
                            Item(retry, enabled = allowed, onClick = { choose(route) })
                        }
                    }
                }
                dialogs.Host {
                    ContinuousEditor(state,
                        ::editorAction, presenter::readout, refresh, diagnostics = presenter::diagnostics, mixerReadout = presenter::readMixer,
                        lyricProposal = lyricProposal, stepPatterns = stepPatterns, vocalGuide = vocalGuide, fourStems = fourStems, inception = inception,
                        autoChop = autoChop, onlineSource = onlineSource, sourceAnalysis = sourceAnalysis, vocalTakes = vocalTakes, vocalPunch = vocalPunch, vocalPractice = vocalPractice, vocalPitch = vocalPitch, vocalCoach = vocalCoach, beatStretch = beatStretch, quickStart = quickStart)
                }
                }
            }
        }
    } finally {
        closeNextSession(
            { runBlocking { inception.close() } }, quickStart::close, ports::close,
            { recovery?.stop() }, { runBlocking { backend.shutdown(flush = !closedWithoutAutosave.get()) } },
            { scope.cancel() }, display::close,
        )
    }
    if (java.lang.Boolean.getBoolean("choplab.silentSmoke")) {
        check(backend.engine.status.value.phase == com.choplab.jvm.DriverPhase.CLOSED)
        System.getProperty("choplab.cleanupToken")?.let { token ->
            require(token.matches(Regex("[0-9a-f]{32}")))
            java.nio.file.Files.createFile(java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "next-cleanup-$token.ok"))
        }
    }
    kotlin.system.exitProcess(0)
}

/** Try every release, preserving the first error and any later failures for the caller. */
internal fun closeNextSession(vararg releases: () -> Unit) {
    var problem: Throwable? = null
    for (release in releases) {
        try { release() } catch (failure: Throwable) {
            val first = problem
            if (first == null) problem = failure else if (first !== failure) first.addSuppressed(failure)
        }
    }
    problem?.let { throw it }
}
