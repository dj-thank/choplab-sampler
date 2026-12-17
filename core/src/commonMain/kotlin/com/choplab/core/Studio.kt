package com.choplab.core

import com.choplab.core.edit.*
import com.choplab.core.model.Project
import com.choplab.engine.EngineCommand
import com.choplab.engine.EngineProgram
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

data class DocumentState(val project: Project, val revision: Long, val canUndo: Boolean = false, val canRedo: Boolean = false, val savedRevision: Long? = null, val audiblePending: Boolean = true, val undoSourceHash: String? = null, val redoSourceHash: String? = null,
                         /** A recovered PAD bank has not yet been acknowledged by this fresh engine. */
                         val padAudioPending: Boolean = false)
data class SelectionState(val padId: Int = 0, val patternId: String = "pattern-1", val slice: Int? = null,
                          val playbackTarget: PlaybackTarget = PlaybackTarget.Pattern(patternId))
data class WorkState(val jobId: Long? = null, val operation: Operation? = null, val basedOnRevision: Long? = null, val preparationId: Long? = null,
                     val stemProgress: StemExportProgress? = null)

sealed interface Action {
    data class Edit(val intent: Intent, val expectedRevision: Long? = null) : Action {
        init { require(expectedRevision == null || expectedRevision >= 0) }
    }
    data object Undo : Action
    data object Redo : Action
    data class SelectPad(val id: Int) : Action
    data class SelectPattern(val id: String) : Action
    data class SelectPlaybackTarget(val target: PlaybackTarget) : Action
    data class SelectSlice(val index: Int?) : Action
    data class Import(val location: Location, val expectedRevision: Long? = null) : Action {
        init { require(expectedRevision == null || expectedRevision >= 0) }
    }
    data class Open(val location: Location, val expectedRevision: Long? = null) : Action { init { require(expectedRevision == null || expectedRevision >= 0) } }
    data class New(val project: Project = Project(), val expectedRevision: Long? = null) : Action { init { require(expectedRevision == null || expectedRevision >= 0) } }
    data class Save(val location: Location) : Action
    data class Export(val request: ExportRequest, val target: PlaybackTarget? = null) : Action
    data class ExportStems(val request: StemExportRequest, val target: PlaybackTarget? = null) : Action
    data object CancelWork : Action
    /** A transport stop interrupts loading and preparation, never a file the user asked us to write. */
    data object InterruptPlaybackWork : Action
    data class CancelExport(val jobId: Long) : Action
    data class Trigger(val padId: Int, val velocity: Float = 1f) : Action
    data class StartLoopOverdub(val take: com.choplab.engine.LoopOverdub) : Action
    data class StartNoteRepeat(val padId: Int, val ticks: Int, val durationFrames: Int? = null) : Action
    data class Release(val padId: Int) : Action
    /**
     * A PAD scratched by hand: taken at [sourceFrame] (its asset's frames at 48 kHz), then moved to absolute positions
     * over given output frames, with a cut fader, and let go. Its own loop waits meanwhile; the song plays on.
     */
    data class ScratchStart(val padId: Int, val sourceFrame: Double) : Action { init { require(padId in 0..127 && sourceFrame.isFinite()) } }
    data class ScratchMove(val sourceFrame: Double, val durationFrames: Int) : Action {
        init { require(sourceFrame.isFinite() && durationFrames in 1..48_000) }
    }
    data class ScratchCut(val gain: Float) : Action { init { require(gain.isFinite() && gain in 0f..1f) } }
    data object ScratchEnd : Action
    data object Play : Action
    data object Pause : Action
    data object Resume : Action
    data class SetMetronome(val enabled: Boolean) : Action
    data class CountInAndResume(val bars: Int) : Action { init { require(bars in 0..2) } }
    data class Seek(val sequenceFrame: Long) : Action { init { require(sequenceFrame in 0..com.choplab.core.model.ProjectLimits.MAX_TIMELINE_FRAMES) } }
    data object Stop : Action
    /** Stops the sound like [Stop] but lets an edit, import or open that is still preparing finish: for a host going quiet. */
    data object Silence : Action
    data object RefreshTransport : Action
    data object Close : Action
}
data class ActionResult(val accepted: Boolean, val notice: Notice? = null)

/**
 * One actor owns edits, selection, jobs and engine command production. Hosts never write flows.
 * Worker completions carry job, project-generation and revision fences; cancellation need not cooperate.
 */
class Studio(scope: CoroutineScope, private val services: Services, initial: Project = Project(), initialRevision: Long = 0,
             private val preparationDispatcher: CoroutineDispatcher = Dispatchers.Default,
             restorePadAudio: Boolean = false) {
    private val session = EditSession(initial, initialRevision)
    private val ownerJob = SupervisorJob(scope.coroutineContext[Job])
    private val ownedScope = CoroutineScope(scope.coroutineContext + ownerJob)
    private val mailbox = Channel<Message>(64, onUndeliveredElement = { message ->
        if (message is Message.Prepared) message.result.getOrNull()?.releasePreparation()
    })
    private val _document = MutableStateFlow(DocumentState(initial, initialRevision,
        padAudioPending = restorePadAudio && initial.pads.any { it.assetHash != null }))
    private val _selection = MutableStateFlow(SelectionState(patternId = initial.patterns.first().id))
    private val _work = MutableStateFlow(WorkState())
    private val _transport = MutableStateFlow(TransportState())
    private val _notices = MutableSharedFlow<Notice>(extraBufferCapacity = 32)
    private val _announcements = MutableSharedFlow<Notice>(extraBufferCapacity = 32)
    val document: StateFlow<DocumentState> = _document.asStateFlow()
    val selection: StateFlow<SelectionState> = _selection.asStateFlow()
    val work: StateFlow<WorkState> = _work.asStateFlow()
    val transport: StateFlow<TransportState> = _transport.asStateFlow()
    /** Full diagnostic stream, including replies already delivered through [dispatchForResult]. */
    val notices: SharedFlow<Notice> = _notices.asSharedFlow()
    /** Host notices and asynchronous completions, without duplicate replies handled by the editor. */
    val announcements: SharedFlow<Notice> = _announcements.asSharedFlow()
    private var worker: Job? = null
    private var preparation: Preparation? = null
    private var generation = 0L
    private var nextJob = 0L
    private var orderId = 0L
    private var commandFrame = 0L
    private var closed = false

    /** RESCUE opens a new, unsaved document built from an earlier app's file. */
    private enum class Purpose { EDIT, NEW, OPEN, RESCUE, IMPORT, SELECT }
    private val Purpose.fileOperation: Operation?
        get() = when (this) {
            Purpose.IMPORT -> Operation.IMPORT
            Purpose.OPEN, Purpose.RESCUE -> Operation.OPEN
            else -> null
        }
    private class Preparation(
        val id: Long, val generation: Long, val revision: Long, val plan: EditPlan?,
        val pattern: String, val target: PlaybackTarget, val purpose: Purpose, val request: Message.Request?, val workJobId: Long?,
        val rescued: Notice.Rescued? = null,
    ) { lateinit var job: Job }

    private sealed interface Message {
        data class Request(val action: Action, val answer: CompletableDeferred<ActionResult>, val handlesReply: Boolean) : Message
        data class Complete(val id: Long, val generation: Long, val revision: Long, val operation: Operation, val result: Result<Any>) : Message
        data class Prepared(val id: Long, val generation: Long, val revision: Long, val result: Result<EngineProgram>) : Message
        data class CancelRequest(val answer: CompletableDeferred<ActionResult>) : Message
        data class StemProgress(val id: Long, val progress: StemExportProgress) : Message
    }
    init {
        // Set work before exposing a recovered project. The actor stays responsive to Stop,
        // Close and project replacement while the preparation dispatcher loads the PCM.
        ownedScope.launch(start = if (_document.value.padAudioPending) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT) {
            try {
                if (_document.value.padAudioPending) begin(null, null, Purpose.SELECT)
                for (message in mailbox) when (message) {
                    is Message.Request -> {
                        if (message.answer.isCancelled) continue
                        val result = try {
                            if (_document.value.padAudioPending && message.action.needsPadAudio()) {
                                rejected(if (preparation != null) Rejection.BUSY else Rejection.ENGINE_REFUSED)
                            } else handle(message.action, message)
                        }
                        catch (cancel: CancellationException) { message.answer.cancel(cancel); throw cancel }
                        catch (_: IllegalArgumentException) { rejected(Rejection.INVALID_INPUT) }
                        catch (_: Exception) { failed(Operation.EDIT) }
                        if (result != null) deliver(message, result)
                        if (closed) break
                    }
                    is Message.Complete -> try { complete(message) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) {
                            if (_work.value.jobId == message.id) _work.value = _work.value.copy(jobId = null, operation = null, basedOnRevision = null, stemProgress = null)
                            notice(Notice.Failed(message.operation))
                        }
                    is Message.Prepared -> prepared(message)
                    is Message.StemProgress -> if (_work.value.jobId == message.id)
                        _work.value = _work.value.copy(stemProgress = message.progress)
                    is Message.CancelRequest -> if (preparation?.request?.answer === message.answer) cancelPreparation()
                }
            } finally {
                closed = true
                worker?.cancel()
                cancelPreparation()
                mailbox.close()
                while (true) {
                    val pending = mailbox.tryReceive().getOrNull() ?: break
                    if (pending is Message.Request) pending.answer.complete(ActionResult(false, Notice.Rejected(Rejection.CLOSED)))
                    if (pending is Message.Prepared) pending.result.getOrNull()?.releasePreparation()
                }
                ownerJob.cancel()
            }
        }
    }
    suspend fun dispatch(action: Action): ActionResult = request(action, handlesReply = false)

    /** This caller owns the returned status. It still receives any later file operation via [announcements]. */
    suspend fun dispatchForResult(action: Action): ActionResult = request(action, handlesReply = true)

    private suspend fun request(action: Action, handlesReply: Boolean): ActionResult {
        val answer = CompletableDeferred<ActionResult>(currentCoroutineContext()[Job])
        try { mailbox.send(Message.Request(action, answer, handlesReply)) }
        catch (_: kotlinx.coroutines.channels.ClosedSendChannelException) {
            val result = ActionResult(false, Notice.Rejected(Rejection.CLOSED)); answer.complete(result); return result
        }
        return try { answer.await() } catch (cancel: CancellationException) {
            mailbox.trySend(Message.CancelRequest(answer)); throw cancel
        }
    }

    private fun Action.needsPadAudio() = when (this) {
        is Action.Trigger, is Action.StartNoteRepeat, is Action.ScratchStart, is Action.StartLoopOverdub,
        Action.Play, Action.Resume, is Action.CountInAndResume -> true
        else -> false
    }

    private suspend fun handle(action: Action, request: Message.Request): ActionResult? = when (action) {
        is Action.Edit -> if (action.expectedRevision != null && action.expectedRevision != session.revision)
            ActionResult(false, Notice.StaleCompletion)
            else { beforeEdit(); begin(session.plan(action.intent), request) }
        Action.Undo -> { beforeEdit(); val plan = session.planUndo(); if (plan == null) rejected(Rejection.NO_HISTORY) else begin(plan, request) }
        Action.Redo -> { beforeEdit(); val plan = session.planRedo(); if (plan == null) rejected(Rejection.NO_HISTORY) else begin(plan, request) }
        is Action.SelectPad -> { require(action.id in 0..127); session.breakCoalescing(); _selection.value = _selection.value.copy(padId = action.id); ActionResult(true) }
        is Action.SelectSlice -> { require(action.index == null || action.index in requireNotNull(session.project.source).slices().indices); _selection.value = _selection.value.copy(slice = action.index); ActionResult(true) }
        is Action.SelectPattern -> {
            require(session.project.patterns.any { it.id == action.id })
            beforeEdit()
            begin(null, request, Purpose.SELECT, PlaybackTarget.Pattern(action.id))
        }
        is Action.SelectPlaybackTarget -> {
            validateTarget(session.project, action.target)
            beforeEdit()
            begin(null, request, Purpose.SELECT, action.target)
        }
        is Action.Import -> if (action.expectedRevision != null && action.expectedRevision != session.revision)
            ActionResult(false, Notice.StaleCompletion)
            else start(Operation.IMPORT) { services.importer.import(action.location).also { require(services.assets.containsVerified(it)) } }
        is Action.Open -> if (action.expectedRevision != null && action.expectedRevision != session.revision)
            ActionResult(false, Notice.StaleCompletion)
            else {
            cancelAllWork()
            start(Operation.OPEN) { services.projects.openDocument(action.location) }
        }
        is Action.New -> if (action.expectedRevision != null && action.expectedRevision != session.revision)
            ActionResult(false, Notice.StaleCompletion)
            else {
            cancelAllWork()
            begin(session.planReplace(action.project), request, Purpose.NEW)
        }
        is Action.Save -> {
            val project = session.project; val revision = session.revision
            start(Operation.SAVE) { services.projects.save(project, revision, action.location); Unit }
        }
        is Action.Export -> {
            val project = session.project; val target = action.target ?: _selection.value.playbackTarget
            validateTarget(project, target)
            start(Operation.EXPORT) { services.exporter.export(project, target, action.request) }
        }
        is Action.ExportStems -> {
            val exporter = requireNotNull(services.stems) { "This host cannot export stems" }
            val project = session.project; val target = action.target ?: _selection.value.playbackTarget
            validateTarget(project, target)
            start(Operation.EXPORT) { id ->
                var previous: StemExportProgress? = null
                exporter.export(project, target, action.request) { progress ->
                    val last = previous
                    if (last == null || last.phase != progress.phase || last.completedStems != progress.completedStems ||
                        progress.renderedFrames / 48_000 != last.renderedFrames / 48_000) {
                        previous = progress
                        mailbox.trySend(Message.StemProgress(id, progress))
                    }
                }
            }
        }
        Action.CancelWork -> cancelWithNotice()
        Action.InterruptPlaybackWork -> when (_work.value.operation) {
            Operation.SAVE, Operation.EXPORT -> { cancelPreparation(); ActionResult(true) }
            else -> cancelWithNotice()
        }
        is Action.CancelExport -> {
            val work = _work.value
            if (work.operation == Operation.EXPORT && work.jobId == action.jobId) cancelWithNotice()
            else ActionResult(false)
        }
        is Action.Trigger -> {
            require(action.padId in 0..127 && session.project.pads[action.padId].assetHash != null)
            playback { frame, id -> EngineCommand.Trigger(frame, id, action.padId, action.velocity) }
        }
        is Action.StartLoopOverdub -> playback { frame, id -> EngineCommand.StartLoopOverdub(frame, id, action.take) }
        is Action.StartNoteRepeat -> {
            require(action.padId in 0..127 && session.project.pads[action.padId].assetHash != null)
            playback { frame, id -> EngineCommand.StartNoteRepeat(frame, id, action.padId, action.ticks, action.durationFrames) }
        }
        is Action.ScratchStart -> {
            require(session.project.pads[action.padId].assetHash != null)
            playback { frame, id -> EngineCommand.ScratchStart(frame, id, action.padId, action.sourceFrame) }
        }
        is Action.ScratchMove -> quietly { frame, id -> EngineCommand.ScratchPosition(frame, id, action.sourceFrame, action.durationFrames) }
        is Action.ScratchCut -> quietly { frame, id -> EngineCommand.ScratchCut(frame, id, action.gain) }
        Action.ScratchEnd -> playback { frame, id -> EngineCommand.ScratchEnd(frame, id) }
        is Action.Release -> playback { frame, id -> EngineCommand.Release(frame, id, action.padId) }
        Action.Play -> playback { frame, id -> EngineCommand.StartSequence(frame, id) }
        Action.Pause -> playback { frame, id -> EngineCommand.Pause(frame, id) }
        is Action.SetMetronome -> playback { frame, id -> EngineCommand.SetMetronome(frame, id, action.enabled) }
        is Action.CountInAndResume -> playback { frame, id -> EngineCommand.CountInAndResume(frame, id, action.bars) }
        Action.Resume -> playback { frame, id -> EngineCommand.Resume(frame, id) }
        is Action.Seek -> playback { frame, id -> EngineCommand.Seek(frame, id, action.sequenceFrame) }
        Action.Stop -> { cancelPreparation(); playback { frame, id -> EngineCommand.Stop(frame, id) } }
        Action.Silence -> playback { frame, id -> EngineCommand.Stop(frame, id) }
        Action.RefreshTransport -> { _transport.value = services.engine.snapshot(); ActionResult(true) }
        Action.Close -> {
            cancelAllWork()
            val stopped = apply { frame, id -> EngineCommand.Stop(frame, id) }
            if (!stopped) rejected(Rejection.ENGINE_REFUSED) else {
                closed = true; ActionResult(true)
            }
        }
    }

    private fun beforeEdit() {
        cancelPreparation()
        if (_work.value.operation == Operation.IMPORT || _work.value.operation == Operation.OPEN) {
            worker?.cancel(); worker = null; _work.value = WorkState()
        }
    }

    /** Returns null while dispatch waits; the actor remains available for Stop, Cancel and replacement. */
    private suspend fun begin(plan: EditPlan?, request: Message.Request?, purpose: Purpose = Purpose.EDIT,
                              selectedTarget: PlaybackTarget? = null, originJobId: Long? = null, rescued: Notice.Rescued? = null): ActionResult? {
        val project = plan?.project ?: session.project
        val target = selectedTarget ?: normalizeTarget(project, _selection.value.playbackTarget, purpose == Purpose.NEW || purpose == Purpose.OPEN || purpose == Purpose.RESCUE)
        val pattern = (target as? PlaybackTarget.Pattern)?.id ?: _selection.value.patternId.takeIf { id -> project.patterns.any { it.id == id } } ?: project.patterns.first().id
        if (plan != null && plan.effects.isEmpty()) return commitPrepared(plan, pattern, target, null, purpose)
        check(nextJob < Long.MAX_VALUE)
        val id = ++nextJob
        val ownsWork = originJobId ?: id.takeIf { _work.value.jobId == null }
        val pending = Preparation(id, generation, session.revision, plan, pattern, target, purpose, request, ownsWork, rescued)
        preparation = pending
        _work.value = if (_work.value.jobId == null) WorkState(id, Operation.EDIT, session.revision, id) else _work.value.copy(preparationId = id)
        pending.job = ownedScope.launch(preparationDispatcher) {
            val result = try { Result.success(services.engine.prepare(project, target, plan?.revision ?: pending.revision)) }
            catch (cancel: CancellationException) { if (!isActive) return@launch else Result.failure(cancel) }
            catch (failure: Exception) { Result.failure(failure) }
            try { mailbox.send(Message.Prepared(id, pending.generation, pending.revision, result)) }
            catch (failure: Throwable) { result.getOrNull()?.releasePreparation(); throw failure }
        }
        return null
    }

    private suspend fun prepared(message: Message.Prepared) {
        try {
            val pending = preparation
            if (pending == null || pending.id != message.id) return
            if (pending.request?.answer?.isCancelled == true || message.generation != generation || message.revision != session.revision) {
                cancelPreparation(); notice(Notice.StaleCompletion); return
            }
            preparation = null
            val result = try {
                if (message.result.isFailure) {
                    pending.plan?.let(session::cancel); failed(Operation.EDIT)
                } else commitPrepared(pending.plan, pending.pattern, pending.target, message.result.getOrThrow(), pending.purpose)
            } catch (cancel: CancellationException) { pending.request?.answer?.cancel(cancel); throw cancel }
            catch (_: Exception) { failed(Operation.EDIT) }
            clearPreparationWork(pending)
            val fileOperation = pending.purpose.fileOperation
            if (!result.accepted && fileOperation != null) notice(Notice.Failed(fileOperation))
            else deliver(pending.request, result)
            if (result.accepted && pending.purpose == Purpose.IMPORT) notice(Notice.Completed(Operation.IMPORT))
            if (result.accepted && pending.purpose == Purpose.OPEN) notice(Notice.Completed(Operation.OPEN))
            if (result.accepted && pending.purpose == Purpose.RESCUE) notice(requireNotNull(pending.rescued))
        } finally { message.result.getOrNull()?.releasePreparation() }
    }

    private suspend fun commitPrepared(plan: EditPlan?, pattern: String, target: PlaybackTarget, program: EngineProgram?, purpose: Purpose): ActionResult {
        if (plan == null) {
            return if (apply { frame, id -> EngineCommand.SwapProgram(frame, id, requireNotNull(program)) }) {
                session.breakCoalescing()
                _selection.value = _selection.value.copy(patternId = pattern, playbackTarget = target)
                if (_document.value.padAudioPending) {
                    _transport.value = services.engine.snapshot()
                    _document.value = _document.value.copy(padAudioPending = false, audiblePending = !_transport.value.outputAttached)
                }
                ActionResult(true)
            } else rejected(Rejection.ENGINE_REFUSED)
        }
        try {
            for ((index, effect) in plan.effects.withIndex()) {
                val success = when (effect) {
                    is Effect.StopPads -> {
                        var accepted = true
                        for (pad in effect.ids) if (!apply { frame, id -> EngineCommand.Release(frame, id, pad) }) { accepted = false; break }
                        accepted
                    }
                    Effect.PublishProject -> apply { frame, id -> EngineCommand.SwapProgram(frame, id, requireNotNull(program)) }
                }
                if (!success) { session.cancel(plan); _transport.value = services.engine.snapshot(); return rejected(Rejection.ENGINE_REFUSED) }
                session.acknowledge(plan, index)
            }
            session.commit(plan)
            _selection.value = _selection.value.copy(patternId = pattern, playbackTarget = target, slice = _selection.value.slice?.takeIf { it in (session.project.source?.slices()?.indices ?: IntRange.EMPTY) })
            publishDocument(program != null)
            if (purpose == Purpose.NEW || purpose == Purpose.OPEN || purpose == Purpose.RESCUE) {
                check(generation < Long.MAX_VALUE); generation++
                // A rescued document is new: saving must choose a file, never count the earlier app's file as saved.
                _document.value = _document.value.copy(savedRevision = if (purpose == Purpose.OPEN) session.revision else null)
            }
            _transport.value = services.engine.snapshot()
            return ActionResult(true)
        } catch (cancel: CancellationException) { session.cancel(plan); throw cancel }
        catch (_: Exception) { session.cancel(plan); return failed(Operation.EDIT) }
    }

    private fun cancelPreparation() {
        val pending = preparation ?: return
        preparation = null
        pending.job.cancel()
        pending.plan?.let(session::cancel)
        clearPreparationWork(pending)
        deliver(pending.request, ActionResult(false, Notice.Cancelled(pending.purpose.fileOperation ?: Operation.EDIT)))
    }
    private fun clearPreparationWork(pending: Preparation) {
        _work.value = if (_work.value.jobId == pending.workJobId) WorkState() else _work.value.copy(preparationId = null)
    }
    private fun cancelWithNotice(): ActionResult {
        val operation = _work.value.operation
        val preparingFile = preparation?.purpose?.fileOperation
        cancelAllWork()
        // A cancelled preparation already emitted the terminal notice for its own operation.
        operation?.takeIf { it != Operation.EDIT && it != preparingFile }?.let { notice(Notice.Cancelled(it)) }
        return ActionResult(true)
    }
    private fun cancelAllWork() { cancelPreparation(); worker?.cancel(); worker = null; _work.value = WorkState() }

    private fun validateTarget(project: Project, target: PlaybackTarget) {
        when (target) {
            is PlaybackTarget.Pattern -> require(project.patterns.any { it.id == target.id })
            is PlaybackTarget.Arrangement -> require(target.takeIds.all { id -> project.takes.any { it.id == id } })
        }
    }
    private fun normalizeTarget(project: Project, target: PlaybackTarget, replacing: Boolean): PlaybackTarget = when (target) {
        is PlaybackTarget.Pattern -> PlaybackTarget.Pattern(target.id.takeIf { id -> project.patterns.any { it.id == id } } ?: project.patterns.first().id)
        is PlaybackTarget.Arrangement -> PlaybackTarget.Arrangement(if (replacing) com.choplab.core.model.frozenListOf() else
            com.choplab.core.model.FrozenList.from(target.takeIds.filter { id -> project.takes.any { it.id == id } }), if (replacing) 0 else target.minimumFrames)
    }

    private fun start(operation: Operation, block: suspend (Long) -> Any): ActionResult {
        if (_work.value.jobId != null) return rejected(Rejection.BUSY)
        check(nextJob < Long.MAX_VALUE)
        val id = ++nextJob; val capturedGeneration = generation; val revision = session.revision
        _work.value = WorkState(id, operation, revision)
        worker = ownedScope.launch {
            val result = try { Result.success(block(id)) }
            catch (cancel: CancellationException) { if (!isActive) return@launch else Result.failure(cancel) }
            catch (failure: Exception) { Result.failure(failure) }
            mailbox.send(Message.Complete(id, capturedGeneration, revision, operation, result))
        }
        return ActionResult(true)
    }
    private suspend fun complete(message: Message.Complete) {
        if (_work.value.jobId != message.id) { notice(Notice.StaleCompletion); return }
        worker = null
        if (message.generation != generation || message.revision != session.revision) { _work.value = _work.value.copy(jobId = null, operation = null, basedOnRevision = null, stemProgress = null); notice(Notice.StaleCompletion); return }
        if (message.result.isFailure) { _work.value = _work.value.copy(jobId = null, operation = null, basedOnRevision = null, stemProgress = null); notice(Notice.Failed(message.operation)); return }
        when (message.operation) {
            Operation.IMPORT -> {
                cancelPreparation()
                val result = begin(session.plan(Intent.ImportAsset(message.result.getOrThrow() as com.choplab.core.model.Asset)), null, Purpose.IMPORT, originJobId = message.id)
                if (result != null) {
                    _work.value = WorkState()
                    notice(if (result.accepted) Notice.Completed(Operation.IMPORT) else Notice.Failed(Operation.IMPORT))
                }
            }
            Operation.OPEN -> {
                cancelPreparation()
                val opened = message.result.getOrThrow() as OpenedProject
                begin(session.planReplace(opened.project), null, if (opened.rescued == null) Purpose.OPEN else Purpose.RESCUE,
                    originJobId = message.id, rescued = opened.rescued)
            }
            else -> {
                _work.value = _work.value.copy(jobId = null, operation = null, basedOnRevision = null, stemProgress = null)
                if (message.operation == Operation.SAVE) _document.value = _document.value.copy(savedRevision = message.revision)
                notice(Notice.Completed(message.operation))
            }
        }
    }
    private suspend fun apply(command: (Long, Long) -> EngineCommand): Boolean {
        check(orderId < Long.MAX_VALUE)
        commandFrame = maxOf(commandFrame, services.engine.snapshot().frame)
        return withTimeoutOrNull(2_000) { services.engine.apply(command(commandFrame, ++orderId)) } ?: false
    }
    private suspend fun playback(command: (Long, Long) -> EngineCommand): ActionResult {
        val accepted = apply(command); _transport.value = services.engine.snapshot()
        return if (accepted) ActionResult(true) else rejected(Rejection.ENGINE_REFUSED)
    }
    /** A hand's scratch update: refused only once the scratch has ended in the engine, which the hand needs no notice of. */
    private suspend fun quietly(command: (Long, Long) -> EngineCommand): ActionResult {
        val accepted = apply(command); _transport.value = services.engine.snapshot()
        return ActionResult(accepted)
    }
    private fun publishDocument(publishedProgram: Boolean) {
        val previous = _document.value
        _document.value = DocumentState(session.project, session.revision, session.canUndo, session.canRedo,
            previous.savedRevision, !services.engine.snapshot().outputAttached, session.undoSourceHash, session.redoSourceHash,
            padAudioPending = previous.padAudioPending && !publishedProgram)
    }
    // Route each reply once at its origin. A Stop that interrupts preparation belongs to a
    // different request, so retain the original request through asynchronous preparation.
    private fun deliver(request: Message.Request?, result: ActionResult) {
        request?.answer?.complete(result)
        result.notice?.let { notice(it, request?.handlesReply == true) }
    }
    private fun notice(value: Notice, handled: Boolean = false) {
        _notices.tryEmit(value)
        if (!handled) _announcements.tryEmit(value)
    }
    private fun rejected(reason: Rejection) = ActionResult(false, Notice.Rejected(reason))
    private fun failed(operation: Operation) = ActionResult(false, Notice.Failed(operation))
}
