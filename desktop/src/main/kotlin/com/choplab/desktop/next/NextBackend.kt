package com.choplab.desktop.next

import com.choplab.core.*
import com.choplab.core.model.Asset
import com.choplab.core.model.Pattern
import com.choplab.core.model.Project
import com.choplab.jvm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Host-private mapping. Neither absolute paths nor opaque handles enter a Project. */
class NextFileLocations {
    private val values = ConcurrentHashMap<String, Path>()
    private val titles = ConcurrentHashMap<String, String>()
    private val hashes = ConcurrentHashMap<String, String>()
    fun expectedHash(location: Location): String? = hashes[location.handle]
    fun title(location: Location): String? = titles[location.handle]
    fun registerNamed(path: Path, title: String, expectedHash: String? = null): Location = register(path).also {
        titles[it.handle] = title.filter { ch -> ch.code >= 32 }.take(240).ifBlank { "Audio" }
        expectedHash?.let { hash -> hashes[it.handle] = hash }
    }
    fun register(path: Path): Location = Location(UUID.randomUUID().toString()).also {
        values[it.handle] = path.toAbsolutePath().normalize()
    }
    fun resolve(location: Location): Path = requireNotNull(values[location.handle]) { "Unknown host file" }
}

/** Desktop face of the shared [EditorBackend]: explicit Windows WASAPI/Java Sound routes and path-backed file services.
 * The caller selects Preview/next-v10 (or a test temporary directory), never the legacy data root.
 */
class NextBackend private constructor(private val shared: EditorBackend, val files: NextFileLocations, val voice: VoiceTakes,
    val systemAudio: com.choplab.ui.SystemAudioCapture?, private val decoder: DesktopOriginalAudioDecoder,
    private val profileLease: NextProfileLease,
    internal val windowsAudio: NextWindowsAudio? = null, internal val macAudio: NextMacAudio? = null) : AutoCloseable {
    val autoChop: com.choplab.core.chop.AutoChopPort get() = shared.autoChop
    val studio: Studio get() = shared.studio
    val engine: StreamingEnginePort get() = shared.engine
    val assets: FileAssetStore get() = shared.assets
    val audition: SourceAuditionController get() = shared.audition
    val persistenceFailure: StateFlow<Boolean> get() = shared.persistenceFailure

    /** Explicit Windows selection: keep the document, silence voices and release the old route before another opens. */
    internal suspend fun chooseAudioRoute(route: NextAudioRoute): Boolean {
        val audio = windowsAudio ?: return false
        if (studio.work.value.let { it.jobId != null || it.preparationId != null }) return false
        val changed = audio.select(route) {
            if (!studio.dispatch(Action.Silence).accepted) return@select false
            engine.releaseOutput()
            withTimeoutOrNull(5_000) {
                while (engine.status.value.phase != DriverPhase.EDITING_ONLY || engine.diagnostics().openingDevice) delay(10)
                true
            } == true
        }
        if (!changed) return false
        return engine.reattach()
    }

    internal suspend fun chooseMacAudioDevices(inputId: Int, outputId: Int): Boolean {
        val audio = macAudio ?: return false
        if (voice.inputBusy || (systemAudio as? NextSystemAudioCapture)?.inputBusy == true ||
            studio.work.value.let { it.jobId != null || it.preparationId != null }) return false
        val changed = audio.select(MacAudioSelection(inputId, outputId)) {
            if (!studio.dispatch(Action.Silence).accepted) return@select false
            engine.releaseOutput()
            withTimeoutOrNull(5_000) {
                while (engine.status.value.phase != DriverPhase.EDITING_ONLY || engine.diagnostics().openingDevice) delay(10)
                true
            } == true
        }
        return changed && engine.reattach()
    }
    internal suspend fun reconnectMacAudio(): Boolean = macAudio?.selection?.value?.let { chooseMacAudioDevices(it.inputId, it.outputId) } == true

    /** Worker-only library validation uses the same bounded decoder handoff as original import and playback. */
    fun validateLibraryFile(file: java.io.File) {
        require(file.isFile && file.length() in 1..com.choplab.core.model.ProjectLimits.MAX_ASSET_BYTES)
        val extension = file.extension.lowercase()
        require(extension in Asset.EXTENSIONS)
        if (extension == "wav") { file.inputStream().use { WavCodec.inspect(it) }; return }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val bytes = ByteArray(64 * 1024)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val count = input.read(bytes)
                if (count < 0) break
                digest.update(bytes, 0, count)
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        decoder.inspect(file.toPath(), hash) { Thread.currentThread().isInterrupted }
    }

    suspend fun renderVocalComp(project: Project, draft: com.choplab.core.vocal.VocalCompDraft, name: String): Asset =
        shared.renderVocalComp(project, draft, name)

    fun createFourStemWorker(factory: com.choplab.jvm.separation.FourStemSessionFactory,
                            memoryProbe: () -> com.choplab.jvm.separation.SeparationMemory) = shared.createFourStemWorker(factory, memoryProbe)

    suspend fun flushAutosave() = shared.flushAutosave()
    suspend fun importAudio(path: Path): ActionResult = studio.dispatch(Action.Import(files.register(path)))
    suspend fun openProject(path: Path): ActionResult = studio.dispatch(Action.Open(files.register(path)))
    suspend fun saveProject(path: Path): ActionResult = studio.dispatch(Action.Save(files.register(path)))
    suspend fun exportPattern(path: Path, bits: Int = 24, frames: Int? = null): ActionResult {
        val project = studio.document.value.project
        val pattern = project.patterns.first { it.id == studio.selection.value.patternId }
        return studio.dispatch(Action.Export(ExportRequest(files.register(path), frames ?: patternFrames(project, pattern), bits = bits)))
    }
    fun practiceRenderer() = shared.practiceRenderer()
    suspend fun loadPeaks(asset: Asset, maximumBuckets: Int = 512): List<Float> = shared.loadPeaks(asset, maximumBuckets)
    suspend fun prepareDrumKit(kitId: String): List<Asset> = shared.prepareDrumKit(kitId)
    fun pitchRenderer(): VocalPitchRenderer = shared.pitchRenderer()
    fun coachAnalyzer() = shared.coachAnalyzer()
    suspend fun analyseSource(asset: Asset, range: com.choplab.core.model.FrameRange) = shared.analyseSource(asset, range)
    fun stretchRenderer(): com.choplab.jvm.BeatStretchRenderer = shared.stretchRenderer()
    suspend fun renderPad(pad: com.choplab.core.model.Pad, source: Asset): Asset = shared.renderPad(pad, source)
    suspend fun renderPerformance(pad: com.choplab.core.model.Pad, source: Asset, releaseAt: Int?, limitFrames: Int, stopAt: Int? = null): Asset =
        shared.renderPerformance(pad, source, releaseAt, limitFrames, stopAt)
    suspend fun createLoopOverdub(startFrame: Long, frames: Int, grid: IntArray, routes: List<com.choplab.engine.LoopOverdubRoute>) = shared.createLoopOverdub(startFrame, frames, grid, routes)
    suspend fun renderNoteRepeat(pad: com.choplab.core.model.Pad, source: Asset, tempo: com.choplab.engine.Tempo, ticks: Int,
                                 releaseAt: Int, limitFrames: Int, stopAt: Int? = null): Asset =
        shared.renderNoteRepeat(pad, source, tempo, ticks, releaseAt, limitFrames, stopAt)

    /** Caller owns and closes the job; the captured source is verified again on its worker. */
    internal fun separation(source: Asset, library: Path, title: String): NextSeparation = NextSeparation(
        library, ::validateLibraryFile, load = { cancelled ->
            val path = assets.verifiedPath(source, cancelled)
            if (source.extension == "wav") java.nio.file.Files.newInputStream(path).use { WavCodec.read(it) }
            else decoder.decode(path, source.hash, cancelled)
        }, render = { audio, output, progress, cancelled ->
            val model = com.choplab.desktop.separation.defaultSeparatorModelStore().ensure({ progress(it * .15f) }, cancelled).toPath()
            NextDrumSeparation.renderWithModel(audio, output, model, { progress(.15f + it * .85f) }, cancelled)
        }, title = title,
        initialDownloadBytes = if (com.choplab.desktop.separation.defaultSeparatorModelStore().isInstalled()) 0
            else com.choplab.sampler.separation.SeparatorSpec.MODEL_BYTES)

    private val shutdownLock = Mutex()
    private var closed = false

    /** [flush] is false only after the user chose to close without the final autosave. A take still recording is sealed for explicit recovery. */
    suspend fun shutdown(flush: Boolean = true) = withContext(NonCancellable) {
        shutdownLock.withLock {
            if (closed) return@withLock
            closed = true
            try {
                macAudio?.cancelOpening()
                try { systemAudio?.close() } finally {
                    try { voice.close() } finally {
                        try { shared.shutdown(flush) } finally { windowsAudio?.close() }
                    }
                }
            } finally { profileLease.close() }
            Unit
        }
    }
    override fun close() = runBlocking { shutdown() }

    companion object {
        fun create(directory: Path, sinkFactory: (() -> AudioSink)? = null, microphone: (suspend () -> MicInput?)? = null): NextBackend {
            val windows = if (sinkFactory == null && System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) NextWindowsAudio() else null
            val mac = if (sinkFactory == null && com.choplab.desktop.isMacOsHost()) NextMacAudio() else null
            return createWithRoutes(directory, sinkFactory, microphone, windows, mac)
        }

        internal fun createWithRoutes(directory: Path, sinkFactory: (() -> AudioSink)? = null,
            microphone: (suspend () -> MicInput?)? = null, windows: NextWindowsAudio? = null, mac: NextMacAudio? = null): NextBackend {
            val lease = try { NextProfileLease.acquire(directory) } catch (failure: Throwable) {
                try { windows?.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                throw failure
            }
            return try {
                openProfile(directory, lease, sinkFactory, microphone, windows, mac)
            } catch (failure: Throwable) {
                try { windows?.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                try { lease.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                throw failure
            }
        }

        private fun openProfile(directory: Path, lease: NextProfileLease, sinkFactory: (() -> AudioSink)?,
            microphone: (suspend () -> MicInput?)?, windows: NextWindowsAudio?, mac: NextMacAudio?): NextBackend {
            val files = NextFileLocations()
            val decoder = DesktopOriginalAudioDecoder()
            val shared = EditorBackend.create(directory,
                engine = { compiler -> JavaSoundEnginePort(compiler, sinkFactory ?: windows?.let { it::openOutput } ?: mac?.let { it::openOutput } ?: { JavaSoundSink.open() }) },
                files = { assets, compiler ->
                    val original = OriginalAudioImportPort(assets, files::resolve, decoder)
                    val named = object : ImportPort {
                        override suspend fun import(location: Location): Asset = original.import(location).let { asset ->
                            require(files.expectedHash(location)?.let { it == asset.hash } != false) { "Library audio changed after selection" }
                            files.title(location)?.let { asset.copy(name = it) } ?: asset
                        }
                    }
                    HostFileServices(named,
                        FileProjectPort(assets, files::resolve), WavExportPort(compiler, files::resolve), FileStemExportPort(compiler, files::resolve))
                }, decoder = decoder)
            val voice = try { VoiceTakes(shared.assets, directory.resolve("voice-scratch"), durableTakes = true,
                recoveredProject = shared.studio.document.value.project, recoveredRevision = shared.studio.document.value.revision, cancelNativeOpening = { mac?.cancelOpening() },
                microphone = microphone ?: { when { windows != null -> windows.openMicrophone(); mac != null -> mac.openMicrophone(); else -> JavaSoundMicInput.open() } }) }
                catch (failure: Throwable) {
                    try { runBlocking { shared.shutdown(flush = false) } } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                    throw failure
                }
            val system = try { when {
                windows != null -> NextWasapiSystemAudioCapture(shared.assets, directory.resolve("system-scratch"), windows, shared::flushAutosave, shared.studio.document.value.project, shared.studio.document.value.revision)
                com.choplab.desktop.isMacOsHost() -> NextSystemAudioCapture(shared.assets, directory.resolve("system-scratch"), shared::flushAutosave, shared.studio.document.value.project, shared.studio.document.value.revision)
                else -> null
            } } catch (failure: Throwable) {
                try { runBlocking { voice.close() } } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                try { runBlocking { shared.shutdown(flush = false) } } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                throw failure
            }
            return NextBackend(shared, files, voice, system, decoder, lease, windows, mac)
        }

        fun patternFrames(project: Project, pattern: Pattern): Int = EditorBackend.patternFrames(project, pattern)
    }
}
