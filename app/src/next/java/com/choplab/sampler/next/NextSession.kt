package com.choplab.sampler.next

import android.Manifest
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import com.choplab.core.*
import com.choplab.core.ai.GoogleLyricSession
import com.choplab.jvm.VocalPunchCapture
import com.choplab.core.model.Asset
import com.choplab.core.model.Pad
import com.choplab.jvm.*
import com.choplab.jvm.ai.*
import com.choplab.jvm.separation.*
import com.choplab.ui.separation.FourStemFactory
import com.choplab.sampler.R
import com.choplab.ui.*
import com.choplab.ui.vocal.*
import com.choplab.ui.ai.LyricProposalPort
import com.choplab.ui.ai.SessionLyricProposalPort
import com.choplab.ui.ai.VocalGuidePort
import com.choplab.ui.onboarding.QuickStartController
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One editor session: the shared [EditorBackend] with the Android output and Storage Access Framework
 * documents, and the preserved continuous editor's presenter. Lives in a ViewModel so rotation keeps it.
 */
class NextSession private constructor(
    private val context: Context,
    private val testRoot: File?,
    val backend: EditorBackend,
    val documents: AndroidDocuments,
    val pickers: DocumentPickers<Uri>,
    private val scope: CoroutineScope,
) {
    private val dataRoot = testRoot ?: context.filesDir
    private val cacheRoot = testRoot ?: context.cacheDir
    private val hostMessages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Localized host messages (for example "too long") that the core's typed notices cannot carry. */
    val messages: SharedFlow<String> = hostMessages.asSharedFlow()
    /** Frames the activity drew; declared before the presenter, whose ports read it. */
    val frames = FrameCounter()
    /** The microphone permission screen and voice takes; also declared before the presenter. */
    val microphone = MicrophonePermission({ context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED })
    private val hasMicrophone = context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
    private val voice = VoiceTakes(backend.assets, File(cacheRoot, "next-voice").toPath()) { AndroidMicInput.open(context) }
    private val speechPreview = SourceVocalPreview(backend, scope)
    private val pitchRenderer = backend.pitchRenderer()
    private val stretchRenderer = backend.stretchRenderer()

    /** Explicit owner-session review only; normal creation never enables cloud sending. */
    val googleLyrics = GoogleLyricSession(System::currentTimeMillis)
    val presenter = ContinuousEditorPresenter(backend.studio, scope, Ports())
    val inception = com.choplab.ui.inception.InceptionController(
        com.choplab.jvm.inception.FileInceptionStore(backend.assets.directory.parent.resolve("inception-v1")), scope, backend.studio,
        GoogleLyricSession(System::currentTimeMillis), { com.choplab.jvm.inception.GeminiInceptionProvider() },
        AndroidInceptionVoice(context, microphone),
        canApply = { presenter.state.value.permits(ContinuousCapability.LYRICS_EDIT) },
        canListen = { presenter.state.value.permits(ContinuousCapability.LYRICS_EDIT) && !voice.inputBusy })
    fun onEditorAction(action: ContinuousEditorAction) {
        if (action == ContinuousEditorAction.StopAll) scope.launch { inception.stop() }
        presenter.onAction(action)
    }
    private val guideStore = FileQuickStartStore(backend.assets.directory.parent.resolve("ui"))
    val quickStart = QuickStartController(scope, autoShow = backend.studio.document.value.revision == 0L,
        guideStore::completed, guideStore::complete)
    @Volatile var closedWithoutAutosave = false
        private set

    /** The editor is visible again: reopen the output it released or lost. Playback never resumes by itself. */
    fun reopenOutput() { backend.engine.reattach() }
    /** The editor is hidden: hand the output device back so nothing keeps rendering silence. */
    fun releaseOutput() { backend.engine.releaseOutput() }
    /** Stops the song and the original while retaining active edits and file operations. */
    suspend fun stopSound() {
        inception.stop()
        presenter.cancelFourStemPreparation()
        presenter.stopVocalPractice()
        presenter.vocalCoach.value?.dispatch(CoachAction.Stop)
        speechPreview.stop(com.choplab.core.ai.VocalPreviewOwner.COACH)
        presenter.vocalPitch.value?.dispatch(PitchAction.Stop)
        presenter.beatStretch.value?.dispatch(com.choplab.ui.stretch.StretchAction.Cancel)
        speechPreview.stop(com.choplab.core.ai.VocalPreviewOwner.PITCH)
        speechPreview.stop()
        backend.studio.dispatch(Action.Silence)
        backend.audition.pause()
        presenter.finishRecording()
    }
    /** Saves now; a failure stays visible through [EditorBackend.persistenceFailure]. */
    suspend fun saveNow() { try { backend.flushAutosave() } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { } }

    /** Another app took audio focus or the headphones were unplugged: stop, and never resume by itself. */
    fun stopForInterruption() { scope.launch { stopSound() } }

    /** Back must not cancel a save or export that already has a destination. */
    suspend fun close(confirmWithoutAutosave: suspend (Boolean) -> Boolean, finish: suspend () -> Unit): Boolean {
        var closed = false
        try {
            val readiness = presenter.prepareForQuit()
            if (readiness == ContinuousEditorPresenter.QuitReadiness.WRITING_FILE) {
                message(context.getString(R.string.next_close_writing))
                return false
            }
            val unsavedTake = readiness == ContinuousEditorPresenter.QuitReadiness.RECORDING_UNSAVED
            closed = closeAfterAutosave({
                backend.flushAutosave()
                check(!unsavedTake)
            }, {
                confirmWithoutAutosave(unsavedTake).also { if (it) closedWithoutAutosave = true }
            }, finish)
            return closed
        } finally {
            if (!closed) presenter.cancelClose()
        }
    }

    /** Skip the final autosave if ownership never reached the editor. */
    suspend fun shutdown(flush: Boolean = true) {
        withContext(NonCancellable) {
            try {
                try {
                    inception.close()
                    googleLyrics.close()
                    quickStart.close()
                    withContext(Dispatchers.Main.immediate) { pickers.close(); microphone.close() }
                } finally {
                    // Closing the presenter keeps a take still recording; anything left after that is dropped.
                    try { presenter.close() }
                    finally { try { speechPreview.close() } finally { voice.close() } }
                }
            } finally {
                try { backend.shutdown(flush = flush && !closedWithoutAutosave) }
                finally {
                    scope.cancel()
                    withContext(Dispatchers.IO) {
                        try { documents.releaseUnclaimedOutputs() }
                        finally {
                            // Only instrumented activities own a temporary cache directory.
                            testRoot?.deleteRecursively()
                        }
                    }
                }
            }
        }
    }

    private fun message(text: String) { hostMessages.tryEmit(text) }
    private fun suggestedName(extension: String): String =
        context.getString(R.string.next_file_base) + "-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(Date()) + ".$extension"

    private inner class Ports : ContinuousEditorPorts {
        override val vocalCoach = object : VocalCoachHost {
            override val analyzer = backend.coachAnalyzer()
            override val renderer = backend.practiceRenderer()
            override val preview = speechPreview
        }
        override val beatStretch = object : com.choplab.ui.stretch.BeatStretchHost {
            override val preview = speechPreview
            override suspend fun render(project: com.choplab.core.model.Project, draft: com.choplab.core.edit.StretchDraft, progress: (Int, Int) -> Unit) =
                stretchRenderer.render(project, draft, if (Locale.getDefault().language == "ja") "テンポ伸縮" else "Tempo stretch", progress)
            override suspend fun original(project: com.choplab.core.model.Project, draft: com.choplab.core.edit.StretchDraft) =
                stretchRenderer.original(project, draft, if (Locale.getDefault().language == "ja") "元の素材" else "Original sound")
        }
        override val vocalPitch = object : VocalPitchHost {
            override val preview = speechPreview
            override suspend fun render(project: com.choplab.core.model.Project, draft: com.choplab.core.vocal.VocalPitchDraft,
                progress: (com.choplab.engine.PitchCorrectionPhase, Int, Int) -> Unit): PreparedVocalPitch {
                val result = pitchRenderer.render(project, draft, if (Locale.getDefault().language == "ja") "声のピッチ補正" else "Voice pitch correction", progress)
                return PreparedVocalPitch((result as? VocalPitchRenderResult.Rendered)?.asset, result.report)
            }
            override suspend fun original(project: com.choplab.core.model.Project, draft: com.choplab.core.vocal.VocalPitchDraft) =
                pitchRenderer.original(project, draft, if (Locale.getDefault().language == "ja") "原音の試聴" else "Original audition")
        }
        override val vocalPunch = VocalPunchCapture(backend.studio, backend.engine, voice, microphone::request)
        override val vocalTakes = object : com.choplab.ui.vocal.VocalTakePort {
            override val preview = speechPreview
            override suspend fun render(project: com.choplab.core.model.Project, draft: com.choplab.core.vocal.VocalCompDraft, name: String) =
                backend.renderVocalComp(project, draft, name)
        }
        override val fourStems = FourStemFactory {
            backend.createFourStemWorker(OnnxFourStemFactory(FourStemModelStore(File(dataRoot, "next-four-stem-model").toPath()))) {
                try {
                    val info = ActivityManager.MemoryInfo()
                    context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
                    SeparationMemory(info.totalMem, info.availMem, info.lowMemory, com.choplab.core.separation.SeparationMemoryReceipt(
                        com.choplab.core.separation.SeparationMemorySource.ANDROID_ACTIVITY_MANAGER, info.totalMem, info.availMem, info.lowMemory, System.currentTimeMillis()))
                } catch (_: Exception) { SeparationMemory(0, 0, false) }
            }
        }
        override val vocalGuide: VocalGuidePort = object : VocalGuidePort {
            override val preview = speechPreview
            override fun createSynthesis(): com.choplab.core.ai.VocalSynthesisPort = VocalTtsService(
                AndroidTtsProvider(context), TtsCache(File(cacheRoot, "next-tts-cache").toPath()), backend.assets)
        }
        override val onlineSource = AndroidOnlineSourceHost(context, documents)
        override val vocalPractice = object : VocalPracticePort {
            override val renderer = backend.practiceRenderer()
            override val preview = speechPreview
        }
        override val lyricProposal: LyricProposalPort = SessionLyricProposalPort(googleLyrics) { GeminiLyricProvider() }
        override val lyricFiles: LyricFiles = object : LyricFiles {
            override suspend fun importLrc(): String? {
                val uri = pickers.pick(PickerKind.IMPORT_LRC) ?: return null
                return withContext(Dispatchers.IO) { requireNotNull(context.contentResolver.openInputStream(uri)).use(LrcTextIO::read) }
            }
            override suspend fun exportLrc(text: String): Boolean {
                // CreateDocument may create/replace a document before returning its Uri.
                // Reject malformed/oversized text before opening the system picker.
                withContext(Dispatchers.IO) { LrcTextIO.validate(text) }
                val uri = pickers.pick(PickerKind.EXPORT_LRC, suggestedName("lrc")) ?: return false
                // The picker has already created this file. Finish the bounded write, or clean up a partial result.
                withContext(NonCancellable + Dispatchers.IO) {
                    documents.writeDocument(documents.created(uri)) { output -> LrcTextIO.write(output, text) }
                }
                return true
            }
        }
        override val autoChop get() = backend.autoChop
        override val originalAvailable get() = backend.engine.status.value.phase == DriverPhase.ATTACHED
        override fun originalPlaying(): Boolean? = when (val probe = backend.engine.originalPlaybackProbe()) {
            is OriginalPlaybackProbe.Ready -> probe.playback.playing
            OriginalPlaybackProbe.Contended -> null
            OriginalPlaybackProbe.Unavailable -> if (backend.engine.status.value.phase != DriverPhase.ATTACHED) false else null
        }
        override fun playingPads() = backend.engine.playingPads()
        override fun cancelOriginalPreparation() = backend.audition.cancelPreparation()
        override suspend fun playOriginal(asset: Asset) = backend.audition.play(asset)
        override suspend fun stopOriginal() = backend.audition.pause()
        override suspend fun resetOriginal() = backend.audition.clear()
        override suspend fun seekOriginal(frame: Long): Boolean {
            val project = backend.studio.document.value.project
            val asset = project.source?.assetHash?.let(project::asset) ?: return false
            return backend.audition.seek(asset, frame)
        }
        override suspend fun setOriginalMonitorGain(gain: Float) = backend.audition.originalGain(gain)
        override suspend fun setHandMonitorGain(gain: Float) = backend.audition.handGain(gain)
        override suspend fun scratchOriginalStart(asset: Asset, from: Long, start: Long, end: Long) = backend.audition.scratchStart(asset, from, start, end)
        override suspend fun scratchOriginalTo(position: Double, durationFrames: Int) = backend.audition.scratchTo(position, durationFrames)
        override suspend fun scratchOriginalCut(gain: Float) = backend.audition.scratchCut(gain)
        override suspend fun scratchOriginalEnd() = backend.audition.scratchEnd()
        override val padRenderAvailable = true
        override val stepPatternsAvailable = true
        override val noteRepeatAvailable = true
        override val sourceAnalysisAvailable = true
        override suspend fun analyseSource(asset: Asset, range: com.choplab.core.model.FrameRange) = backend.analyseSource(asset, range)
        override val loopOverdubAvailable = true
        override suspend fun createLoopOverdub(startFrame: Long, frames: Int, grid: IntArray, routes: List<com.choplab.engine.LoopOverdubRoute>) = backend.createLoopOverdub(startFrame, frames, grid, routes)
        override suspend fun renderPad(pad: Pad, source: Asset) = backend.renderPad(pad, source)
        override suspend fun renderPerformance(pad: Pad, source: Asset, releaseAt: Int?, limitFrames: Int, stopAt: Int?) =
            backend.renderPerformance(pad, source, releaseAt, limitFrames, stopAt)
        override suspend fun renderNoteRepeat(pad: Pad, source: Asset, tempo: com.choplab.engine.Tempo, ticks: Int,
                                             releaseAt: Int, limitFrames: Int, stopAt: Int?) =
            backend.renderNoteRepeat(pad, source, tempo, ticks, releaseAt, limitFrames, stopAt)
        override suspend fun setSongMonitorGain(gain: Float) = backend.audition.songGain(gain)
        override fun liveChopOutput() = backend.engine.liveChopOutput()
        override fun liveChopProbe() = backend.engine.liveChopProbe()
        override fun readout() = ContinuousEditorReadout(backend.audition.nativeFrame(), backend.engine.playback().sequenceRenderFrames,
            handSourceFrame = backend.audition.nativeHandFrame(), countInBeatsRemaining = backend.engine.snapshot().countInBeatsRemaining,
            pcm = pcmReadout())
        private fun pcmReadout() = backend.engine.pcmPlayback().let { ContinuousPcmReadout(it.status, it.underrunFrames, it.droppedRequests) }
        override suspend fun peaks(asset: Asset) = backend.loadPeaks(asset)
        override val drumKitsAvailable get() = true
        override suspend fun drumKit(kitId: String) = backend.prepareDrumKit(kitId)
        override fun diagnostics(): ContinuousDiagnostics = backend.engine.health().let { health ->
            ContinuousDiagnostics(outputAttached = health.attached, floatOutput = health.encoding?.let { it == SinkEncoding.FLOAT32 },
                sampleRate = health.sampleRate, blockFrames = health.blockFrames, bufferFrames = health.bufferFrames,
                pendingFrames = health.pendingFrames, underruns = health.underruns, outputLosses = health.outputLosses,
                measuredBlocks = health.measuredBlocks, renderP99 = health.renderP99, renderMax = health.renderMax,
                drawnFrames = frames.drawn.get(), slowFrames = frames.slow.get(), pcm = pcmReadout())
        }
        override val voiceAvailable get() = hasMicrophone
        override suspend fun startVoice(maxSeconds: Int): VoiceStart = if (!microphone.request()) VoiceStart.DENIED
            else when (voice.start(maxSeconds)) {
                VoiceTakes.Start.STARTED -> VoiceStart.STARTED
                VoiceTakes.Start.NO_ROOM -> VoiceStart.NO_ROOM
                VoiceTakes.Start.NO_INPUT -> VoiceStart.UNAVAILABLE
            }
        override fun cueVoice() = voice.cue()
        override val recordingCue: RecordingCuePort = object : RecordingCuePort {
            override suspend fun startArmedVoice(maxSeconds: Int): VoiceStart = if (!microphone.request()) VoiceStart.DENIED
                else when (voice.start(maxSeconds, waitForCue = true)) {
                    VoiceTakes.Start.STARTED -> VoiceStart.STARTED
                    VoiceTakes.Start.NO_ROOM -> VoiceStart.NO_ROOM
                    VoiceTakes.Start.NO_INPUT -> VoiceStart.UNAVAILABLE
                }
            override fun cueVoiceAt(engineFrame: Long): Boolean = backend.engine.estimatedOutputNanos(engineFrame)?.let(voice::cueAt) == true
            override fun armingTimedOut() = voice.armingTimedOut
        }
        override fun voiceFull() = voice.full
        override fun voiceRecordedMillis() = voice.recordedMillis
        override fun voiceInterrupted() = voice.interrupted
        override suspend fun stopVoice(name: String) = voice.stop(name)
        override suspend fun discardVoice() = voice.discard()
        override suspend fun copyText(text: String): Boolean = withContext(Dispatchers.Main) {
            val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@withContext false
            clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.next_diagnostics_label), text))
            true
        }

        override suspend fun chooseAudio(): Location? {
            val uri = pickers.pick(PickerKind.AUDIO) ?: return null
            return when (withContext(Dispatchers.IO) { checkSource(context, uri) }) {
                SourceCheck.ACCEPTED -> documents.opened(uri)
                SourceCheck.TOO_LONG -> null.also {
                    message(context.getString(R.string.next_source_frame_limit))
                }
                SourceCheck.UNREADABLE -> null.also { message(context.getString(R.string.next_unreadable)) }
            }
        }
        override suspend fun chooseOpen(): Location? = pickers.pick(PickerKind.PROJECT)?.let(documents::opened)
        override suspend fun chooseSave(): Location? = pickers.pick(PickerKind.SAVE_PROJECT, suggestedName("choplab"))?.let(documents::created)
        override suspend fun sameProjectFile(opening: Location, saving: Location) = documents.sameProjectFile(opening, saving)
        override val stemsAvailable get() = backend.stemsAvailable
        override fun readMixer(target: com.choplab.engine.MixerSnapshot) = backend.engine.status.value.phase == DriverPhase.ATTACHED && backend.engine.copyMixerReadout(target)
        override suspend fun chooseStems(frames: Long): com.choplab.core.StemExportRequest? {
            val uri = pickers.pick(PickerKind.EXPORT_STEMS, suggestedName("zip")) ?: return null
            return com.choplab.core.StemExportRequest(documents.created(uri), Math.toIntExact(frames))
        }
        override suspend fun chooseExport(frames: Long): ExportRequest? {
            val uri = pickers.pick(PickerKind.EXPORT_WAV, suggestedName("wav")) ?: return null
            return ExportRequest(documents.created(uri), Math.toIntExact(frames), bits = 24)
        }
    }

    companion object {
        /** Set by the outer instrumentation rule before launching the activity. No external path is accepted. */
        @Volatile internal var isolateDeviceTest = false

        /** Blocking: recovers the autosave and starts the output. Call off the main thread. */
        suspend fun open(context: Context): NextSession {
            val app = context.applicationContext
            val testRoot = if (com.choplab.sampler.BuildConfig.DEBUG && isolateDeviceTest)
                java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(), "next-device-test-").toFile() else null
            val documents = AndroidDocuments(app.contentResolver)
            val decoder = AndroidOriginalAudioDecoder(File(testRoot ?: app.cacheDir, "next-decoded").toPath())
            val files = StreamFileServices(documents, File(testRoot ?: app.cacheDir, "next-io").toPath(), originalDecoder = decoder)
            val backend = EditorBackend.create(File(testRoot ?: app.filesDir, "next-v10").toPath(),
                engine = { compiler -> StreamingEnginePort(compiler, { AndroidAudioSink.open() }) },
                files = files::create, decoder = decoder)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                return NextSession(app, testRoot, backend, documents, DocumentPickers(), scope)
            } catch (failure: Throwable) {
                scope.cancel()
                withContext(NonCancellable) {
                    try { backend.shutdown(flush = false) }
                    catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
                    finally { testRoot?.deleteRecursively() }
                }
                throw failure
            }
        }
    }
}
