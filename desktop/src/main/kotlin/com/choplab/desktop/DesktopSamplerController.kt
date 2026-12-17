package com.choplab.desktop

import com.choplab.desktop.audio.DesktopWavDecoder
import com.choplab.desktop.source.DesktopAudioDecoder
import com.choplab.sampler.model.attachLibrarySource
import com.choplab.desktop.audio.DesktopMicrophoneRecorder
import com.choplab.desktop.audio.DesktopSystemAudioRecorder
import com.choplab.desktop.audio.DesktopAudioRecorder
import com.choplab.desktop.audio.DesktopLoopSessionStartupException
import com.choplab.desktop.audio.DesktopSamplerAudioEngine
import com.choplab.desktop.audio.DesktopTransport
import com.choplab.desktop.audio.DesktopScratchPlayer
import com.choplab.desktop.audio.ScratchVoicePlayer
import com.choplab.sampler.separation.DrumSeparationService
import com.choplab.sampler.separation.SeparatorModelStore
import com.choplab.desktop.separation.defaultSeparatorModelsDir
import com.choplab.desktop.separation.defaultSeparatorModelStore
import com.choplab.desktop.persistence.DesktopBeatFiles
import com.choplab.desktop.persistence.DesktopProjectFiles
import com.choplab.sampler.persistence.AtomicProjectStore
import com.choplab.sampler.audio.AudioResourceLimits
import com.choplab.sampler.audio.BuiltInDrumKits
import com.choplab.sampler.audio.WavFileWriter
import com.choplab.sampler.audio.SCRATCH_GESTURE_IDLE_TIMEOUT_MS
import com.choplab.sampler.audio.normalizeScratchSpeed
import com.choplab.sampler.model.configuredLoopPadIndex
import com.choplab.sampler.model.DrumSeparationPhase
import com.choplab.sampler.model.DrumSeparationState
import com.choplab.sampler.model.loopLayerChangeBlockedReason
import com.choplab.sampler.model.withLoopLayer
import com.choplab.sampler.model.loopCompanionPadIndicesForLoopStart
import com.choplab.sampler.model.PadModel
import com.choplab.sampler.model.PadPressAction
import com.choplab.sampler.model.PerformancePadPressAction
import com.choplab.sampler.model.PadSurfaceMode
import com.choplab.sampler.model.PadTrimBoundary
import com.choplab.sampler.model.PadTrimSnapshot
import com.choplab.sampler.model.DrumKitApplyDecision
import com.choplab.sampler.model.HistoryRequestDenial
import com.choplab.sampler.model.RecordingKind
import com.choplab.sampler.model.RecordingPhase
import com.choplab.sampler.model.RecordingSession
import com.choplab.sampler.model.RepeatGrid
import com.choplab.sampler.model.SamplerUiState
import com.choplab.sampler.model.SamplerConfig
import com.choplab.sampler.model.assignLiveChopToPad
import com.choplab.sampler.model.chokeLoopSessionTransition
import com.choplab.sampler.model.clearEveryPattern
import com.choplab.sampler.model.clearPadSteps
import com.choplab.sampler.model.replacePadSteps
import com.choplab.sampler.model.resolvePadPressAction
import com.choplab.sampler.model.resolvePerformancePadPressAction
import com.choplab.sampler.model.restorePadTrimSnapshot
import com.choplab.sampler.model.selectPlayableBank
import com.choplab.sampler.model.selectPlayablePad
import com.choplab.sampler.model.selectPlayablePadPage
import com.choplab.sampler.model.setPadTrimBoundary
import com.choplab.sampler.model.sliceRanges
import com.choplab.sampler.model.stopAllPlaybackState
import com.choplab.sampler.model.beginRecordingSession
import com.choplab.sampler.model.endRecordingSession
import com.choplab.sampler.model.failRecordingSession
import com.choplab.sampler.model.nextVocalPadIndex
import com.choplab.sampler.model.observeRecordingSession
import com.choplab.sampler.model.isActive
import com.choplab.sampler.model.editingRequestAllowedDuringRecording
import com.choplab.sampler.model.historyRequestDenial
import com.choplab.sampler.model.drumKitApplyDecision
import com.choplab.sampler.model.prepareDefaultMelodyChopDestination
import com.choplab.sampler.model.patternSequenceForExport
import com.choplab.sampler.model.patternSequenceForPlayback
import com.choplab.sampler.model.removePadFromEveryPattern
import com.choplab.sampler.model.withInitialDrumKitPattern
import com.choplab.sampler.model.togglePadStep
import com.choplab.sampler.model.audibleStepKeys
import com.choplab.sampler.model.stepKey
import com.choplab.sampler.model.vocalCompanionPadIndicesForLoopStart
import com.choplab.sampler.model.PadContentKind
import com.choplab.sampler.model.PadPlayMode
import com.choplab.sampler.model.PcmAudio
import com.choplab.sampler.model.sourceScratchRange
import com.choplab.sampler.model.PendingSourceCommand
import com.choplab.sampler.model.ProjectOperationEpoch
import com.choplab.sampler.model.ProjectLaunchTarget
import com.choplab.sampler.model.ProductionCommand
import com.choplab.sampler.model.ProductionEffect
import com.choplab.sampler.model.ProductionHistoryPlan
import com.choplab.sampler.model.ProductionMutation
import com.choplab.sampler.model.ProductionSession
import com.choplab.sampler.model.ScratchReturnTarget
import com.choplab.sampler.model.inferProjectLaunchTarget
import com.choplab.sampler.model.ensurePlayablePadSelected as ensurePlayablePadSelectedState
import com.choplab.sampler.model.scratchReturnTargetIsValid
import com.choplab.sampler.ui.SamplerDeckController
import com.choplab.sampler.ui.PadTriggerOwnership
import com.choplab.sampler.ui.DocumentAction
import com.choplab.sampler.ui.documentCompletionMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * JVM shell for the shared deck. Audio/filesystem/permission work stays here;
 * all state shapes and editing operations come from the shared module.
 */
class DesktopSamplerController(
    private val player: DesktopSamplerAudioEngine,
    private val microphone: DesktopAudioRecorder = DesktopMicrophoneRecorder(),
    private val systemAudio: DesktopAudioRecorder = DesktopSystemAudioRecorder(),
    private val autosaveStore: AtomicProjectStore? = defaultAutosaveStore(),
    private val autosaveDelayMillis: Long = 900L,
    private val recoverAutosaveOnStart: Boolean = true,
    private val preserveAutosaveUntilInitialProjectReplacement: Boolean = false,
    private val recordingDirectory: () -> File = { File(DesktopProfile.dataDirectory(), "recording-recovery") },
) : SamplerDeckController, AutoCloseable {
    private val mutableState = MutableStateFlow(
        SamplerUiState(
            isLoading = autosaveStore != null && recoverAutosaveOnStart,
            statusMessage = if (autosaveStore != null && recoverAutosaveOnStart) {
                "前回の制作を確認しています"
            } else {
                "音声を読み込むか録音してください"
            },
        ),
    )
    private val productionSession = ProductionSession(maxHistoryEntries = 40)
    private val projectOperations = ProjectOperationEpoch()
    private val recoveryOperations = ProjectOperationEpoch()
    private val statusOperations = ProjectOperationEpoch()
    private val sourceLoadOperations = ProjectOperationEpoch()
    internal var transportWorkerStarter: (Thread) -> Unit = Thread::start
    internal var recoveredHydrationAdmission: () -> Unit = {}
    internal var sourcePitchWorkerAdmission: () -> Unit = {}
    internal var sourcePitchResumeAfterPlayAdmission: () -> Unit = {}
    internal var sourcePitchFailureAdmission: () -> Unit = {}
    private val playbackTransitionLock = ReentrantLock()
    private val transport = DesktopTransport(
        startWorker = { worker -> transportWorkerStarter(worker) },
        onStep = ::onTransportStep,
    )
    internal var scratch: ScratchVoicePlayer = DesktopScratchPlayer()
    private val playbackMonitor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "ChopLab-Windows-Playback-Monitor").apply { isDaemon = true }
    }.also { executor ->
        executor.scheduleAtFixedRate(::observePlaybackPosition, 33L, 33L, TimeUnit.MILLISECONDS)
    }
    private val persistenceExecutor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "ChopLab-Windows-Autosave").apply { isDaemon = true }
    }
    private val ioExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "ChopLab-Windows-Project-IO").apply { isDaemon = true }
    }
    private val autosaveLifecycleLock = Any()
    private var autosaveWork: AutosaveWork? = null
    private var startupRecoveryFuture: Future<*>? = null
    private var startupRecoveryOutcome = if (autosaveStore != null && recoverAutosaveOnStart) {
        StartupRecoveryOutcome.PENDING
    } else {
        StartupRecoveryOutcome.NOT_REQUESTED
    }
    private var startupRecoveryFailureRevision: Long? = null
    private var startupRecoveryDurableRevision: Long? = null
    @Volatile private var closed = false
    private val recordingStartEpoch = AtomicLong()
    private val recordingOpening = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile private var pendingRecording: File? = null
    @Volatile private var pendingRecordingReady = false
    private val acceptedRecordingFiles = java.util.concurrent.ConcurrentHashMap<File, PcmAudio>()
    @Volatile private var currentRecordingFile: File? = null
    private val sourcePlaybackLoadLock = ReentrantLock()
    @Volatile private var closePlayerAfterSourceLoad = false
    private var sourcePlayerClosed = false
    private val sourcePlaybackStateLock = Any()
    private var sourcePlaybackAvailability: SourcePlaybackAvailability = SourcePlaybackAvailability.Unavailable
    private val sourcePitchResumeLock = Any()
    private var pendingSourcePitchResumeFrame: Int? = null
    @Volatile private var scratchIdleFuture: ScheduledFuture<*>? = null
    @Volatile private var scratchReturnTarget: ScratchReturnTarget = ScratchReturnTarget.None
    @Volatile private var scratchPausedLoopOwner: Int? = null
    private val projectLaunchRevision = AtomicLong(0L)
    val state: StateFlow<SamplerUiState> = mutableState.asStateFlow()

    init {
        ioExecutor.execute { refreshPendingRecordings() }
        if (autosaveStore != null && recoverAutosaveOnStart) {
            startupRecoveryFuture = recoverAutosave()
        } else {
            mutableState.value = freshProductionState()
        }
    }

    fun loadWav(file: File) = loadAudioFile(file, preserveProduction = false, title = null)

    fun addLibrarySource(file: File, title: String) {
        if (rejectEditRequest()) return
        loadAudioFile(file, preserveProduction = true, title = title)
    }

    /** REPLACE SOURCE entries (CHOP coach, CAPTURE import): new song drops old chops and beats. */
    fun replaceLibrarySource(file: File, title: String) {
        if (rejectEditRequest()) return
        loadAudioFile(file, preserveProduction = false, title = title)
    }

    private var drumSeparationService: DrumSeparationService? = null
    private var drumSeparationWorkDir: File? = null
    internal var separatorModelStoreFactory: () -> SeparatorModelStore = ::defaultSeparatorModelStore

    private fun separationService(): DrumSeparationService = synchronized(this) {
        drumSeparationService ?: DrumSeparationService(
            defaultSeparatorModelsDir(),
            DesktopAudioDecoder::decode,
            modelProvider = separatorModelStoreFactory().let { store -> { progress, cancelled -> store.ensure(progress, cancelled) } },
        ).also { drumSeparationService = it }
    }

    /** CAPTURE "separate drums": renders the current source and extracts its drum stem. */
    fun separateDrumsFromCurrentSource() {
        val audio = mutableState.value.currentAudio ?: return setStatus("先に素材を入れてください")
        if (mutableState.value.drumSeparation?.phase == DrumSeparationPhase.RUNNING) return
        if (rejectEditRequest()) return
        val service = separationService()
        drumSeparationWorkDir?.deleteRecursively()
        val work = Files.createTempDirectory("choplab-separation").toFile()
        drumSeparationWorkDir = work
        val input = work.resolve("source.wav")
        val renderFailure = runCatching {
            WavFileWriter(input, audio.sampleRate, audio.channelCount).use { it.writePcm16(audio.samples) }
        }.exceptionOrNull()
        if (renderFailure != null) {
            work.deleteRecursively()
            return setStatus("分離の下準備に失敗しました: ${renderFailure.message ?: renderFailure.javaClass.simpleName}")
        }
        val stemName = audio.name.substringBeforeLast('.').take(60)
            .replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "source" } + "-drums.wav"
        val output = work.resolve(stemName)
        mutableState.update {
            it.copy(drumSeparation = DrumSeparationState(DrumSeparationPhase.RUNNING, 0f, "ドラムを分離しています…"))
        }
        val accepted = service.separate(
            DrumSeparationService.Request(
                sourceFile = input,
                outputFile = output,
                onModelProgress = { progress ->
                    mutableState.update { it.copy(drumSeparation = DrumSeparationState(DrumSeparationPhase.RUNNING,
                        progress, "分離モデルを取得しています（初回 約166MB）…")) }
                },
                onProgress = { progress ->
                    mutableState.update {
                        it.copy(drumSeparation = DrumSeparationState(
                            DrumSeparationPhase.RUNNING, progress, "ドラムを分離しています…",
                        ))
                    }
                },
                onDone = { file ->
                    mutableState.update {
                        it.copy(
                            drumSeparation = DrumSeparationState(
                                DrumSeparationPhase.DONE, 1f, "ドラム分離が完了しました", file.absolutePath,
                            ),
                            statusMessage = "ドラム分離が完了しました。ライブラリへ追加します",
                        )
                    }
                },
                onError = { message ->
                    mutableState.update {
                        it.copy(
                            drumSeparation = DrumSeparationState(DrumSeparationPhase.FAILED, 0f, message),
                            statusMessage = "ドラム分離に失敗しました: $message",
                        )
                    }
                },
                onCancelled = {
                    mutableState.update {
                        it.copy(
                            drumSeparation = DrumSeparationState(DrumSeparationPhase.CANCELLED, 0f, "中止しました"),
                            statusMessage = "ドラム分離を中止しました",
                        )
                    }
                },
            ),
        )
        if (!accepted) {
            work.deleteRecursively()
            setStatus("分離を実行中です")
        }
    }

    fun cancelDrumSeparation() {
        drumSeparationService?.cancel()
    }

    /**
     * Hands the finished stem file to the shell for library import. The shell
     * must call [discardDrumSeparationWork] after importing.
     */
    fun consumeDrumSeparationResult(): File? {
        val result = mutableState.value.drumSeparation
        if (result?.phase != DrumSeparationPhase.DONE) return null
        mutableState.update { it.copy(drumSeparation = null) }
        return result.resultPath?.let(::File)?.takeIf { it.isFile }
    }

    /**
     * Clears the separation banner. Temp audio is retained for the pending
     * library import and removed on the next job or on close.
     */
    fun discardDrumSeparationWork() {
        mutableState.update { it.copy(drumSeparation = null) }
    }

    private fun loadAudioFile(file: File, preserveProduction: Boolean, title: String?) {
        statusOperations.invalidate()
        val operation = projectOperations.begin()
        stopCompetingPlayback()
        mutableState.update { it.copy(isLoading = true, statusMessage = "${file.name}を解析しています") }
        ioExecutor.execute {
            runCatching { DesktopAudioDecoder.decode(file).let { audio -> if (title == null) audio else audio.copy(name=title.take(240)) } }
                .onSuccess { audio ->
                    projectOperations.completeIfCurrent(operation) {
                        recoveryOperations.invalidate()
                        val playbackFailure = loadSourcePcm(audio)
                        val previous = mutableState.value
                        val next = (if (preserveProduction) attachLibrarySource(previous,audio) else BuiltInDrumKits.installStarterKit(
                            SamplerUiState(currentAudio=audio,rangeEndFrame=audio.frameCount)
                        )).copy(
                            statusMessage=playbackFailure?.let(::sourcePlaybackFailureMessage) ?: "${audio.name}を読み込みました。チョップで音を切ってください",
                            projectLaunchTarget=ProjectLaunchTarget.CHOP,
                            projectLaunchRevision=nextProjectLaunchRevision(),
                        )
                        mutableState.value = if(preserveProduction) productionSession.applyEdit(previous,next).state else productionSession.replaceProject(next).state
                        scheduleAutosave()
                    }
                }
                .onFailure { error ->
                    projectOperations.completeIfCurrent(operation) {
                        mutableState.update { it.copy(isLoading = false, statusMessage = "WAV読込失敗: ${error.message ?: error.javaClass.simpleName}") }
                    }
                }
        }
    }

    fun toggleMicrophoneRecording() = toggleRecording(RecordingKind.SOURCE_MICROPHONE)
    fun toggleSystemAudioRecording() = toggleRecording(RecordingKind.SOURCE_SYSTEM_AUDIO)
    fun toggleVocalRecording() = toggleRecording(RecordingKind.VOCAL_OVERDUB)
    fun exportBeat() = setStatus("保存先を選択してください")
    fun exportBeat(outputFile: File) {
        val operation = statusOperations.begin()
        val snapshot = mutableState.value
        val exportSequence = snapshot.patternSequenceForExport().map { steps ->
            steps.audibleStepKeys(snapshot.pads)
        }
        mutableState.update { it.copy(isLoading = true, statusMessage = "4小節WAVを書き出しています") }
        ioExecutor.execute {
            try {
                DesktopBeatFiles.export(
                    target = outputFile,
                    pads = snapshot.pads,
                    patternSequence = exportSequence,
                    bpm = snapshot.bpm,
                    swing = snapshot.swing,
                )
                statusOperations.completeIfCurrent(operation) {
                    mutableState.update {
                        it.copy(
                            isLoading = false,
                            statusMessage = documentCompletionMessage(
                                action = DocumentAction.EXPORT_WAV,
                                destinationName = outputFile.name,
                                detail = "4小節",
                            ),
                        )
                    }
                }
            } catch (error: Exception) {
                statusOperations.completeIfCurrent(operation) {
                    mutableState.update { it.copy(isLoading = false, statusMessage = "WAV書き出し失敗: ${error.message ?: error.javaClass.simpleName}") }
                }
            }
        }
    }
    fun openProject(file: File) {
        statusOperations.invalidate()
        val operation = projectOperations.begin()
        stopCompetingPlayback()
        mutableState.update { it.copy(isLoading = true, statusMessage = "${file.name}を開いています") }
        ioExecutor.execute {
            runCatching { DesktopProjectFiles.load(file) }
                .onSuccess { restored ->
                    projectOperations.completeIfCurrent(operation) {
                        recoveryOperations.invalidate()
                        val transition = productionSession.replaceProject(restored)
                        applyHistoryState(
                            restored = transition.state,
                            message = "${file.name}を開きました",
                            launchTarget = inferProjectLaunchTarget(
                                restored,
                                starterOnly = BuiltInDrumKits.hasUntouchedStarterDrums(restored),
                            ),
                        )
                        scheduleAutosave()
                    }
                }
                .onFailure { error ->
                    projectOperations.completeIfCurrent(operation) {
                        mutableState.update { it.copy(isLoading = false, statusMessage = "制作読込失敗: ${error.message ?: error.javaClass.simpleName}") }
                    }
                }
        }
    }

    fun saveProject(file: File) {
        val operation = statusOperations.begin()
        val snapshot = mutableState.value
        mutableState.update { it.copy(isLoading = true, statusMessage = "制作を保存しています") }
        ioExecutor.execute {
            runCatching { DesktopProjectFiles.save(file, snapshot) }
                .onSuccess { written ->
                    statusOperations.completeIfCurrent(operation) {
                        mutableState.update {
                            it.copy(
                                isLoading = false,
                                statusMessage = documentCompletionMessage(
                                    action = DocumentAction.SAVE_PROJECT,
                                    destinationName = written.name,
                                ),
                            )
                        }
                    }
                }
                .onFailure { error ->
                    statusOperations.completeIfCurrent(operation) {
                        mutableState.update { it.copy(isLoading = false, statusMessage = "制作保存失敗: ${error.message ?: error.javaClass.simpleName}") }
                    }
                }
        }
    }

    private fun toggleRecording(kind: RecordingKind) {
        if (mutableState.value.isLoading) return setStatus("現在の処理が終わってから録音してください")
        val active = mutableState.value.recordingSession as? RecordingSession.Active
        if (active != null) {
            if (active.kind == kind) stopRecording(kind) else setStatus("別の録音を停止してから操作してください")
            return
        }
        if (recordingOpening.get()) return setStatus("マイクの準備の終了を待っています")
        if (pendingRecordingReady) { retryPendingRecording(); return }
        val before = mutableState.value
        val prepared = beginRecordingSession(before, kind)
        if (!prepared.recordingSession.isActive) {
            setStatus("録音を開始できません")
            return
        }
        val vocalLoopPadIndex = if (kind == RecordingKind.VOCAL_OVERDUB) {
            before.loopingPadIndex
                ?.takeIf { index -> before.pads.getOrNull(index)?.isAssigned == true }
                ?: before.pads.firstOrNull { pad -> pad.isAssigned && pad.playMode == PadPlayMode.LOOP }?.globalIndex
                ?: return setStatus("先にビートPADを選び「ビートをループ」を開始してください")
        } else {
            null
        }
        if (vocalLoopPadIndex == null) stopAllSounds()
        val output = File(
            recordingDirectory(),
            "pending-recording-${kind.name.lowercase()}-${Instant.now().toEpochMilli()}.wav",
        )
        if (!recordingOpening.compareAndSet(false, true)) return
        val epoch = recordingStartEpoch.incrementAndGet()
        currentRecordingFile = output
        mutableState.value = prepared
        Thread({
            try {
                if (closed || epoch != recordingStartEpoch.get()) return@Thread
                recorderFor(kind).start(output).onSuccess {
                    if (closed || epoch != recordingStartEpoch.get()) {
                        recorderFor(kind).stop()
                        if (!closed) runCatching { output.delete() }
                        return@onSuccess
                    }
                    val loopPad = vocalLoopPadIndex?.let { index -> mutableState.value.pads[index] }
                    val loopPlaybackFailure = if (loopPad != null) {
                        stopAllSounds()
                        runCatching {
                            triggerPlayerPad(loopPad, forceLoop = true)
                            before.pads.loopCompanionPadIndicesForLoopStart(loopPad.globalIndex, includeVocals = false)
                                .forEach { triggerPlayerPad(before.pads[it], forceLoop = true) }
                        }.exceptionOrNull()
                    } else {
                        null
                    }
                    if (loopPlaybackFailure != null) {
                        stopRecordingAfterPlaybackFailure(kind, output, loopPlaybackFailure)
                        return@onSuccess
                    }
                    mutableState.update {
                        com.choplab.sampler.model.confirmRecordingSessionStarted(it, kind).copy(
                            loopingPadIndex = loopPad?.globalIndex ?: it.loopingPadIndex,
                            loopPlayheadFrame = loopPad?.startFrame ?: it.loopPlayheadFrame,
                            statusMessage = if (loopPad != null) {
                                "声を録音中 — ヘッドホン推奨 / もう一度押すとテイクを保存"
                            } else {
                                "録音中です。停止ボタンで素材にします"
                            },
                        )
                    }
                }.onFailure { error ->
                    if (!closed && epoch == recordingStartEpoch.get()) mutableState.update {
                        failRecordingSession(it, kind).copy(statusMessage = "録音開始失敗: ${error.message ?: error.javaClass.simpleName}")
                    }
                }
            } finally {
                try {
                    if (epoch != recordingStartEpoch.get()) {
                        currentRecordingFile = null
                        if (!closed) refreshPendingRecordings()
                    }
                } finally { recordingOpening.set(false) }
            }
        }, "ChopLab-recording-open").apply { isDaemon = true; start() }
    }

    private fun stopRecordingAfterPlaybackFailure(kind: RecordingKind, output: File, error: Throwable) {
        // A later layer may fail after the core started. Recorder cleanup must still run
        // if an output device also rejects the stop request.
        val cleanupFailure = runCatching { player.stopAll() }.exceptionOrNull()
        cleanupFailure?.let(error::addSuppressed)
        val message = "ビートを開始できないため声の録音を停止しました。出力デバイスを確認してください: " +
            (error.message ?: error.javaClass.simpleName)
        mutableState.update { state ->
            state.copy(
                recordingSession = (state.recordingSession as? RecordingSession.Active)
                    ?.copy(phase = RecordingPhase.STOPPING)
                    ?: state.recordingSession,
                loopingPadIndex = null,
                loopPlayheadFrame = -1,
                statusMessage = message,
            )
        }
        ioExecutor.execute {
            val ownedFile = runCatching { recorderFor(kind).stop().getOrThrow() }.getOrNull() ?: output
            if (ownedFile.isFile) pendingRecording = ownedFile
            currentRecordingFile = null
            refreshPendingRecordings()
            mutableState.update {
                endRecordingSession(it, kind).copy(
                    loopingPadIndex = null,
                    loopPlayheadFrame = -1,
                    statusMessage = message,
                )
            }
        }
    }

    private fun stopRecording(kind: RecordingKind, recoveryFile: File? = null) {
        var cancelledOpening = false
        if (recoveryFile == null) {
            while (true) {
                val before = mutableState.value
                val active = before.recordingSession as? RecordingSession.Active ?: return
                if (active.kind != kind || active.phase == RecordingPhase.STOPPING) return
                if (!mutableState.compareAndSet(before, before.copy(recordingSession = active.copy(phase = RecordingPhase.STOPPING)))) continue
                if (active.phase == RecordingPhase.STARTING) {
                    cancelledOpening = true
                    recordingStartEpoch.incrementAndGet()
                    recorderFor(kind).cancelOpening()
                }
                break
            }
        }
        statusOperations.invalidate()
        val operation = projectOperations.begin()
        ioExecutor.execute {
            val stopped = if (recoveryFile != null) Result.success(recoveryFile) else recorderFor(kind).stop()
            val ownedFile = stopped.getOrNull() ?: recorderFor(kind).retainedFile ?: currentRecordingFile
            if (cancelledOpening) {
                runCatching { ownedFile?.delete() }
                projectOperations.completeIfCurrent(operation) {
                    mutableState.update { endRecordingSession(it, kind).copy(statusMessage = "録音の準備を取り消しました") }
                }
                return@execute
            }
            var accepted = false
            stopped
                .mapCatching { file -> file to DesktopWavDecoder.decode(file) }
                .onSuccess { (_, audio) ->
                    projectOperations.completeIfCurrent(operation) {
                        recoveryOperations.invalidate()
                        val current = mutableState.value
                        val next = if (kind == RecordingKind.VOCAL_OVERDUB) {
                            val target = current.pads.nextVocalPadIndex()
                            if (target == null) {
                                current.copy(statusMessage = "VOICE BANKが満杯です", recordingSession = RecordingSession.Idle)
                            } else {
                                current.copy(
                                    pads = current.pads.toMutableList().also { pads ->
                                        pads[target] = pads[target].copy(audio = audio, startFrame = 0, endFrame = audio.frameCount, contentKind = PadContentKind.VOCAL)
                                    },
                                    selectedBank = 3,
                                    selectedPad = target,
                                    statusMessage = "VOICE PAD ${target + 1}に録音しました",
                                    recordingSession = RecordingSession.Idle,
                                )
                            }
                        } else {
                            current.copy(
                                currentAudio = audio,
                                rangeStartFrame = 0,
                                rangeEndFrame = audio.frameCount,
                                sourcePlayheadFrame = 0,
                                projectLaunchTarget = ProjectLaunchTarget.CHOP,
                                projectLaunchRevision = nextProjectLaunchRevision(),
                                statusMessage = if (kind == RecordingKind.SOURCE_SYSTEM_AUDIO) {
                                    "端末音声録音を読み込みました。チョップで音を切ってください"
                                } else {
                                    "マイク録音を読み込みました。チョップで音を切ってください"
                                },
                                recordingSession = RecordingSession.Idle,
                            )
                        }
                        val transition = productionSession.applyEdit(current, next)
                        mutableState.value = transition.state
                        accepted = containsRecording(next, audio)
                        if (accepted && ownedFile != null && autosaveStore != null) acceptedRecordingFiles[ownedFile] = audio
                        recorderFor(kind).completionMessage?.let { reason ->
                            setStatus("$reason。停止前の録音を取り込みました")
                        }
                        val playbackFailure = if (kind == RecordingKind.VOCAL_OVERDUB) {
                            runCatching { player.loadPcm(audio) }.exceptionOrNull()
                        } else {
                            loadSourcePcm(audio)
                        }
                        playbackFailure?.let { error ->
                            setStatus("録音は読込済みですが再生機器を開けません: ${error.message ?: error.javaClass.simpleName}")
                        }
                        scheduleAutosave()
                    }
                }
                .onFailure { error ->
                    projectOperations.completeIfCurrent(operation) {
                        mutableState.update {
                            endRecordingSession(it, kind).copy(
                                statusMessage = "録音停止または読込失敗: ${error.message ?: error.javaClass.simpleName}" +
                                    if (ownedFile?.isFile == true) "。録音は保全しています。再度録音ボタンで読込を再試行できます" else "",
                            )
                        }
                    }
                }
            if (accepted) {
                if (autosaveStore == null) runCatching { ownedFile?.delete() }
                if (pendingRecording == ownedFile) pendingRecording = null
            }
            else if (ownedFile?.isFile == true) pendingRecording = ownedFile
            currentRecordingFile = null
            refreshPendingRecordings()
        }
    }

    /** Cached by the I/O owner; menus never enumerate private recordings on the UI thread. */
    val pendingRecordingAvailable: Boolean get() = pendingRecordingReady
    private fun refreshPendingRecordings() {
        pendingRecording = pendingRecording?.takeIf { it.isFile } ?: recordingDirectory().listFiles()
            ?.filter { it.isFile && it.name.startsWith("pending-recording-") && it != currentRecordingFile && !acceptedRecordingFiles.containsKey(it) }
            ?.minByOrNull { it.name }
        pendingRecordingReady = pendingRecording != null
    }

    fun retryPendingRecording() {
        if (closed || recordingOpening.get() || mutableState.value.recordingSession.isActive || mutableState.value.isLoading) return
        mutableState.update { it.copy(recordingSession = RecordingSession.Active(RecordingKind.SOURCE_MICROPHONE, RecordingPhase.STOPPING)) }
        ioExecutor.execute {
            refreshPendingRecordings()
            val file = pendingRecording
            if (file == null) mutableState.update { endRecordingSession(it, RecordingKind.SOURCE_MICROPHONE) }
            else if (acceptedRecordingFiles[file]?.let { containsRecording(mutableState.value, it) } == true) {
                scheduleAutosave()
                val work = synchronized(autosaveLifecycleLock) { autosaveWork }
                awaitAutosave(work)
                mutableState.update { endRecordingSession(it, RecordingKind.SOURCE_MICROPHONE).copy(statusMessage =
                    if (work?.savedSuccessfully == true && !pendingRecordingReady) "録音を保存しました" else it.statusMessage) }
            } else stopRecording(RecordingKind.SOURCE_MICROPHONE, recoveryFile = file)
        }
    }

    fun discardPendingRecording() {
        if (closed || recordingOpening.get() || mutableState.value.recordingSession.isActive) return
        mutableState.update { it.copy(recordingSession = RecordingSession.Active(RecordingKind.SOURCE_MICROPHONE, RecordingPhase.STOPPING)) }
        ioExecutor.execute {
            refreshPendingRecordings()
            val file = pendingRecording
            val deleted = file == null || file.delete()
            if (deleted) { if (file != null) acceptedRecordingFiles.remove(file); pendingRecording = null; refreshPendingRecordings() }
            mutableState.update { endRecordingSession(it, RecordingKind.SOURCE_MICROPHONE).copy(statusMessage =
                if (deleted) "保全した録音を破棄しました" else "録音を破棄できませんでした。ファイルは残しています") }
        }
    }

    fun setStatus(message: String) = mutableState.update { it.copy(statusMessage = message) }

    override fun resetProject() {
        statusOperations.invalidate()
        projectOperations.invalidate()
        recoveryOperations.invalidate()
        invalidateSourceLoadOperations()
        stopCompetingPlayback()
        synchronized(sourcePlaybackStateLock) {
            sourcePlaybackAvailability = SourcePlaybackAvailability.Unavailable
        }
        mutableState.value = productionSession.replaceProject(freshProductionState()).state
        scheduleAutosave()
    }

    override fun stopAllSounds() {
        clearPendingSourcePitchResume()
        scratchReturnTarget = ScratchReturnTarget.None
        scratchPausedLoopOwner = null
        scratchIdleFuture?.cancel(false)
        scratchIdleFuture = null
        transport.stop()
        scratch.stop()
        player.stopAll()
        mutableState.update {
            stopAllPlaybackState(it).copy(
                sourcePlaying = false,
                pendingSourceCommand = PendingSourceCommand.NONE,
            )
        }
    }

    override fun stopActiveRecording() {
        val active = mutableState.value.recordingSession as? RecordingSession.Active
        if (active == null) setStatus("録音は停止しています") else {
            stopRecording(active.kind)
        }
    }
    override fun dispatch(command: ProductionCommand) {
        val before = mutableState.value
        val plan = productionSession.planCommand(before, command)
        if (plan.mutation == ProductionMutation.NONE && plan.effects.isEmpty()) {
            productionSession.cancel(plan)
            return
        }

        val stopFailure = plan.effects
            .filterIsInstance<ProductionEffect.StopPad>()
            .firstNotNullOfOrNull { effect ->
                runCatching { player.stopPad(effect.index) }.exceptionOrNull()
            }
        if (stopFailure != null) {
            productionSession.cancel(plan)
            setStatus("PADを停止できないため編集を適用しませんでした: ${stopFailure.message ?: "不明なエラー"}")
            return
        }

        val transition = productionSession.commit(plan)
        mutableState.value = transition.state
        transition.effects.forEach { effect ->
            when (effect) {
                is ProductionEffect.StopPad -> Unit
                is ProductionEffect.RefreshPad -> Unit // Java Sound reads the PAD on its next trigger.
                ProductionEffect.RefreshPattern -> Unit // The desktop step callback reads current state.
            }
        }
        if (transition.persistenceRequired) {
            scheduleAutosave()
        }
    }
    override fun stopSourceForWorkspaceChange() = stopAllSounds()
    override fun ensurePlayablePadSelected() = mutableState.update(::ensurePlayablePadSelectedState)
    override fun prepareDefaultChopDestination() = commitEdit { prepareDefaultMelodyChopDestination(it) }
    override fun restartSourcePlayback() = playSourceFrom(0)

    override fun selectBank(index: Int) = mutableState.update { it.copy(selectedBank = index.coerceIn(0, 3), selectedPad = index.coerceIn(0, 3) * 32) }
    override fun selectPadPage(index: Int) = mutableState.update { it.copy(selectedPad = it.selectedBank * 32 + index.coerceIn(0, 1) * 16) }
    override fun selectPad(index: Int) = mutableState.update { state ->
        val safe = index.coerceIn(0, state.pads.lastIndex)
        state.copy(selectedPad = safe, selectedBank = safe / 32)
    }
    override fun selectPlayableBank(index: Int) = mutableState.update { selectPlayableBank(it, index) }
    override fun selectPlayablePadPage(index: Int) = mutableState.update { selectPlayablePadPage(it, index) }
    override fun selectPlayablePad(index: Int) = mutableState.update { selectPlayablePad(it, index) }

    override fun capturePad(index: Int) {
        capturePadWithOwnership(index)
    }

    override fun capturePadWithOwnership(index: Int): Long {
        val state = mutableState.value
        val pad = state.pads.getOrNull(index) ?: return PadTriggerOwnership.NONE
        if (state.isLoading) {
            setStatus("現在の処理が終わってから編集してください")
            return PadTriggerOwnership.NONE
        }
        // CHOP pointer-down can precede a long press. Only a playing source may
        // overwrite a Chop; stopped assigned PADs must reach the existing audition path.
        return when (
            resolvePadPressAction(
                sourcePlaying = state.sourcePlaying,
                padAssigned = pad.isAssigned,
                surfaceMode = PadSurfaceMode.CAPTURE,
                pendingSourceCommand = state.pendingSourceCommand,
                recordingSession = state.recordingSession,
            )
        ) {
            PadPressAction.CAPTURE_CHOP -> {
                val start = player.sourceFramePosition().coerceIn(0, (state.rangeEndFrame - 1).coerceAtLeast(0))
                commitEdit { assignLiveChopToPad(it, index, start).state }
                PadTriggerOwnership.NONE
            }
            PadPressAction.PLAY_ASSIGNED -> {
                try {
                    triggerPadAndReturnOwnership(index) ?: PadTriggerOwnership.NONE
                } catch (failure: Exception) {
                    setStatus(
                        "PAD ${index + 1}を再生できませんでした: " +
                            (failure.message ?: failure.javaClass.simpleName),
                    )
                    PadTriggerOwnership.NONE
                }
            }
            PadPressAction.SELECT_ONLY -> {
                selectPad(index)
                PadTriggerOwnership.NONE
            }
            PadPressAction.BLOCKED_DURING_RECORDING -> {
                setStatus("録音をSTOPしてから編集してください")
                PadTriggerOwnership.NONE
            }
            PadPressAction.BLOCKED_DURING_SOURCE_TRANSITION -> {
                setStatus(
                    if (state.pendingSourceCommand == PendingSourceCommand.START) {
                        "元曲の再生準備中です。音が鳴ってからPADを叩いてください"
                    } else {
                        "元曲の停止処理中です。停止してからPADを叩いてください"
                    },
                )
                PadTriggerOwnership.NONE
            }
        }
    }

    override fun triggerPad(index: Int) {
        triggerPadAndReturnOwnership(index)
    }

    override fun triggerPadWithOwnership(index: Int): Long =
        triggerPadAndReturnOwnership(index) ?: PadTriggerOwnership.NONE

    private fun triggerPadAndReturnOwnership(index: Int): Long? {
        val state = mutableState.value
        val pad = state.pads.getOrNull(index)
        if (pad?.isAssigned == true) {
            when (
                resolvePerformancePadPressAction(
                    pad = pad,
                    recordArmed = state.recordArmed,
                    transportPlaying = state.transportPlaying,
                )
            ) {
                PerformancePadPressAction.TOGGLE_LOOP -> {
                    selectPad(index)
                    toggleBeatLoop(index)
                    return null
                }
                PerformancePadPressAction.TRIGGER_ONLY,
                PerformancePadPressAction.TRIGGER_AND_RECORD_STEP,
                -> Unit
            }
            if (!stopChokedLoopSessionBeforeTrigger(index)) return null
            val ownership = triggerPlayerPad(pad)
            val beforeRecord = mutableState.value
            if (beforeRecord.recordArmed && beforeRecord.transportPlaying && beforeRecord.currentStep >= 0) {
                commitEdit { it.copy(activeSteps = it.activeSteps + stepKey(index, it.currentStep)) }
            }
            mutableState.update { it.copy(selectedPad = index, statusMessage = "PAD ${index + 1}を再生中です") }
            return ownership
        } else {
            selectPad(index)
            return null
        }
    }

    override fun releasePad(index: Int) {
        player.releasePad(index)
    }

    override fun releasePadIfOwned(index: Int, ownership: Long) {
        if (ownership != 0L && ownership != PadTriggerOwnership.NONE) {
            player.releasePadIfOwned(index, ownership)
        }
    }

    private fun triggerPlayerPad(pad: PadModel, forceLoop: Boolean = false): Long =
        player.triggerPad(pad, forceLoop)

    private fun stopChokedLoopSessionBeforeTrigger(index: Int): Boolean {
        val transition = mutableState.value.chokeLoopSessionTransition(index)
        if (!transition.stopsLoopSession) return true
        val stopFailure = runCatching {
            transition.padIndicesToStop.forEach(player::stopPad)
        }.exceptionOrNull()
        if (stopFailure != null) {
            setStatus(
                "CHOKEでビートループを停止できないためPADを再生しませんでした: " +
                    (stopFailure.message ?: stopFailure.javaClass.simpleName),
            )
            return false
        }
        mutableState.value = transition.state
        return true
    }

    override fun previewPad(index: Int) {
        val pad = mutableState.value.pads.getOrNull(index)
        if (pad?.isAssigned != true) return
        stopCompetingPlayback()
        try {
            // TRIM preview is a bounded audition, never a performance LOOP/GATE action.
            triggerPlayerPad(pad.copy(playMode = PadPlayMode.ONE_SHOT))
            mutableState.update { it.copy(selectedPad = index, statusMessage = "PAD ${index + 1}を試聴中です") }
        } catch (failure: Exception) {
            setStatus(
                "PAD ${index + 1}を試聴できませんでした: " +
                    (failure.message ?: failure.javaClass.simpleName),
            )
        }
    }
    override fun rechopSourceFrom(frame: Int): Boolean {
        val before = mutableState.value
        com.choplab.sampler.model.playbackStartBlockedReason(before)?.let { setStatus(it); return false }
        val audio = before.currentAudio ?: return false
        if (audio.frameCount < 2) return false
        if (!tryPlaySourceFrom(frame.coerceIn(0, audio.frameCount - 1))) return false
        commitEdit { state ->
            com.choplab.sampler.model.prepareDefaultMelodyChopDestination(state.copy(
                rangeStartFrame = 0, rangeEndFrame = audio.frameCount, activeSliceIndex = null,
            ))
        }
        return true
    }

    override fun playSourceFrom(frame: Int) { tryPlaySourceFrom(frame) }

    private fun tryPlaySourceFrom(frame: Int): Boolean = synchronized(sourcePitchResumeLock) {
        val state = mutableState.value
        val audio = state.currentAudio ?: return@synchronized false
        if (!sourcePlaybackIsReady()) return@synchronized false
        com.choplab.sampler.model.playbackStartBlockedReason(state)?.let { setStatus(it); return@synchronized false }
        val safe = frame.coerceIn(0, audio.frameCount - 1)
        stopCompetingPlayback()
        val playbackFailure = runCatching { player.playFrom(safe) }.exceptionOrNull()
        if (playbackFailure != null) {
            publishSourcePlaybackFailure(playbackFailure)
            return@synchronized false
        }
        mutableState.update { it.copy(sourcePlayheadFrame = safe, sourcePlaying = true, statusMessage = "元曲を再生中です") }
        true
    }
    override fun seekSourcePlayback(frame: Int) = synchronized(sourcePitchResumeLock) {
        if (mutableState.value.currentAudio != null && !sourcePlaybackIsReady()) return@synchronized
        val safe = frame.coerceIn(0, mutableState.value.rangeEndFrame)
        val playbackFailure = runCatching { player.seekSource(safe) }.exceptionOrNull()
        if (playbackFailure != null) {
            publishSourcePlaybackFailure(playbackFailure)
            return@synchronized
        }
        mutableState.update { it.copy(sourcePlayheadFrame = safe) }
    }
    override fun toggleSourcePlayback() = toggleSource(!mutableState.value.sourcePlaying)
    override fun toggleChopPlayback() = toggleSource(!mutableState.value.sourcePlaying)

    override fun beginScratch() {
        val state = mutableState.value
        val index = state.selectedPad.takeIf { state.pads.getOrNull(it)?.isAssigned == true }
            ?: state.loopingPadIndex
            ?: state.pads.firstOrNull(PadModel::isAssigned)?.globalIndex
        val pad = index?.let(state.pads::get)
        if (pad?.isAssigned != true) return setStatus("スクラッチするビートPADを選んでください")
        // Layered scratch: the beat keeps flowing underneath. Only a previous scratch
        // voice is replaced, plus the loop voice of the scratched pad itself so the
        // same region does not double while the dial moves.
        scratchIdleFuture?.cancel(false)
        scratchIdleFuture = null
        scratch.stop()
        val loopsOwner = state.loopingPadIndex == index
        if (loopsOwner) runCatching { player.stopPad(index) }
        scratchPausedLoopOwner = index.takeIf { loopsOwner }
        scratchReturnTarget = ScratchReturnTarget.None
        runCatching {
            scratch.start(
                audio = requireNotNull(pad.audio),
                startFrame = pad.startFrame,
                endFrame = pad.endFrame,
                initialFrame = state.loopPlayheadFrame.takeIf { it in pad.startFrame until pad.endFrame } ?: pad.startFrame,
                pitchSemitones = pad.pitchSemitones,
                tone = pad.tone,
                gain = pad.gain,
                reverse = pad.reverse,
            )
        }.onSuccess {
            mutableState.update {
                it.copy(
                    scratchingPadIndex = index,
                    scratchPlayheadFrame = pad.startFrame,
                    sourceScratchActive = false,
                    scratchSpeed = 0f,
                    scratchReturnAvailable = false,
                    statusMessage = "ビートに重ねてスクラッチ中",
                )
            }
        }.onFailure { error ->
            restartScratchPausedLoopOwner()
            setStatus("スクラッチ開始失敗: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    override fun beginSourceScratch() {
        val state = mutableState.value
        val audio = state.currentAudio
        val range = state.sourceScratchRange()
        if (audio == null || range == null) return setStatus("先に元曲の波形でスクラッチ範囲を選んでください")
        // Layered scratch: loops and the pattern keep flowing. Only the source song
        // voice itself is paused so the scratched range does not double underneath.
        scratchIdleFuture?.cancel(false)
        scratchIdleFuture = null
        scratch.stop()
        val sourceWasPlaying = state.sourcePlaying
        if (sourceWasPlaying) toggleSource(false)
        scratchPausedLoopOwner = null
        scratchReturnTarget = ScratchReturnTarget.None
        runCatching {
            scratch.start(audio, range.startFrame, range.endFrame, range.startFrame, state.masterPitchSemitones)
        }.onSuccess {
            mutableState.update {
                it.copy(
                    scratchingPadIndex = null,
                    scratchPlayheadFrame = range.startFrame,
                    sourceScratchActive = true,
                    scratchSpeed = 0f,
                    scratchReturnAvailable = false,
                    statusMessage = if (sourceWasPlaying) "元曲を止めてスクラッチ中。離したら再生ボタンで再開できます"
                    else "ビートに重ねて元曲をスクラッチ中",
                )
            }
        }.onFailure { error ->
            setStatus("元曲スクラッチ開始失敗: ${error.message ?: error.javaClass.simpleName}")
        }
    }
    override fun updateScratchSpeed(speed: Float) {
        val normalized = normalizeScratchSpeed(speed)
        scratch.updateSpeed(normalized)
        mutableState.update { current ->
            if (current.scratchingPadIndex != null || current.sourceScratchActive) {
                current.copy(scratchSpeed = normalized)
            } else {
                current
            }
        }
        scratchIdleFuture?.cancel(false)
        scratchIdleFuture = playbackMonitor.schedule(
            {
                scratch.updateSpeed(0f)
                mutableState.update { current ->
                    if (current.scratchingPadIndex != null || current.sourceScratchActive) {
                        current.copy(scratchSpeed = 0f)
                    } else {
                        current
                    }
                }
            },
            SCRATCH_GESTURE_IDLE_TIMEOUT_MS,
            TimeUnit.MILLISECONDS,
        )
    }
    override fun endScratch() {
        val active = mutableState.value.let { it.scratchingPadIndex != null || it.sourceScratchActive }
        if (!active) {
            scratchReturnTarget = ScratchReturnTarget.None
            scratchPausedLoopOwner = null
            scratchIdleFuture?.cancel(false)
            scratchIdleFuture = null
            return
        }
        scratchIdleFuture?.cancel(false)
        scratchIdleFuture = null
        scratch.stop()
        mutableState.update {
            it.copy(
                scratchingPadIndex = null,
                scratchPlayheadFrame = -1,
                sourceScratchActive = false,
                scratchSpeed = 0f,
                scratchReturnAvailable = false,
                statusMessage = "スクラッチを停止しました",
            )
        }
        val target = scratchReturnTarget
        scratchReturnTarget = ScratchReturnTarget.None
        restartScratchPausedLoopOwner()
        resumeAfterScratch(target)
    }

    /** Restarts only the loop voice paused for a layered pad scratch, if it still owns the loop. */
    private fun restartScratchPausedLoopOwner() {
        val owner = scratchPausedLoopOwner
        scratchPausedLoopOwner = null
        if (owner == null) return
        val current = mutableState.value
        if (current.loopingPadIndex != owner) return
        val pad = current.pads.getOrNull(owner)
        if (pad?.isAssigned != true) return
        runCatching { triggerPlayerPad(pad, forceLoop = true) }
    }

    private fun toggleSource(shouldPlay: Boolean) = synchronized(sourcePitchResumeLock) {
        val state = mutableState.value
        if (state.currentAudio == null) return@synchronized
        if (shouldPlay) {
            if (!sourcePlaybackIsReady()) return@synchronized
            stopCompetingPlayback()
            val playbackFailure = runCatching { player.playFrom(state.sourcePlayheadFrame) }.exceptionOrNull()
            if (playbackFailure != null) {
                publishSourcePlaybackFailure(playbackFailure)
                return@synchronized
            }
            mutableState.update { it.copy(sourcePlaying = true, statusMessage = "元曲を再生中です") }
        } else {
            val frame = player.sourceFramePosition().coerceIn(0, state.rangeEndFrame)
            player.stop()
            mutableState.update { it.copy(sourcePlaying = false, sourcePlayheadFrame = frame, statusMessage = "元曲を停止しました") }
        }
    }

    override fun setMasterPitch(value: Float) {
        val pitch = value.coerceIn(-24f, 24f)
        val request = synchronized(sourcePitchResumeLock) {
            val before = mutableState.value
            commitEdit("master-pitch") { it.copy(masterPitchSemitones = pitch) }
            val audio = mutableState.value.currentAudio ?: return@synchronized null
            if (mutableState.value.masterPitchSemitones != pitch) return@synchronized null
            // Snapshot playback, carry resume ownership, and publish Pending as one boundary.
            // A previous render cannot publish playback between this decision and the stop.
            val wasPlaying = before.sourcePlaying
            val resumeFrame = if (wasPlaying) {
                player.sourceFramePosition().coerceIn(0, before.rangeEndFrame)
            } else {
                pendingSourcePitchResumeFrame ?: before.sourcePlayheadFrame
            }
            if (wasPlaying) {
                pendingSourcePitchResumeFrame = resumeFrame
                runCatching { player.stop() }
                mutableState.update {
                    it.copy(sourcePlaying = false, sourcePlayheadFrame = resumeFrame)
                }
            }
            val operation = sourceLoadOperations.begin()
            val applyingMessage = masterPitchApplyingMessage(pitch)
            val previousAvailability = synchronized(sourcePlaybackStateLock) {
                sourcePlaybackAvailability.also {
                    sourcePlaybackAvailability = SourcePlaybackAvailability.Pending(applyingMessage)
                }
            }
            mutableState.update { it.copy(statusMessage = applyingMessage) }
            SourcePitchRenderRequest(
                audio = audio,
                pitch = pitch,
                operation = operation,
                applyingMessage = applyingMessage,
                previousAvailability = previousAvailability,
            )
        } ?: return
        val submitted = runCatching {
            ioExecutor.execute {
                sourcePitchWorkerAdmission()
                if (!sourceLoadOperations.isCurrent(request.operation) || controllerIsClosed()) return@execute
                val result = loadSourcePcmIfCurrent(request.audio, request.pitch, request.operation)
                if (!result.applied) return@execute
                val failure = result.failure
                if (failure != null) {
                    sourcePitchFailureAdmission()
                    synchronized(sourcePitchResumeLock) {
                        if (
                            sourceLoadOperations.isCurrent(request.operation) &&
                            !controllerIsClosed()
                        ) {
                            pendingSourcePitchResumeFrame = null
                            runCatching { player.stop() }
                            publishSourcePlaybackFailure(failure)
                        }
                    }
                    return@execute
                }
                synchronized(sourcePitchResumeLock) {
                    val pendingResumeFrame = pendingSourcePitchResumeFrame
                    val resumeResult = pendingResumeFrame?.let { frame ->
                        runCatching { player.playFrom(frame) }
                    }
                    if (resumeResult?.isSuccess == true) {
                        sourcePitchResumeAfterPlayAdmission()
                    }
                    if (
                        !sourceLoadOperations.isCurrent(request.operation) ||
                        controllerIsClosed() ||
                        pendingSourcePitchResumeFrame != pendingResumeFrame
                    ) {
                        if (resumeResult?.isSuccess == true) runCatching { player.stop() }
                        return@synchronized
                    }
                    pendingSourcePitchResumeFrame = null
                    val resumeFailure = resumeResult?.exceptionOrNull()
                    if (resumeFailure != null) {
                        runCatching { player.stop() }
                        publishSourcePlaybackFailure(resumeFailure)
                        return@synchronized
                    }
                    val resumed = resumeResult?.isSuccess == true
                    mutableState.update { current ->
                        current.copy(
                            sourcePlaying = if (pendingResumeFrame != null) {
                                resumed
                            } else {
                                current.sourcePlaying
                            },
                            statusMessage = if (current.statusMessage == request.applyingMessage) {
                                masterPitchAppliedMessage(request.pitch)
                            } else {
                                current.statusMessage
                            },
                        )
                    }
                }
            }
        }
        if (submitted.isFailure) {
            invalidateSourceLoadOperations()
            synchronized(sourcePlaybackStateLock) {
                val pending = sourcePlaybackAvailability as? SourcePlaybackAvailability.Pending
                if (pending?.restoreStatus == request.applyingMessage) {
                    sourcePlaybackAvailability = request.previousAvailability
                }
            }
            mutableState.update {
                it.copy(
                    sourcePlaying = false,
                    statusMessage = "曲キーを適用できません: " +
                        (submitted.exceptionOrNull()?.message ?: "I/O worker unavailable"),
                )
            }
        }
    }
    override fun setSelectedPadPitch(value: Float) = updateSelected("pad-pitch") { it.copy(pitchSemitones = value.coerceIn(-24f, 24f)) }
    override fun setSelectedPadTone(value: Float) = updateSelected("pad-tone") { it.copy(tone = value.coerceIn(0f, 1f)) }
    override fun setSelectedPadGain(value: Float) = updateSelected("pad-gain") { it.copy(gain = value.coerceIn(0f, 1.5f)) }
    override fun setSelectedPadStartFrame(frame: Int) = updateSelected("pad-trim-start") { pad ->
        setPadTrimBoundary(pad, PadTrimBoundary.START, frame)
    }
    override fun setSelectedPadEndFrame(frame: Int) = updateSelected("pad-trim-end") { pad ->
        setPadTrimBoundary(pad, PadTrimBoundary.END, frame)
    }
    override fun restoreSelectedPadTrim(snapshot: PadTrimSnapshot) = updateSelected { pad ->
        restorePadTrimSnapshot(pad, snapshot)
    }
    override fun toggleSelectedPadReverse() = updateSelected { it.copy(reverse = !it.reverse) }
    override fun setSelectedPadChokeGroup(group: Int) = updateSelected { it.copy(chokeGroup = group.coerceIn(0, 4)) }
    override fun clearSelectedPad() {
        val selected = mutableState.value.selectedPad
        player.stopPad(selected)
        commitEdit { state ->
            state.removePadFromEveryPattern(selected).copy(
                pads = state.pads.toMutableList().also { it[selected] = PadModel(selected) },
                loopingPadIndex = state.loopingPadIndex?.takeUnless { it == selected },
                loopPlayheadFrame = if (state.loopingPadIndex == selected) -1 else state.loopPlayheadFrame,
                statusMessage = "選択PADを消去しました",
            )
        }
    }

    override fun toggleStep(step: Int) = commitEdit { state ->
        val pad = state.pads[state.selectedPad]
        state.copy(activeSteps = state.activeSteps.togglePadStep(pad, step))
    }
    override fun rollPadBoundary(index: Int, boundary: com.choplab.sampler.model.PadTrimBoundary, deltaFrames: Int) {
        val before = mutableState.value.pads.getOrNull(index) ?: return
        if (!before.isAssigned) return
        updateSelected(mergeKey = "pad-$index-trim-${boundary.name}", padIndex = index) {
            com.choplab.sampler.model.trimPadBoundary(it, boundary, deltaFrames)
        }
    }

    override fun setPadLoopLayer(index: Int, enabled: Boolean, withPattern: Boolean): Boolean {
        val before = mutableState.value
        before.loopLayerChangeBlockedReason(index, enabled)?.let { setStatus(it); return false }
        if (enabled && before.loopingPadIndex == null) return startPadLoopInternal(index, withPattern, preserveLayers = true)
        val after = before.withLoopLayer(index, enabled)
        if (after == before) return !withPattern || before.transportPlaying ||
            startTransport("重ねた音でビートを再生中です", "ビート再生開始失敗")
        val candidate = after.pads[index]
        val plan = productionSession.planEdit(before, after)
        val admitted = try {
            if (before.loopingPadIndex != null) {
                if (enabled) {
                    check(player.triggerPad(candidate, forceLoop = true) > 0L) { "ループを開始できませんでした" }
                } else player.stopPad(index)
            }
            true
        } catch (failure: Exception) {
            productionSession.cancel(plan)
            setStatus("ループの重ね方を変更できませんでした: ${failure.message ?: failure.javaClass.simpleName}")
            return false
        }
        if (!admitted) {
            productionSession.cancel(plan)
            setStatus("ループの操作を受け付けられませんでした。現在の音を維持します")
            return false
        }
        val transition = productionSession.commit(plan)
        mutableState.value = transition.state
        if (transition.persistenceRequired) scheduleAutosave()
        return !withPattern || mutableState.value.transportPlaying ||
            startTransport("重ねた音でビートを再生中です", "ビート再生開始失敗")
    }

    override fun startPadLoop(index: Int, withPattern: Boolean): Boolean =
        startPadLoopInternal(index, withPattern, preserveLayers = false)

    private fun startPadLoopInternal(index: Int, withPattern: Boolean, preserveLayers: Boolean): Boolean {
        val before = mutableState.value
        com.choplab.sampler.model.playbackStartBlockedReason(before)?.let { setStatus(it); return false }
        val pad = before.pads.getOrNull(index)
        if (pad?.isAssigned != true || pad.contentKind == PadContentKind.VOCAL) return false
        if (before.loopingPadIndex != index) toggleBeatLoop(index, preserveLayers)
        if (mutableState.value.loopingPadIndex != index) return false
        if ((withPattern || before.transportPlaying) && !mutableState.value.transportPlaying) {
            return startTransport("ループを軸にビートを再生中です", "ビート再生開始失敗")
        }
        return true
    }

    override fun toggleBeatLoopControl() {
        val state = mutableState.value
        toggleBeatLoop(state.loopingPadIndex ?: state.selectedPad)
    }

    private fun toggleBeatLoop(index: Int, preserveLayers: Boolean = false) {
        val state = mutableState.value
        val pad = state.pads.getOrNull(index)
        if (pad?.isAssigned != true) return setStatus("先に音の入ったPADを選んでください")
        if (state.loopingPadIndex == index) {
            player.stopPad(index)
            state.pads
                .loopCompanionPadIndicesForLoopStart(index)
                .forEach(player::stopPad)
            mutableState.update { it.copy(loopingPadIndex = null, loopPlayheadFrame = -1, statusMessage = "ビートループを停止しました") }
            return
        }
        if (rejectEditRequest()) return

        val pads = state.pads.map { candidate ->
            when {
                candidate.globalIndex == index -> candidate.copy(playMode = PadPlayMode.LOOP)
                candidate.playMode == PadPlayMode.LOOP && pad.playMode != PadPlayMode.LOOP && !preserveLayers -> candidate.copy(playMode = PadPlayMode.ONE_SHOT)
                else -> candidate
            }
        }
        val loopPad = pads[index]
        val companionPads = pads
            .loopCompanionPadIndicesForLoopStart(index)
            .map(pads::get)
        val target = state.copy(
            pads = pads,
            transportPlaying = false,
            currentStep = -1,
            sourcePlaying = false,
            pendingSourceCommand = PendingSourceCommand.NONE,
            loopingPadIndex = index,
            loopPlayheadFrame = if (loopPad.reverse) loopPad.endFrame - 1 else loopPad.startFrame,
            scratchingPadIndex = null,
            scratchPlayheadFrame = -1,
            sourceScratchActive = false,
            scratchSpeed = 0f,
            scratchReturnAvailable = false,
            statusMessage = "PAD ${index + 1}の音声全体をループ中です",
        )
        val plan = productionSession.planEdit(state, target)
        val preparedSession = try {
            player.prepareExclusiveLoopSession(loopPad, companionPads)
        } catch (failure: DesktopLoopSessionStartupException) {
            productionSession.cancel(plan)
            setStatus("ビートループを開始できませんでした: ${failure.message}")
            return
        } catch (failure: Throwable) {
            productionSession.cancel(plan)
            throw failure
        }
        val startedSession = try {
            preparedSession.startCandidates()
        } catch (failure: DesktopLoopSessionStartupException) {
            productionSession.cancel(plan)
            setStatus("ビートループを開始できませんでした: ${failure.message}")
            return
        } catch (failure: Throwable) {
            productionSession.cancel(plan)
            throw failure
        }
        playbackTransitionLock.withLock {
            try {
                startedSession.retirePriorPlayback()
            } catch (failure: Throwable) {
                productionSession.cancel(plan)
                try {
                    startedSession.abandonCandidates()
                } catch (cleanupFailure: Throwable) {
                    failure.addSuppressed(cleanupFailure)
                }
                throw failure
            }

            scratchReturnTarget = ScratchReturnTarget.None
            scratchPausedLoopOwner = null
            scratchIdleFuture?.cancel(false)
            scratchIdleFuture = null
            transport.requestStop()
            scratch.stop()
            val transition = productionSession.commit(plan)
            mutableState.value = transition.state
            if (transition.persistenceRequired) scheduleAutosave()
        }
        transport.awaitStopped()
    }
    override fun toggleTransport() {
        val state = mutableState.value
        if (state.transportPlaying) {
            stopAllSounds()
        } else {
            if (rejectEditRequest()) return
            if (state.loopingPadIndex == null) stopCompetingPlayback()
            startTransport(
                statusMessage = "ビートを再生中です",
                failurePrefix = "ビート再生開始失敗",
            )
        }
    }
    override fun toggleRecordArm() = mutableState.update { it.copy(recordArmed = !it.recordArmed) }
    override fun undoEdit() = applyHistoryOperation(HistoryOperation.UNDO)
    override fun redoEdit() = applyHistoryOperation(HistoryOperation.REDO)

    override fun applyBuiltInDrumKit(kitId: String, replaceExisting: Boolean) {
        com.choplab.sampler.model.projectEditBlockedReason(mutableState.value)?.let {
            setStatus(it)
            return
        }
        val bankIndex = SamplerConfig.DRUM_BANK_INDEX
        if (
            drumKitApplyDecision(mutableState.value.pads) == DrumKitApplyDecision.CONFIRM_REPLACE &&
            !replaceExisting
        ) {
            setStatus("BANK B ドラムには音があります。確認操作なしでは上書きしません")
            return
        }
        val replacement = runCatching { BuiltInDrumKits.createBankPads(kitId, bankIndex) }
            .getOrElse {
                setStatus("ドラムキットを読み込めませんでした")
                return
            }
        val bankStart = bankIndex * SamplerConfig.PADS_PER_BANK
        val bankEnd = bankStart + SamplerConfig.DRUM_KIT_PAD_COUNT
        val current = mutableState.value
        if (current.loopingPadIndex != null) {
            val stopFailure = runCatching {
                if (current.loopingPadIndex in bankStart until bankEnd) {
                    stopAllSounds()
                } else {
                    current.pads.filter { it.globalIndex in bankStart until bankEnd && it.isAssigned && it.playMode == PadPlayMode.LOOP }
                        .forEach { player.stopPad(it.globalIndex) }
                }
            }.exceptionOrNull()
            if (stopFailure != null) {
                setStatus("音色変更を中止しました。全体を再生し直してから試してください")
                return
            }
        }
        commitEdit { state ->
            val pads = state.pads.toMutableList()
            replacement.forEach { pads[it.globalIndex] = it }
            state.withInitialDrumKitPattern(
                BuiltInDrumKits.starterPattern(kitId, bankIndex),
            ).copy(
                pads = pads,
                selectedBank = bankIndex,
                selectedPad = bankStart,
                selectedDrumKitId = kitId,
                loopingPadIndex = state.loopingPadIndex?.takeUnless { it in bankStart until bankEnd },
                loopPlayheadFrame = if (state.loopingPadIndex in bankStart until bankEnd) -1 else state.loopPlayheadFrame,
                statusMessage = "${BuiltInDrumKits.catalog.first { it.id == kitId }.name} を BANK B ドラムにセット",
            )
        }
    }

    override fun setBpm(value: Float) {
        commitEdit("bpm") { it.copy(bpm = value.coerceIn(40f, 240f)) }
        transport.updateTempo(mutableState.value.bpm, mutableState.value.swing)
    }
    override fun setSwing(value: Float) {
        commitEdit("swing") { it.copy(swing = value.coerceIn(50f, 75f)) }
        transport.updateTempo(mutableState.value.bpm, mutableState.value.swing)
    }

    private fun updateSelected(mergeKey: String? = null, padIndex: Int = mutableState.value.selectedPad, transform: (PadModel) -> PadModel) {
        val before = mutableState.value
        if (before.isLoading) return setStatus("現在の処理が終わってから編集してください")
        if (rejectEditWhileRecording()) return
        val selected = padIndex
        val currentPad = before.pads.getOrNull(selected) ?: return
        val candidate = transform(currentPad)
        if (candidate == currentPad) return

        if (before.loopingPadIndex != null && currentPad.playMode == PadPlayMode.LOOP && candidate.isAssigned) {
            val failure = try {
                player.triggerPad(candidate, forceLoop = true)
                null
            } catch (recoverable: Exception) {
                recoverable
            }
            if (failure != null) {
                return setStatus(
                    "ループ音を更新できないため編集を適用しませんでした: " +
                        (failure.message ?: failure.javaClass.simpleName),
                )
            }
        }

        commitEdit(mergeKey) { state ->
            state.copy(pads = state.pads.toMutableList().also { pads -> pads[selected] = candidate }, liveChopPadIndices = if (currentPad.startFrame != candidate.startFrame || currentPad.endFrame != candidate.endFrame) state.liveChopPadIndices?.minus(selected) else state.liveChopPadIndices)
        }
    }

    private fun commitEdit(mergeKey: String? = null, transform: (SamplerUiState) -> SamplerUiState) {
        if (rejectEditRequest()) return
        val before = mutableState.value
        val after = transform(before)
        val transition = productionSession.applyEdit(before, after, mergeKey)
        if (transition.mutation == ProductionMutation.NONE) return
        mutableState.value = transition.state
        if (transition.persistenceRequired) scheduleAutosave()
    }

    private fun rejectEditRequest(): Boolean {
        if (mutableState.value.isLoading) {
            setStatus("現在の処理が終わってから編集してください")
            return true
        }
        return rejectEditWhileRecording()
    }

    private fun rejectEditWhileRecording(): Boolean {
        if (editingRequestAllowedDuringRecording(mutableState.value.recordingSession)) return false
        setStatus("録音をSTOPしてから編集してください")
        return true
    }

    private fun rejectHistoryRequest(): Boolean = when (mutableState.value.historyRequestDenial) {
        null -> false
        HistoryRequestDenial.LOADING -> {
            setStatus("現在の処理が終わってから編集してください")
            true
        }
        HistoryRequestDenial.RECORDING -> rejectEditWhileRecording()
    }

    private fun applyHistoryOperation(operation: HistoryOperation) {
        if (rejectHistoryRequest()) return
        val before = mutableState.value
        val plan = when (operation) {
            HistoryOperation.UNDO -> productionSession.planUndo(before)
            HistoryOperation.REDO -> productionSession.planRedo(before)
        } ?: return setStatus(operation.missingMessage)

        if (!sameLoopOwnerCanContinue(before, plan.restoredState)) {
            val transition = productionSession.commit(plan)
            applyHistoryState(transition.state, operation.successMessage)
            scheduleAutosave()
            return
        }

        applyContinuousLoopHistory(before, plan, operation)
    }

    private fun sameLoopOwnerCanContinue(
        current: SamplerUiState,
        restored: SamplerUiState,
    ): Boolean {
        val ownerIndex = current.loopingPadIndex ?: return false
        return current.pads.indices.all { index -> index == ownerIndex || current.pads[index] == restored.pads[index] } &&
            restored.loopingPadIndex == ownerIndex &&
            restored.pads.getOrNull(ownerIndex)?.isAssigned == true &&
            current.currentAudio == restored.currentAudio &&
            current.masterPitchSemitones == restored.masterPitchSemitones &&
            !current.transportPlaying &&
            !current.sourcePlaying &&
            current.pendingSourceCommand == PendingSourceCommand.NONE &&
            current.scratchingPadIndex == null &&
            !current.sourceScratchActive
    }

    private fun applyContinuousLoopHistory(
        before: SamplerUiState,
        plan: ProductionHistoryPlan,
        operation: HistoryOperation,
    ) {
        val ownerIndex = requireNotNull(before.loopingPadIndex)
        val restoredPad = requireNotNull(plan.restoredState.pads.getOrNull(ownerIndex))
        val replacementRequired = before.pads.getOrNull(ownerIndex) != restoredPad

        if (replacementRequired) {
            val failure = try {
                player.triggerPad(restoredPad, forceLoop = true)
                null
            } catch (recoverable: Exception) {
                recoverable
            }
            if (failure != null) {
                productionSession.cancel(plan)
                setStatus(
                    operation.failurePrefix + (failure.message ?: failure.javaClass.simpleName),
                )
                return
            }
        }

        val transition = productionSession.commit(plan)
        val currentRuntime = mutableState.value
        mutableState.value = transition.state.copy(
            statusMessage = operation.successMessage,
            loopingPadIndex = ownerIndex,
            loopPlayheadFrame = if (replacementRequired) {
                if (restoredPad.reverse) restoredPad.endFrame - 1 else restoredPad.startFrame
            } else {
                currentRuntime.loopPlayheadFrame
            },
            projectLaunchTarget = currentRuntime.projectLaunchTarget,
            projectLaunchRevision = currentRuntime.projectLaunchRevision,
            scratchingPadIndex = null,
            scratchPlayheadFrame = -1,
            sourceScratchActive = false,
            scratchSpeed = 0f,
            scratchReturnAvailable = false,
        )
        scheduleAutosave()
    }

    private fun applyHistoryState(
        restored: SamplerUiState,
        message: String,
        launchTarget: ProjectLaunchTarget? = null,
        hydrateAudio: Boolean = true,
    ) {
        transport.stop()
        scratch.stop()
        scratchReturnTarget = ScratchReturnTarget.None
        scratchPausedLoopOwner = null
        scratchIdleFuture?.cancel(false)
        scratchIdleFuture = null
        player.stopAll()
        val next = restored.copy(
            statusMessage = message,
            transportPlaying = false,
            recordArmed = false,
            currentStep = -1,
            sourcePlaying = false,
            loopingPadIndex = null,
            loopPlayheadFrame = -1,
            scratchingPadIndex = null,
            scratchPlayheadFrame = -1,
            sourceScratchActive = false,
            projectLaunchTarget = launchTarget ?: mutableState.value.projectLaunchTarget,
            projectLaunchRevision = if (launchTarget != null) {
                nextProjectLaunchRevision()
            } else {
                mutableState.value.projectLaunchRevision
            },
            scratchSpeed = 0f,
            scratchReturnAvailable = false,
            canUndo = productionSession.canUndo,
            canRedo = productionSession.canRedo,
        )
        if (!hydrateAudio) {
            // Clear the old device state before publishing the recovered project. A state
            // observer may synchronously apply pitch and load the source while publication
            // is in progress; clearing after publication would erase that newer readiness.
            synchronized(sourcePlaybackStateLock) {
                sourcePlaybackAvailability = next.currentAudio?.let {
                    SourcePlaybackAvailability.Pending(next.statusMessage)
                } ?: SourcePlaybackAvailability.Unavailable
            }
        }
        mutableState.value = next
        if (hydrateAudio) {
            val playbackFailure = loadSourcePcm(next.currentAudio)
            if (playbackFailure != null) setStatus(sourcePlaybackFailureMessage(playbackFailure))
        }
    }

    private enum class HistoryOperation(
        val missingMessage: String,
        val successMessage: String,
        val failurePrefix: String,
    ) {
        UNDO(
            missingMessage = "戻せる操作はありません",
            successMessage = "1つ前の操作へ戻しました",
            failurePrefix = "ループ音を戻せないためUndoを適用しませんでした: ",
        ),
        REDO(
            missingMessage = "やり直せる操作はありません",
            successMessage = "操作をやり直しました",
            failurePrefix = "ループ音をやり直せないためRedoを適用しませんでした: ",
        ),
    }

    private fun scheduleAutosave() {
        val store = autosaveStore ?: return
        val snapshot = AutosaveSnapshot(
            state = mutableState.value,
            revision = productionSession.revision,
        )
        synchronized(autosaveLifecycleLock) {
            if (closed) return
            autosaveWork
                ?.takeIf { it.phase == AutosavePhase.SCHEDULED }
                ?.let { pending ->
                    if (pending.future?.cancel(false) == true) {
                        pending.phase = AutosavePhase.CANCELLED
                    }
                }
            autosaveWork = enqueueAutosaveLocked(
                store = store,
                snapshot = snapshot,
                delayMillis = autosaveDelayMillis.coerceAtLeast(0L),
            )
        }
    }

    private fun enqueueAutosaveLocked(
        store: AtomicProjectStore,
        snapshot: AutosaveSnapshot,
        delayMillis: Long,
    ): AutosaveWork {
        val work = AutosaveWork(snapshot)
        work.future = persistenceExecutor.schedule(
            { executeAutosave(store, work) },
            delayMillis,
            TimeUnit.MILLISECONDS,
        )
        return work
    }

    private fun executeAutosave(store: AtomicProjectStore, work: AutosaveWork) {
        // Future.cancel(false) can succeed after its callable starts. Publish RUNNING
        // under the lifecycle lock before touching the store so close waits this body.
        val admitted = synchronized(autosaveLifecycleLock) {
            if (work.phase != AutosavePhase.SCHEDULED) {
                false
            } else {
                work.phase = AutosavePhase.RUNNING
                true
            }
        }
        if (!admitted) return
        try {
            work.savedSuccessfully = persistAutosave(store, work.snapshot.state)
            if (work.savedSuccessfully) releaseAcceptedRecordings(work.snapshot.state)
            else {
                pendingRecording = acceptedRecordingFiles.keys.firstOrNull() ?: pendingRecording
                refreshPendingRecordings()
            }
        } finally {
            synchronized(autosaveLifecycleLock) {
                work.phase = AutosavePhase.COMPLETED
            }
        }
    }

    private fun containsRecording(state: SamplerUiState, audio: PcmAudio) =
        state.currentAudio === audio || state.pads.any { it.audio === audio }

    /** The immutable PCM is already in the durable archive before its private recording can be released. */
    private fun releaseAcceptedRecordings(snapshot: SamplerUiState) {
        for ((file, audio) in acceptedRecordingFiles) {
            if (containsRecording(snapshot, audio) && (!file.exists() || file.delete())) {
                acceptedRecordingFiles.remove(file, audio)
                if (pendingRecording == file) pendingRecording = null
            } else if (containsRecording(snapshot, audio)) {
                pendingRecording = file
                setStatus("録音は保存済みですが、保全ファイルの整理が完了しませんでした")
            }
        }
        refreshPendingRecordings()
    }

    private fun persistAutosave(store: AtomicProjectStore, snapshot: SamplerUiState): Boolean =
        runCatching {
            store.save(snapshot)
            true
        }.getOrElse { error ->
            mutableState.update { current ->
                current.copy(statusMessage = "自動保存失敗: ${error.message ?: error.javaClass.simpleName}")
            }
            false
        }

    private fun flushAutosaveOnClose(request: AutosaveCloseRequest) {
        val store = autosaveStore ?: return
        if (
            preserveAutosaveUntilInitialProjectReplacement &&
            request.pending == null &&
            request.snapshot.revision == 0L
        ) {
            // An explicit startup path owns the first project replacement. Until that
            // replacement succeeds (or a real edit advances the revision), the fresh UI
            // is only a placeholder and must not replace an existing autosave on close.
            return
        }
        if (
            request.startupRecoveryOutcome == StartupRecoveryOutcome.FAILED &&
            request.pending == null &&
            request.snapshot.revision == request.startupRecoveryFailureRevision
        ) {
            // A recovery error publishes an empty UI placeholder, not a new project.
            // Keep the user's existing generations untouched unless a later edit owns work.
            return
        }
        if (
            request.startupRecoveryOutcome == StartupRecoveryOutcome.SUCCEEDED &&
            request.pending == null &&
            request.snapshot.revision == request.startupRecoveryDurableRevision
        ) {
            // Recovery was published without an editable mutation. The archive already owns
            // this content, so a no-op launch/close must not rotate distinct older generations.
            return
        }
        val workToAwait = synchronized(autosaveLifecycleLock) {
            when (request.pending?.phase) {
                AutosavePhase.SCHEDULED -> {
                    if (request.pending.future?.cancel(false) == true) {
                        request.pending.phase = AutosavePhase.CANCELLED
                        enqueueAutosaveLocked(store, request.snapshot, delayMillis = 0L).also {
                            autosaveWork = it
                        }
                    } else {
                        request.pending
                    }
                }
                AutosavePhase.RUNNING,
                AutosavePhase.COMPLETED,
                -> request.pending
                AutosavePhase.CANCELLED -> enqueueAutosaveLocked(
                    store = store,
                    snapshot = request.snapshot,
                    delayMillis = 0L,
                ).also { autosaveWork = it }
                null -> enqueueAutosaveLocked(
                    store = store,
                    snapshot = request.snapshot,
                    delayMillis = 0L,
                ).also { autosaveWork = it }
            }
        }
        awaitAutosave(workToAwait)

        // A project operation can publish a newer state while an older save is running,
        // then lose scheduling admission because close has already claimed the lifecycle.
        // Wait for the older body first, then persist the newer owned revision exactly once.
        val followUpRequired = !workToAwait.savedSuccessfully ||
            request.snapshot.revision > workToAwait.snapshot.revision
        if (!followUpRequired) return
        val followUp = synchronized(autosaveLifecycleLock) {
            enqueueAutosaveLocked(
                store = store,
                snapshot = request.snapshot,
                delayMillis = 0L,
            ).also { autosaveWork = it }
        }
        awaitAutosave(followUp)
    }

    private fun awaitAutosave(work: AutosaveWork?) {
        awaitPersistenceTask(work?.future)
    }

    private fun awaitPersistenceTask(completion: Future<*>?) {
        if (completion == null) return
        var interrupted = false
        while (true) {
            try {
                completion.get()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            } catch (_: Exception) {
                // Persistence tasks report their own failures through state.
                break
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    private fun recoverAutosave(): Future<*> {
        val store = requireNotNull(autosaveStore)
        // Recovery owns a separate epoch before the controller escapes its constructor.
        // Project replacement invalidates it only after that replacement succeeds; failed
        // user loads therefore fall back to the still-recoverable startup snapshot.
        val recoveryOperation = recoveryOperations.begin()
        return persistenceExecutor.submit {
            var scheduleFreshAutosave = false
            var recoveryFailed = false
            val recoveredAudio = try {
                val recovered = store.loadWithRevision()
                if (recovered == null) {
                    recoveryOperations.completeIfCurrent(recoveryOperation) {
                        mutableState.value = productionSession.replaceProject(freshProductionState()).state
                        scheduleFreshAutosave = true
                    }
                    RecoveredAudioHydration()
                } else {
                    val restored = recovered.state
                    var audioToHydrate: PcmAudio? = null
                    var sourceLoadOperation: Long? = null
                    recoveryOperations.completeIfCurrent(recoveryOperation) {
                        val transition = productionSession.replaceProject(
                            restored,
                            persistenceRequired = false,
                            recoveredRevision = recovered.revision,
                        )
                        sourceLoadOperation = transition.state.currentAudio
                            ?.let {
                                clearPendingSourcePitchResume()
                                sourceLoadOperations.begin()
                            }
                        applyHistoryState(
                            restored = transition.state,
                            message = "前回の自動保存を復元しました",
                            launchTarget = inferProjectLaunchTarget(
                                restored,
                                starterOnly = BuiltInDrumKits.hasUntouchedStarterDrums(restored),
                            ),
                            hydrateAudio = false,
                        )
                        audioToHydrate = transition.state.currentAudio
                        synchronized(autosaveLifecycleLock) {
                            startupRecoveryDurableRevision = transition.revision
                        }
                    }
                    RecoveredAudioHydration(
                        audio = audioToHydrate,
                        pitchSemitones = restored.masterPitchSemitones,
                        sourceLoadOperation = sourceLoadOperation,
                    )
                }
            } catch (error: Throwable) {
                recoveryOperations.completeIfCurrent(recoveryOperation) {
                    synchronized(autosaveLifecycleLock) {
                        startupRecoveryOutcome = StartupRecoveryOutcome.FAILED
                        startupRecoveryFailureRevision = productionSession.revision
                    }
                    mutableState.value = SamplerUiState(
                        statusMessage = "自動保存を復元できません: ${error.message ?: error.javaClass.simpleName}",
                    )
                }
                recoveryFailed = true
                RecoveredAudioHydration()
            }
            if (!recoveryFailed) {
                synchronized(autosaveLifecycleLock) {
                    startupRecoveryOutcome = StartupRecoveryOutcome.SUCCEEDED
                }
                if (scheduleFreshAutosave) scheduleAutosave()
                scheduleRecoveredAudioHydration(recoveredAudio, recoveryOperation)
            }
        }
    }

    private fun scheduleRecoveredAudioHydration(
        hydration: RecoveredAudioHydration,
        recoveryOperation: Long,
    ) {
        val audio = hydration.audio ?: return
        val sourceLoadOperation = hydration.sourceLoadOperation ?: return
        synchronized(autosaveLifecycleLock) {
            if (closed) return
        }
        ioExecutor.execute {
            // Device opening must not run under the recovery epoch monitor: close and a
            // newer project action can revoke ownership without waiting for Windows audio.
            if (!recoveryOperations.isCurrent(recoveryOperation)) return@execute
            recoveredHydrationAdmission()
            val loadResult = loadSourcePcmIfCurrent(
                audio = audio,
                pitchSemitones = hydration.pitchSemitones,
                operation = sourceLoadOperation,
            )
            if (
                loadResult.applied &&
                loadResult.failure != null &&
                recoveryOperations.isCurrent(recoveryOperation)
            ) {
                setStatus(sourcePlaybackFailureMessage(requireNotNull(loadResult.failure)))
            }
        }
    }

    private fun loadSourcePcm(audio: PcmAudio?, pitchSemitones: Float = 0f): Throwable? {
        clearPendingSourcePitchResume()
        val operation = sourceLoadOperations.begin()
        return loadSourcePcmIfCurrent(audio, pitchSemitones, operation).failure
    }

    private fun loadSourcePcmIfCurrent(
        audio: PcmAudio?,
        pitchSemitones: Float,
        operation: Long,
    ): SourcePcmLoadResult {
        try {
            sourcePlaybackLoadLock.lockInterruptibly()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return SourcePcmLoadResult(applied = false)
        }
        try {
            if (!sourceLoadOperations.isCurrent(operation) || controllerIsClosed()) {
                return SourcePcmLoadResult(applied = false)
            }
            synchronized(sourcePlaybackStateLock) {
                val restoreStatus = (sourcePlaybackAvailability as? SourcePlaybackAvailability.Pending)
                    ?.restoreStatus
                    ?: mutableState.value.statusMessage
                sourcePlaybackAvailability = audio?.let {
                    SourcePlaybackAvailability.Pending(restoreStatus)
                } ?: SourcePlaybackAvailability.Unavailable
            }
            if (audio == null) {
                return SourcePcmLoadResult(applied = true)
            }
            val failure = runCatching { player.loadPcm(audio, pitchSemitones) }.exceptionOrNull()
            if (!sourceLoadOperations.isCurrent(operation) || controllerIsClosed()) {
                return SourcePcmLoadResult(applied = false, failure = failure)
            }
            synchronized(sourcePlaybackStateLock) {
                if (failure == null) {
                    val restoreStatus = (sourcePlaybackAvailability as? SourcePlaybackAvailability.Pending)
                        ?.restoreStatus
                    sourcePlaybackAvailability = SourcePlaybackAvailability.Ready
                    mutableState.update { current ->
                        if (
                            restoreStatus != null &&
                            current.statusMessage == SOURCE_PLAYBACK_PENDING_MESSAGE
                        ) {
                            current.copy(statusMessage = restoreStatus)
                        } else {
                            current
                        }
                    }
                } else {
                    sourcePlaybackAvailability = SourcePlaybackAvailability.Failed(
                        sourcePlaybackFailureMessage(failure),
                    )
                }
            }
            return SourcePcmLoadResult(applied = true, failure = failure)
        } finally {
            if (closePlayerAfterSourceLoad) closeSourcePlayerLocked()
            sourcePlaybackLoadLock.unlock()
        }
    }

    private fun controllerIsClosed(): Boolean = synchronized(autosaveLifecycleLock) { closed }

    private fun clearPendingSourcePitchResume() = synchronized(sourcePitchResumeLock) {
        pendingSourcePitchResumeFrame = null
    }

    private fun invalidateSourceLoadOperations() {
        clearPendingSourcePitchResume()
        sourceLoadOperations.invalidate()
    }

    private fun sourcePlaybackIsReady(): Boolean = synchronized(sourcePlaybackStateLock) {
        when (val availability = sourcePlaybackAvailability) {
            SourcePlaybackAvailability.Ready -> true
            is SourcePlaybackAvailability.Pending -> {
                mutableState.update {
                    it.copy(sourcePlaying = false, statusMessage = SOURCE_PLAYBACK_PENDING_MESSAGE)
                }
                false
            }
            is SourcePlaybackAvailability.Failed -> {
                mutableState.update {
                    it.copy(sourcePlaying = false, statusMessage = availability.message)
                }
                false
            }
            SourcePlaybackAvailability.Unavailable -> {
                mutableState.update {
                    it.copy(
                        sourcePlaying = false,
                        statusMessage = "音声を再生できません。出力デバイスを確認してください",
                    )
                }
                false
            }
        }
    }

    private fun publishSourcePlaybackFailure(error: Throwable) {
        val message = sourcePlaybackFailureMessage(error)
        synchronized(sourcePlaybackStateLock) {
            sourcePlaybackAvailability = SourcePlaybackAvailability.Failed(message)
            mutableState.update {
                it.copy(sourcePlaying = false, statusMessage = message)
            }
        }
    }

    internal fun masterPitchApplyingMessage(pitch: Float): String =
        "曲キー ${signedSemitones(pitch)} を適用しています"

    internal fun masterPitchAppliedMessage(pitch: Float): String =
        "曲キー ${signedSemitones(pitch)} を適用しました"

    private fun signedSemitones(pitch: Float): String {
        val rounded = pitch.toInt()
        return if (rounded > 0) "+$rounded" else rounded.toString()
    }

    private fun sourcePlaybackFailureMessage(error: Throwable): String =
        "音声は読込済みですが再生機器を開けません: ${error.message ?: error.javaClass.simpleName}"

    private fun onTransportStep(barIndex: Int, step: Int): Unit = playbackTransitionLock.withLock {
        if (!transport.isRunning) return
        val snapshot = mutableState.value
        if (!snapshot.transportPlaying) return
        mutableState.update { current -> if (current.transportPlaying) current.copy(currentStep = step) else current }
        val sequence = snapshot.patternSequenceForPlayback()
        val audible = sequence[barIndex % sequence.size].audibleStepKeys(snapshot.pads)
        snapshot.pads.forEach { pad ->
            if (stepKey(pad.globalIndex, step) in audible) triggerPlayerPad(pad)
        }
    }

    private fun stopCompetingPlayback(
        preserveScratchReturn: Boolean = false,
        stopAudioEngine: Boolean = true,
    ) {
        clearPendingSourcePitchResume()
        if (!preserveScratchReturn) scratchReturnTarget = ScratchReturnTarget.None
        scratchPausedLoopOwner = null
        scratchIdleFuture?.cancel(false)
        scratchIdleFuture = null
        transport.stop()
        scratch.stop()
        if (stopAudioEngine) player.stopAll()
        mutableState.update {
            it.copy(
                transportPlaying = false,
                currentStep = -1,
                sourcePlaying = false,
                liveChopPadIndices = emptySet(),
                pendingSourceCommand = PendingSourceCommand.NONE,
                loopingPadIndex = null,
                loopPlayheadFrame = -1,
                scratchingPadIndex = null,
                scratchPlayheadFrame = -1,
                sourceScratchActive = false,
                scratchSpeed = 0f,
                scratchReturnAvailable = false,
            )
        }
    }

    private fun freshProductionState(): SamplerUiState = BuiltInDrumKits.installStarterKit(
        SamplerUiState(
            statusMessage = "新しい制作を準備しました — BANK BにDUSTY JAZZをセット済み",
        ),
    ).copy(
        projectLaunchTarget = ProjectLaunchTarget.CAPTURE,
        projectLaunchRevision = nextProjectLaunchRevision(),
    )

    private fun nextProjectLaunchRevision(): Long = projectLaunchRevision.incrementAndGet()

    internal fun resumeAfterScratch(target: ScratchReturnTarget): Boolean {
        val current = mutableState.value
        if (!scratchReturnTargetIsValid(target, current)) return false
        return when (target) {
            ScratchReturnTarget.None -> false
            ScratchReturnTarget.Transport -> startTransport(
                statusMessage = "スクラッチからビート再生へ戻りました",
                failurePrefix = "スクラッチ後のビート再開失敗",
                disarmRecording = true,
            )
            is ScratchReturnTarget.PadLoop -> {
                val pad = current.pads[target.padIndex]
                runCatching {
                    triggerPlayerPad(pad, forceLoop = true)
                    current.pads
                        .loopCompanionPadIndicesForLoopStart(target.padIndex)
                        .map(current.pads::get)
                        .forEach { triggerPlayerPad(it, forceLoop = false) }
                }.onSuccess {
                    mutableState.update {
                        it.copy(
                            loopingPadIndex = target.padIndex,
                            loopPlayheadFrame = if (pad.reverse) pad.endFrame - 1 else pad.startFrame,
                            statusMessage = "スクラッチから${('A'.code + pad.bankIndex).toChar()}-%02dループへ戻りました"
                                .format(pad.indexInBank + 1),
                        )
                    }
                }.onFailure {
                    setStatus("スクラッチ後のループ再開失敗: ${it.message ?: it.javaClass.simpleName}")
                }.isSuccess
            }
        }
    }

    private fun startTransport(
        statusMessage: String,
        failurePrefix: String,
        disarmRecording: Boolean = false,
    ): Boolean {
        val current = mutableState.value
        val recordArmedBeforeStart = current.recordArmed
        return runCatching {
            (current.loopingPadIndex ?: current.configuredLoopPadIndex())?.let { loop ->
                if (mutableState.value.loopingPadIndex != loop) toggleBeatLoop(loop)
                check(mutableState.value.loopingPadIndex == loop) { "ループを開始できませんでした" }
            }
            transport.start(current.bpm, current.swing) {
                mutableState.update {
                    it.copy(
                        transportPlaying = true,
                        recordArmed = if (disarmRecording) false else it.recordArmed,
                        currentStep = 0,
                        statusMessage = statusMessage,
                    )
                }
            }
        }.onFailure { error ->
            transport.stop()
            player.stopAll()
            mutableState.update {
                it.copy(
                    transportPlaying = false,
                    loopingPadIndex = null,
                    loopPlayheadFrame = -1,
                    recordArmed = if (disarmRecording) recordArmedBeforeStart else it.recordArmed,
                    currentStep = -1,
                    statusMessage = "$failurePrefix: ${error.message ?: error.javaClass.simpleName}",
                )
            }
        }.isSuccess
    }

    private fun observePlaybackPosition() {
        if (closed) return
        val snapshot = mutableState.value
        val recording = snapshot.recordingSession as? RecordingSession.Active
        if (recording?.phase == RecordingPhase.RECORDING && !recorderFor(recording.kind).isRecording) {
            stopRecording(recording.kind)
        }
        if (snapshot.sourcePlaying) {
            val frame = player.sourceFramePosition().coerceIn(0, snapshot.rangeEndFrame)
            val running = player.isSourcePlaying
            mutableState.update { current ->
                if (!current.sourcePlaying) {
                    current
                } else {
                    current.copy(
                        sourcePlayheadFrame = frame,
                        sourcePlaying = running,
                        statusMessage = if (running) current.statusMessage else "元曲の再生が終わりました",
                    )
                }
            }
        }
        val scratchFrame = scratch.currentFrame
        if ((snapshot.scratchingPadIndex != null || snapshot.sourceScratchActive) && scratchFrame >= 0) {
            mutableState.update { current -> current.copy(scratchPlayheadFrame = scratchFrame) }
        }
        snapshot.loopingPadIndex?.let { index ->
            player.padFramePosition(index)?.let { frame ->
                mutableState.update { current ->
                    if (current.loopingPadIndex == index) current.copy(loopPlayheadFrame = frame) else current
                }
            }
        }
    }

    private fun recorderFor(kind: RecordingKind): DesktopAudioRecorder = when (kind) {
        RecordingKind.SOURCE_SYSTEM_AUDIO -> systemAudio
        RecordingKind.SOURCE_MICROPHONE,
        RecordingKind.VOCAL_OVERDUB,
        -> microphone
    }

    override fun close() {
        val recoveryToAwait = synchronized(autosaveLifecycleLock) {
            if (closed) return
            closed = true
            startupRecoveryFuture
        }
        recordingStartEpoch.incrementAndGet()
        microphone.cancelOpening(); systemAudio.cancelOpening()
        invalidateSourceLoadOperations()
        closePlayerAfterSourceLoad = true
        // Recovery owns the persistence executor before any close-time save. Wait for
        // its state publication so an initial loading snapshot cannot supersede it.
        awaitPersistenceTask(recoveryToAwait)
        // completeIfCurrent owns the project-operation monitor for its entire publication.
        // Invalidate and wait for any admitted completion before taking the close snapshot.
        projectOperations.invalidate()
        recoveryOperations.invalidate()
        statusOperations.invalidate()
        val closeRequest = synchronized(autosaveLifecycleLock) {
            AutosaveCloseRequest(
                pending = autosaveWork,
                snapshot = AutosaveSnapshot(
                    state = mutableState.value,
                    revision = productionSession.revision,
                ),
                startupRecoveryOutcome = startupRecoveryOutcome,
                startupRecoveryFailureRevision = startupRecoveryFailureRevision,
                startupRecoveryDurableRevision = startupRecoveryDurableRevision,
            )
        }
        runCatching { ioExecutor.shutdownNow() }
        runCatching { playbackMonitor.shutdownNow() }
        runCatching { drumSeparationService?.close() }
        runCatching { drumSeparationWorkDir?.deleteRecursively() }
        runCatching { stopCompetingPlayback(stopAudioEngine = false) }
        runCatching { transport.close() }
        runCatching { scratch.close() }
        runCatching { microphone.close() }
        runCatching { systemAudio.close() }
        if (sourcePlaybackLoadLock.tryLock()) {
            try {
                closeSourcePlayerLocked()
            } finally {
                sourcePlaybackLoadLock.unlock()
            }
        }
        try {
            flushAutosaveOnClose(closeRequest)
        } finally {
            runCatching { persistenceExecutor.shutdownNow() }
        }
    }

    private fun closeSourcePlayerLocked() {
        if (sourcePlayerClosed) return
        runCatching { player.stopAll() }
        runCatching { player.close() }
        sourcePlayerClosed = true
    }

    private sealed interface SourcePlaybackAvailability {
        object Unavailable : SourcePlaybackAvailability
        object Ready : SourcePlaybackAvailability
        data class Pending(val restoreStatus: String) : SourcePlaybackAvailability
        data class Failed(val message: String) : SourcePlaybackAvailability
    }

    private enum class AutosavePhase {
        SCHEDULED,
        RUNNING,
        COMPLETED,
        CANCELLED,
    }

    private enum class StartupRecoveryOutcome {
        NOT_REQUESTED,
        PENDING,
        SUCCEEDED,
        FAILED,
    }

    private data class AutosaveSnapshot(
        val state: SamplerUiState,
        val revision: Long,
    )

    private data class RecoveredAudioHydration(
        val audio: PcmAudio? = null,
        val pitchSemitones: Float = 0f,
        val sourceLoadOperation: Long? = null,
    )

    private data class SourcePcmLoadResult(
        val applied: Boolean,
        val failure: Throwable? = null,
    )

    private data class SourcePitchRenderRequest(
        val audio: PcmAudio,
        val pitch: Float,
        val operation: Long,
        val applyingMessage: String,
        val previousAvailability: SourcePlaybackAvailability,
    )

    private class AutosaveWork(
        val snapshot: AutosaveSnapshot,
        var phase: AutosavePhase = AutosavePhase.SCHEDULED,
        var future: ScheduledFuture<*>? = null,
        var savedSuccessfully: Boolean = false,
    )

    private data class AutosaveCloseRequest(
        val pending: AutosaveWork?,
        val snapshot: AutosaveSnapshot,
        val startupRecoveryOutcome: StartupRecoveryOutcome,
        val startupRecoveryFailureRevision: Long?,
        val startupRecoveryDurableRevision: Long?,
    )

    companion object {
        private const val SOURCE_PLAYBACK_PENDING_MESSAGE = "音声の再生を準備しています"

        internal fun defaultAutosaveStore(): AtomicProjectStore {
            return AtomicProjectStore(
                directory = File(DesktopProfile.dataDirectory(), "projects"),
                maxResidentPcmBytes = AudioResourceLimits.MAX_DESKTOP_PROJECT_PCM_BYTES,
            )
        }
    }
}
