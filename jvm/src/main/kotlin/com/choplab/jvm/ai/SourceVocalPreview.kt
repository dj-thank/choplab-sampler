package com.choplab.jvm.ai

import com.choplab.core.Action
import com.choplab.core.Studio
import com.choplab.core.ai.*
import com.choplab.core.model.*
import com.choplab.jvm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Uses the existing SOURCE lane; it does not reserve another render voice or change an audio document. */
class SourceVocalPreview(private val studio: Studio, private val engine: StreamingEnginePort,
                         private val audition: SourceAuditionController, scope: CoroutineScope) : VocalPreviewPort {
    constructor(backend: EditorBackend, scope: CoroutineScope) : this(backend.studio, backend.engine, backend.audition, scope)
    private data class Saved(val projectId: String, val revision: Long, val source: Source?, val frame: Long, val gain: Float)
    private val owner = SupervisorJob(scope.coroutineContext[Job])
    private val jobs = CoroutineScope(scope.coroutineContext + owner)
    private val controls = Mutex()
    private val generation = AtomicLong()
    private val closed = AtomicBoolean()
    private val mutable = MutableStateFlow(VocalPreviewState())
    override val state = mutable.asStateFlow()
    @Volatile private var loading: Job? = null
    private var saved: Saved? = null
    // Access the claim and restore the saved SOURCE only under controls.
    private var ownedRevision: Long? = null
    private var ownedFaults = 0L
    private var playingSession: Any? = null

    init {
        jobs.launch {
            studio.document.collect {
                controls.withLock {
                    val revision = ownedRevision
                    if (revision != null && revision != studio.document.value.revision) {
                        cancelLoad()
                        restoreLocked(TtsFailure(TtsProblem.STALE_DOCUMENT))
                    }
                }
            }
        }
        jobs.launch {
            engine.status.collect {
                controls.withLock {
                    val status = engine.status.value
                    val preview = state.value
                    if (!preview.ownsSource) return@withLock
                    if (status.faults != ownedFaults || status.phase == DriverPhase.EDITING_ONLY || status.phase == DriverPhase.CLOSED) {
                        ownedFaults = status.faults
                        cancelLoad()
                        restoreLocked(TtsFailure(TtsProblem.FAILED))
                    } else if (preview.phase == VocalPreviewPhase.FAILED && status.phase == DriverPhase.ATTACHED) {
                        restoreLocked(preview.failure)
                    }
                }
            }
        }
        jobs.launch {
            while (isActive) {
                // Sleep while idle. A delayed end of A must never restore SOURCE over B, even
                // if the two previews use the same owner, audio and initial play position.
                val playing = state.value.takeIf { it.phase == VocalPreviewPhase.PLAYING }
                    ?: state.first { it.phase == VocalPreviewPhase.PLAYING }
                when (val readout = engine.originalPlaybackProbe()) {
                    is OriginalPlaybackProbe.Ready -> if (!readout.playback.playing) controls.withLock {
                        if (state.value !== playing || ownedRevision != studio.document.value.revision) return@withLock
                        // A fast release/reattach can conflate both status events. The replacement
                        // engine's silent first block is never a natural end on the original route.
                        val route = engine.sourceOutputSession() ?: return@withLock
                        val interrupted = playingSession !== route || ownedFaults != engine.status.value.faults
                        restoreLocked(if (interrupted) TtsFailure(TtsProblem.FAILED) else null)
                    }
                    // Neither contention nor driver loss proves that the preview completed.
                    OriginalPlaybackProbe.Contended, OriginalPlaybackProbe.Unavailable -> Unit
                }
                delay(25)
            }
        }
    }

    override suspend fun start(asset: Asset, expectedRevision: Long): TtsResult<Unit> = start(asset, expectedRevision, false, VocalPreviewOwner.GUIDE)

    override suspend fun start(asset: Asset, expectedRevision: Long, loop: Boolean, owner: VocalPreviewOwner): TtsResult<Unit> =
        startScoped(asset, expectedRevision, loop, owner, null)

    override suspend fun startRange(asset: Asset, range: FrameRange, expectedRevision: Long, owner: VocalPreviewOwner): TtsResult<Unit> =
        if (owner == VocalPreviewOwner.CHOP || owner == VocalPreviewOwner.PITCH || owner == VocalPreviewOwner.STRETCH) startScoped(asset, expectedRevision, false, owner, range)
        else ttsFailure(TtsProblem.UNAVAILABLE)

    private suspend fun startScoped(asset: Asset, expectedRevision: Long, loop: Boolean, owner: VocalPreviewOwner, range: FrameRange?): TtsResult<Unit> = controls.withLock {
        currentCoroutineContext().ensureActive()
        if (closed.get()) return@withLock ttsFailure(TtsProblem.CLOSED)
        val document = studio.document.value
        if (document.revision != expectedRevision) return@withLock ttsFailure(TtsProblem.STALE_DOCUMENT)
        val project = document.project
        if (owner == VocalPreviewOwner.CHOP) {
            val source = project.source
            if (range == null || source?.assetHash != asset.hash || project.assets.none { it == asset } ||
                range.start < source.range.start || range.end > source.range.end) return@withLock ttsFailure(TtsProblem.INVALID_AUDIO)
        } else {
            val roleAllowed = asset.role == AssetRole.RENDERED || ((owner == VocalPreviewOwner.PITCH || owner == VocalPreviewOwner.STRETCH) && asset.role == AssetRole.ORIGINAL)
            if ((range != null && (owner !in setOf(VocalPreviewOwner.PITCH, VocalPreviewOwner.STRETCH) || range.end > asset.frames)) ||
                asset.sampleRate != 48_000 || asset.channels != 2 || !roleAllowed) return@withLock ttsFailure(TtsProblem.INVALID_AUDIO)
        }
        if (state.value.ownsSource && state.value.owner != owner) return@withLock ttsFailure(TtsProblem.BUSY)
        val token = cancelLoad()
        if (saved == null) {
            val original = engine.originalPlayback()
            saved = Saved(document.project.id, document.revision, document.project.source, audition.nativeFrame(original), original.gain)
        }
        ownedRevision = expectedRevision
        ownedFaults = engine.status.value.faults
        mutable.value = VocalPreviewState(VocalPreviewPhase.LOADING, true, asset.hash, originalFrame = requireNotNull(saved).frame, owner = owner)
        loading = jobs.launch {
            var session: Any? = null
            val ready = try {
                studio.dispatch(Action.Silence).accepted && current(token, expectedRevision) && audition.pause() &&
                    current(token, expectedRevision) && audition.pitch(0f) && audition.originalGain(1f) &&
                    current(token, expectedRevision) && audition.seek(asset, range?.start ?: 0, loop, range) &&
                    current(token, expectedRevision) && engine.sourceOutputSession()?.let { route ->
                        session = route
                        audition.play(asset, loop, range)
                    } == true
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { false }
            controls.withLock {
                if (current(token, expectedRevision)) {
                    val route = engine.sourceOutputSession()
                    if (ready && route != null && route === session && ownedFaults == engine.status.value.faults) {
                        playingSession = route
                        mutable.value = mutable.value.copy(phase = VocalPreviewPhase.PLAYING)
                    } else restoreLocked(TtsFailure(TtsProblem.FAILED))
                }
            }
        }
        TtsResult.Success(Unit)
    }

    private fun current(token: Long, revision: Long) = !closed.get() && generation.get() == token && studio.document.value.revision == revision
    private fun cancelLoad(): Long {
        val token = generation.incrementAndGet()
        loading?.cancel(); loading = null
        audition.cancelPreparation()
        return token
    }
    override fun requestStop() = requestStop(VocalPreviewOwner.GUIDE)
    override fun requestStop(owner: VocalPreviewOwner) {
        // Keep an older feature's queued cancellation from stopping a newer claim.
        val token = generation.get()
        if (controls.tryLock()) {
            val stopped = try { if (generation.get() == token && state.value.owner == owner) cancelLoad() else null }
                finally { controls.unlock() }
            if (stopped != null) jobs.launch { restoreStopped(stopped) }
        } else jobs.launch { stopOwned(owner, token) }
    }
    private suspend fun stopOwned(owner: VocalPreviewOwner, expected: Long? = null): TtsResult<Unit> {
        val token = controls.withLock {
            if (state.value.owner != owner || (expected != null && generation.get() != expected)) null else cancelLoad()
        } ?: return TtsResult.Success(Unit)
        return restoreStopped(token)
    }
    override suspend fun stop(owner: VocalPreviewOwner): TtsResult<Unit> = stopOwned(owner)
    override suspend fun stop(): TtsResult<Unit> = stop(VocalPreviewOwner.GUIDE)

    private suspend fun restoreStopped(token: Long): TtsResult<Unit> = controls.withLock {
        if (generation.get() == token) restoreLocked(null) else TtsResult.Success(Unit)
    }

    private suspend fun restoreLocked(reason: TtsFailure?): TtsResult<Unit> {
        val original = saved ?: return TtsResult.Success(Unit)
        playingSession = null
        mutable.value = mutable.value.copy(phase = VocalPreviewPhase.RESTORING)
        val document = studio.document.value
        ownedRevision = document.revision
        val same = document.project.id == original.projectId && document.revision == original.revision && document.project.source == original.source
        val source = document.project.source
        val restored = try {
            val paused = audition.pause()
            val position = if (same) original.frame else source?.range?.start ?: 0L
            val reset = if (source == null) audition.clear() else audition.seek(document.project.asset(source.assetHash), position.coerceIn(0, document.project.asset(source.assetHash).frames))
            val key = audition.pitch((source?.pitchSemitones ?: 0.0).toFloat())
            val gain = audition.originalGain(original.gain)
            paused && reset && key && gain && studio.document.value.revision == document.revision
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { false }
        return if (restored) {
            saved = null
            ownedRevision = null
            mutable.value = VocalPreviewState(if (reason == null) VocalPreviewPhase.IDLE else VocalPreviewPhase.FAILED, failure = reason)
            TtsResult.Success(Unit)
        } else {
            val failure = reason ?: TtsFailure(TtsProblem.FAILED)
            mutable.value = VocalPreviewState(VocalPreviewPhase.FAILED, true, failure = failure, originalFrame = original.frame, owner = mutable.value.owner)
            TtsResult.Failure(failure)
        }
    }
    override fun frame(): Long = if (state.value.phase == VocalPreviewPhase.PLAYING) audition.nativeFrame() else 0L
    override suspend fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { withContext(NonCancellable) { controls.withLock { cancelLoad(); restoreLocked(null) } } }
        finally { owner.cancel(); mutable.value = VocalPreviewState(VocalPreviewPhase.CLOSED) }
    }
}
