package com.choplab.apple

import com.choplab.core.Studio
import com.choplab.core.ai.PreviewOutput
import com.choplab.core.ai.PreviewPosition
import com.choplab.core.ai.SourcePreviewController
import kotlinx.coroutines.CoroutineScope

internal class IosVocalPreview(
    studio: Studio,
    engine: IosEnginePort,
    audition: IosSourceAudition,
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
    scope, supportsStretch = false,
)
