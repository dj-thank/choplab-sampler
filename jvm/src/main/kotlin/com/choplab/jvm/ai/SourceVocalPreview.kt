package com.choplab.jvm.ai

import com.choplab.core.Studio
import com.choplab.core.ai.PreviewOutput
import com.choplab.core.ai.PreviewPosition
import com.choplab.core.ai.SourcePreviewController
import com.choplab.jvm.*
import kotlinx.coroutines.CoroutineScope

class SourceVocalPreview(
    studio: Studio,
    engine: StreamingEnginePort,
    audition: SourceAuditionController,
    scope: CoroutineScope,
) : SourcePreviewController(
    studio, audition,
    PreviewOutput(
        changes = engine.status,
        session = engine::sourceOutputSession,
        faults = { engine.status.value.faults },
        position = { engine.originalPlayback().let { PreviewPosition(audition.nativeFrame(it), it.gain) } },
        playing = { (engine.originalPlaybackProbe() as? OriginalPlaybackProbe.Ready)?.playback?.playing },
    ),
    scope, supportsStretch = true,
) {
    constructor(backend: EditorBackend, scope: CoroutineScope) : this(backend.studio, backend.engine, backend.audition, scope)
}
