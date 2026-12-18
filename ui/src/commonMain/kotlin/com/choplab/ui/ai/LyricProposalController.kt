package com.choplab.ui.ai

import com.choplab.core.DocumentState
import com.choplab.core.ai.*
import com.choplab.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

enum class LyricProposalPhase { IDLE, GENERATING, PREVIEW, APPLYING, APPLIED, FAILED, CLOSED }
data class LyricProposalState(
    val phase: LyricProposalPhase = LyricProposalPhase.IDLE,
    val proposal: LyricProposal? = null,
    val before: FrozenList<LyricLine> = frozenListOf(),
    val placed: FrozenList<LyricLine> = frozenListOf(),
    val structure: LyricStructure? = null,
    val usage: LyricUsage? = null,
    val modelVersion: String? = null,
    val failure: LyricAiFailure? = null,
    val retryRemainingSeconds: Long = 0,
    val admission: GoogleAdmissionState? = null,
) {
    override fun toString() = "LyricProposalState(phase=$phase)"
}

/** Host must apply through Studio's atomic Action.Edit(SetStructuredLyrics(lines, structure), expectedRevision) guard. */
fun interface LyricProposalApply {
    suspend fun replace(placement: StructuredLyricPlacement, expectedRevision: Long): Boolean
}

class LyricProposalController(
    private val document: StateFlow<DocumentState>,
    private val provider: LlmProvider,
    private val apply: LyricProposalApply,
    scope: CoroutineScope,
    private val admission: GoogleLyricDialog = GoogleLyricSession.unverified().openDialog(),
    private val clockMillis: () -> Long = defaultClock(),
) {
    private val owner = SupervisorJob(scope.coroutineContext[Job])
    private val jobs = CoroutineScope(scope.coroutineContext + owner)
    private val mutex = Mutex()
    private val mutable = MutableStateFlow(LyricProposalState(admission = admission.state.value))
    val state: StateFlow<LyricProposalState> = mutable.asStateFlow()
    val availability get() = admission.state.value.availability
    val admissionVersion get() = admission.state.value.version
    fun bindInputs(model: String, key: SessionApiKey?) = admission.bindInputs(model, key)
    private var generation = 0L
    private var basedOnRevision: Long? = null
    private var retryAt = 0L
    private var cooldown: Job? = null
    private val closing = MutableStateFlow(false)
    private val closed get() = closing.value
    @Volatile private var work: Job? = null
    @Volatile private var key: SessionApiKey? = null
    private var activeAttempt: GoogleLyricAttempt? = null

    init {
        jobs.launch { admission.state.collect { value -> mutex.withLock {
            if (!closed && activeAttempt?.isCurrent() == false &&
                state.value.phase in listOf(LyricProposalPhase.GENERATING, LyricProposalPhase.PREVIEW)) {
                generation++; work?.cancel(); key?.close(); key = null; basedOnRevision = null
                publish(LyricProposalState(phase = LyricProposalPhase.FAILED,
                    failure = LyricAiFailure(LyricAiProblem.SESSION_ADMISSION_REFUSED, costUnknown = true,
                        admissionProblem = GoogleAdmissionProblem.INPUT_CHANGED)))
            } else mutable.update { current ->
                if (closed) LyricProposalState(phase = LyricProposalPhase.CLOSED) else current.copy(admission = value)
            }
        } } }
        jobs.launch {
            document.collect { value -> mutex.withLock {
                if (!closed && basedOnRevision != null && value.revision != basedOnRevision &&
                    state.value.phase in listOf(LyricProposalPhase.GENERATING, LyricProposalPhase.PREVIEW)) {
                    generation++; work?.cancel(); key?.close(); key = null
                    publish(state.value.copy(phase = LyricProposalPhase.FAILED, proposal = null, placed = frozenListOf(),
                        failure = LyricAiFailure(LyricAiProblem.STALE_DOCUMENT, costUnknown = true)))
                }
            } }
        }
    }

    /** Exactly one explicit button press and consent authorizes one attempt. There is no background retry. */
    suspend fun generate(request: LyricRequest, sessionKey: SessionApiKey, startTick: Long, beatsPerLine: Int,
                         consent: Boolean, consentVersion: Long): Boolean = mutex.withLock {
        if (closed || state.value.phase == LyricProposalPhase.GENERATING || state.value.phase == LyricProposalPhase.APPLYING) {
            if (sessionKey !== key) sessionKey.close()
            return@withLock false
        }
        if (!consent) {
            sessionKey.close(); publish(state.value.copy(phase = LyricProposalPhase.FAILED,
                failure = LyricAiFailure(LyricAiProblem.CONSENT_REQUIRED))); return@withLock false
        }
        if (clockMillis() < retryAt) { sessionKey.close(); return@withLock false }
        if (startTick !in 0..ProjectLimits.MAX_TIMELINE_TICKS || beatsPerLine !in 1..16) {
            sessionKey.close(); publish(LyricProposalState(phase = LyricProposalPhase.FAILED,
                failure = LyricAiFailure(LyricAiProblem.INVALID_INPUT))); return@withLock false
        }
        val permission = admission.reserve(request, sessionKey, consentVersion)
        if (permission is GoogleAttemptDecision.Refused) {
            sessionKey.close()
            publish(state.value.copy(phase = LyricProposalPhase.FAILED, failure = LyricAiFailure(
                if (permission.problem == GoogleAdmissionProblem.UNVERIFIED) LyricAiProblem.PROVIDER_UNVERIFIED else LyricAiProblem.SESSION_ADMISSION_REFUSED,
                admissionProblem = permission.problem)))
            return@withLock false
        }
        permission as GoogleAttemptDecision.Allowed
        activeAttempt = permission.attempt
        val admittedRequest = request.forAttempt(permission.attempt)
        work?.cancel(); key?.close()
        key = sessionKey
        // Dialog/host close is synchronous and may win while this request is validating under the mutex.
        if (closed) { sessionKey.close(); key = null; return@withLock false }
        val token = ++generation
        val snapshot = document.value
        basedOnRevision = snapshot.revision
        publish(LyricProposalState(phase = LyricProposalPhase.GENERATING, before = snapshot.project.lyrics))
        work = jobs.launch {
            val result = try { provider.lyrics(admittedRequest, sessionKey) }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { LyricProviderResult.Failure(LyricAiFailure(LyricAiProblem.PROVIDER_REJECTED, costUnknown = true)) }
                finally { sessionKey.close() }
            mutex.withLock {
                if (closed || token != generation || document.value.revision != snapshot.revision) return@withLock
                key = null
                when (result) {
                    is LyricProviderResult.Success -> {
                        val placed = runCatching { result.proposal.placeStructured(startTick, beatsPerLine, "ai-${snapshot.revision}-$token") }.getOrNull()
                        if (placed == null) publish(state.value.copy(phase = LyricProposalPhase.FAILED,
                            failure = LyricAiFailure(LyricAiProblem.INVALID_RESPONSE, costUnknown = true)))
                        else publish(state.value.copy(phase = LyricProposalPhase.PREVIEW, proposal = result.proposal,
                            placed = placed.lines, structure = placed.structure, usage = result.usage, modelVersion = result.modelVersion))
                    }
                    is LyricProviderResult.Failure -> {
                        val seconds = result.failure.retryAfterSeconds ?: 0
                        retryAt = clockMillis() + seconds * 1_000
                        publish(state.value.copy(phase = LyricProposalPhase.FAILED, failure = result.failure, retryRemainingSeconds = seconds))
                        cooldown?.cancel()
                        val deadline = retryAt
                        if (seconds > 0) cooldown = jobs.launch timer@{
                            // A delayed first tick or a suspended host may have missed the entire
                            // interval. Publish zero before stopping so the button can be used again.
                            while (isActive) {
                                val millis = mutex.withLock {
                                    if (closed || deadline != retryAt) return@timer
                                    val remaining = (deadline - clockMillis()).coerceAtLeast(0)
                                    val display = (remaining + 999) / 1_000
                                    if (state.value.retryRemainingSeconds != display)
                                        publish(state.value.copy(retryRemainingSeconds = display))
                                    remaining
                                }
                                if (millis == 0L) break
                                delay(minOf(millis, 1_000L))
                            }
                        }
                    }
                }
            }
        }
        true
    }

    suspend fun applyPreview(): Boolean {
        val pending = mutex.withLock {
            if (closed || state.value.phase != LyricProposalPhase.PREVIEW) return false
            val revision = basedOnRevision ?: return false
            if (document.value.revision != revision) {
                publish(state.value.copy(phase = LyricProposalPhase.FAILED, proposal = null, placed = frozenListOf(),
                    failure = LyricAiFailure(LyricAiProblem.STALE_DOCUMENT))); return false
            }
            publish(state.value.copy(phase = LyricProposalPhase.APPLYING))
            Triple(generation, revision, StructuredLyricPlacement(state.value.placed, requireNotNull(state.value.structure)))
        }
        // The actor checks the revision again atomically; a change after the preview check is still refused.
        val operation = jobs.async { apply.replace(pending.third, pending.second) }
        work = operation
        val accepted = try { operation.await() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { false }
        return mutex.withLock {
            if (closed || generation != pending.first) return@withLock false
            basedOnRevision = null
            publish(state.value.copy(phase = if (accepted) LyricProposalPhase.APPLIED else LyricProposalPhase.FAILED,
                failure = if (accepted) null else LyricAiFailure(LyricAiProblem.APPLY_REJECTED)))
            accepted
        }
    }

    suspend fun cancel() = mutex.withLock {
        if (closed || state.value.phase == LyricProposalPhase.APPLYING) return@withLock
        val attempted = state.value.phase == LyricProposalPhase.GENERATING || state.value.proposal != null
        generation++; work?.cancel(); key?.close(); key = null; basedOnRevision = null
        publish(LyricProposalState(phase = LyricProposalPhase.FAILED,
            failure = LyricAiFailure(LyricAiProblem.CANCELLED, costUnknown = attempted),
            retryRemainingSeconds = ((retryAt - clockMillis()).coerceAtLeast(0) + 999) / 1_000))
    }

    /** Host/dialog lifetime owns the provider. Close cannot trigger an edit or retain the proposal/credentials. */
    fun close() {
        if (!closing.compareAndSet(false, true)) return
        admission.close()
        work?.cancel(); key?.close(); key = null
        try { provider.close() } finally {
            owner.cancel()
            mutable.value = LyricProposalState(phase = LyricProposalPhase.CLOSED)
        }
    }
    private fun publish(value: LyricProposalState) {
        mutable.update { if (closed) LyricProposalState(phase = LyricProposalPhase.CLOSED) else value.copy(admission = admission.state.value) }
    }
    private companion object {
        fun defaultClock(): () -> Long { val start = TimeSource.Monotonic.markNow(); return { start.elapsedNow().inWholeMilliseconds } }
    }
}
