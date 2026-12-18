package com.choplab.core.ai

import com.choplab.core.Action
import com.choplab.core.Studio
import com.choplab.core.model.*
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Driver-specific observations. A missing playback sample is never evidence of completion. */
data class PreviewPosition(val frame: Long, val gain: Float)
class PreviewOutput(
    val changes: Flow<*>,
    val session: () -> Any?,
    val faults: () -> Long,
    val position: () -> PreviewPosition,
    val playing: () -> Boolean?,
)

/** The preview may use one existing SOURCE lane. Pass the original session through asynchronous PCM loads. */
interface SourcePreviewTransport {
    fun cancelPreparation()
    fun nativeFrame(): Long
    suspend fun pause(): Boolean
    suspend fun clear(): Boolean
    suspend fun pitch(semitones: Float): Boolean
    suspend fun originalGain(gain: Float): Boolean
    suspend fun play(asset: Asset, loop: Boolean = false, range: FrameRange? = null, expectedSession: Any? = null): Boolean
    suspend fun seek(asset: Asset, nativeFrame: Long, loop: Boolean = false, range: FrameRange? = null, expectedSession: Any? = null): Boolean
}

/** Shared control logic for JVM and iPad. No changes to document audio or render resources. */
@OptIn(ExperimentalAtomicApi::class)
open class SourcePreviewController(
    private val studio: Studio,
    private val audition: SourcePreviewTransport,
    private val output: PreviewOutput,
    scope: CoroutineScope,
    private val supportsStretch: Boolean,
) : VocalPreviewPort {
    private data class Saved(val projectId: String, val revision: Long, val source: Source?, val frame: Long, val gain: Float)
    private val owner = SupervisorJob(scope.coroutineContext[Job])
    private val jobs = CoroutineScope(scope.coroutineContext + owner)
    private val controls = Mutex()
    private val generation = AtomicLong(0)
    private val closed = AtomicBoolean(false)
    private val mutable = MutableStateFlow(VocalPreviewState())
    final override val state = mutable.asStateFlow()
    private var loading: Job? = null
    private var saved: Saved? = null
    // Access the claim and restore the saved SOURCE only under controls.
    private var ownedRevision: Long? = null
    private var ownedFaults = 0L
    private var ownedSession: Any? = null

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
            output.changes.collect {
                controls.withLock {
                    val preview = state.value
                    if (!preview.ownsSource) return@withLock
                    val route = output.session()
                    if (preview.phase == VocalPreviewPhase.FAILED) {
                        if (route != null) restoreLocked(preview.failure)
                    } else if (route == null || route !== ownedSession || ownedFaults != output.faults()) {
                        cancelLoad()
                        restoreLocked(TtsFailure(TtsProblem.FAILED))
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
                if (output.playing() == false) controls.withLock {
                    if (state.value !== playing || ownedRevision != studio.document.value.revision) return@withLock
                    // The replacement's silent first block is never a natural end on the old output.
                    val route = output.session() ?: return@withLock
                    val interrupted = ownedSession !== route || ownedFaults != output.faults()
                    restoreLocked(if (interrupted) TtsFailure(TtsProblem.FAILED) else null)
                }
                delay(25)
            }
        }
    }

    override suspend fun start(asset: Asset, expectedRevision: Long): TtsResult<Unit> = start(asset, expectedRevision, false, VocalPreviewOwner.GUIDE)

    override suspend fun start(asset: Asset, expectedRevision: Long, loop: Boolean, owner: VocalPreviewOwner): TtsResult<Unit> =
        startScoped(asset, expectedRevision, loop, owner, null)

    private fun acceptsCrop(owner: VocalPreviewOwner) = owner == VocalPreviewOwner.PITCH ||
        (supportsStretch && owner == VocalPreviewOwner.STRETCH)

    override suspend fun startRange(asset: Asset, range: FrameRange, expectedRevision: Long, owner: VocalPreviewOwner): TtsResult<Unit> =
        if (owner == VocalPreviewOwner.CHOP || acceptsCrop(owner)) startScoped(asset, expectedRevision, false, owner, range)
        else ttsFailure(TtsProblem.UNAVAILABLE)

    private suspend fun startScoped(asset: Asset, expectedRevision: Long, loop: Boolean, owner: VocalPreviewOwner, range: FrameRange?): TtsResult<Unit> = controls.withLock {
        currentCoroutineContext().ensureActive()
        if (closed.load()) return@withLock ttsFailure(TtsProblem.CLOSED)
        val document = studio.document.value
        if (document.revision != expectedRevision) return@withLock ttsFailure(TtsProblem.STALE_DOCUMENT)
        val project = document.project
        if (owner == VocalPreviewOwner.CHOP) {
            val source = project.source
            if (range == null || source?.assetHash != asset.hash || project.assets.none { it == asset } ||
                range.start < source.range.start || range.end > source.range.end) return@withLock ttsFailure(TtsProblem.INVALID_AUDIO)
        } else {
            val roleAllowed = asset.role == AssetRole.RENDERED || (acceptsCrop(owner) && asset.role == AssetRole.ORIGINAL)
            if ((range != null && (!acceptsCrop(owner) || range.end > asset.frames)) ||
                asset.sampleRate != 48_000 || asset.channels != 2 || !roleAllowed) return@withLock ttsFailure(TtsProblem.INVALID_AUDIO)
        }
        if (state.value.ownsSource && state.value.owner != owner) return@withLock ttsFailure(TtsProblem.BUSY)
        val session = output.session() ?: return@withLock ttsFailure(TtsProblem.UNAVAILABLE)
        val original = saved ?: output.position().let { Saved(project.id, document.revision, project.source, it.frame, it.gain) }
        if (session !== output.session()) return@withLock ttsFailure(TtsProblem.UNAVAILABLE)
        val token = cancelLoad()
        saved = original
        ownedSession = session
        ownedRevision = expectedRevision
        ownedFaults = output.faults()
        mutable.value = VocalPreviewState(VocalPreviewPhase.LOADING, true, asset.hash, originalFrame = original.frame, owner = owner)
        loading = jobs.launch {
            fun attached() = current(token, expectedRevision) && session === output.session()
            val ready = try {
                attached() && studio.dispatch(Action.Silence).accepted && attached() && audition.pause() &&
                    attached() && audition.pitch(0f) && attached() && audition.originalGain(1f) &&
                    attached() && audition.seek(asset, range?.start ?: 0, loop, range, session) &&
                    attached() && audition.play(asset, loop, range, session)
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                false
            } catch (_: Exception) { false }
            controls.withLock {
                if (current(token, expectedRevision)) {
                    if (ready && attached() && ownedFaults == output.faults()) {
                        mutable.value = mutable.value.copy(phase = VocalPreviewPhase.PLAYING)
                    } else restoreLocked(TtsFailure(TtsProblem.FAILED))
                }
            }
        }
        TtsResult.Success(Unit)
    }

    private fun current(token: Long, revision: Long) = !closed.load() && generation.load() == token && studio.document.value.revision == revision
    private fun cancelLoad(): Long {
        val token = generation.addAndFetch(1)
        loading?.cancel(); loading = null
        audition.cancelPreparation()
        return token
    }
    override fun requestStop() = requestStop(VocalPreviewOwner.GUIDE)
    override fun requestStop(owner: VocalPreviewOwner) {
        // Keep an older feature's queued cancellation from stopping a newer claim.
        val token = generation.load()
        if (controls.tryLock()) {
            val stopped = try { if (generation.load() == token && state.value.owner == owner) cancelLoad() else null }
                finally { controls.unlock() }
            if (stopped != null) jobs.launch { restoreStopped(stopped) }
        } else jobs.launch { stopOwned(owner, token) }
    }
    private suspend fun stopOwned(owner: VocalPreviewOwner, expected: Long? = null): TtsResult<Unit> {
        val token = controls.withLock {
            if (state.value.owner != owner || (expected != null && generation.load() != expected)) null else cancelLoad()
        } ?: return TtsResult.Success(Unit)
        return restoreStopped(token)
    }
    override suspend fun stop(owner: VocalPreviewOwner): TtsResult<Unit> = stopOwned(owner)
    override suspend fun stop(): TtsResult<Unit> = stop(VocalPreviewOwner.GUIDE)

    private suspend fun restoreStopped(token: Long): TtsResult<Unit> = controls.withLock {
        if (generation.load() == token) restoreLocked(null) else TtsResult.Success(Unit)
    }

    private suspend fun restoreLocked(reason: TtsFailure?): TtsResult<Unit> {
        val original = saved ?: return TtsResult.Success(Unit)
        ownedSession = null
        mutable.value = mutable.value.copy(phase = VocalPreviewPhase.RESTORING)
        val document = studio.document.value
        ownedRevision = document.revision
        val same = document.project.id == original.projectId && document.revision == original.revision && document.project.source == original.source
        val source = document.project.source
        val position = if (same) original.frame else source?.range?.start ?: 0L
        suspend fun restoreOn(session: Any): Boolean {
            fun currentOutput() = session === output.session() && studio.document.value.revision == document.revision
            return try {
                if (!currentOutput()) return false
                val paused = audition.pause()
                if (!currentOutput()) return false
                val reset = if (source == null) audition.clear() else {
                    val asset = document.project.asset(source.assetHash)
                    audition.seek(asset, position.coerceIn(0, asset.frames), expectedSession = session)
                }
                if (!currentOutput()) return false
                val key = audition.pitch((source?.pitchSemitones ?: 0.0).toFloat())
                if (!currentOutput()) return false
                val gain = audition.originalGain(original.gain)
                paused && reset && key && gain && currentOutput()
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                false
            } catch (_: Exception) { false }
        }
        // A replacement after Seek may accept pitch and gain with no source installed.
        // Retry once on a different attached route. A refusal on the same route stays visible.
        val first = output.session()
        val restored = (first != null && restoreOn(first)) ||
            output.session()?.let { it !== first && restoreOn(it) } == true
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
