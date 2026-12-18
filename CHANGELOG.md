# Changelog

## Unreleased — 0.18.0

The current build number and compatibility floor are in [gradle.properties](gradle.properties).

- Keep the source volume visible at large text sizes. Draw the adjustment signs on light and dark controls, expose actual gain to screen readers and improve the contrast of save instructions.
- Preserve the original listening position and gain together during a preview, including when a control thread reads while the engine is publishing the next block.
- Discard late audio from a disconnected device. Reconnecting with the same format restores the original position and gain after an interrupted preview, with playback paused.
- Keep a replacement preview playing when the previous audio ends. Recheck current recording and save activity before auditioning a freshly trimmed clip or a tempo change.
- Verify the packaged Compose classes, native graphics library, CPU and Windows graphics dependency against the shipped files.
- Release Android audio sessions that finish opening after the user leaves the loading screen.
- Reject queued range edits after an intervening Undo and clear exact frame drafts when the source changes. Release cancelled PCM waiters on shutdown and stop reading stalled document streams.
- Preserve the final recording status after a retry. Report failed and cancelled project loads once, including failures during audio preparation.
- Restore the saved PAD sounds on launch without autoplay. Allow a retry after an interrupted load. Leave playing voices alone when only the source selection or markers change.
- Keep the CHOP range in sync after a quick Undo. Preserve the untouched native frame on long recordings and keep consecutive edits made before the first update arrives.
- Let Mac users retry an interrupted installation while preventing concurrent updates. Include recovery steps for older installers.
- Keep in-flight saves and exports alive across playback stops. Cancel only the selected export. Keep a complete PAD performance available for retry if an individual sound fails to render.
- Defer Back on Android during file output. Remove unused, empty picker documents when the provider confirms their size. Keep completed files if a later progress callback is cancelled.
- Share stereo resampling weights and the pitch filters’ startup window. Compare both paths with independent reference reads on the same machine.
- Keep silent mixer frames idle and use a binary search for the next clip boundary during offline export.
- Include the display refresh setting required by Compose on iPad. Check the generated plist and both app packages before launch.
- Run the unsigned iPad Simulator app on a separate Mac with a verified copy of the build. Give Android editor device tests an isolated workspace.
- Validate Mac bundle identity and deployment target before installation. Review the December Homebrew libraries and pin the Mac and Windows media helper.
- Keep a recording profile exclusive until the editor has closed its output. Reject control-only Mac audio ports and late microphone starts after cancellation.
- Keep unreadable autosave documents when rotating slots, and detect conflicts even when a generation number was reused.
- Block native file actions and edits during the quick-start guide while keeping Stop available. Verify desktop cleanup after each packaged launch.
- Read the iPad app version and build from the same release metadata as the desktop and Android apps.
- Reduce duplicate PCM accounting for up to 1,152 assets. Test rollback, reversed reservations and the steady-state render allocation budget.
- Check the newest valid autosave first. Preserve new edits through successive audio outages and guard competing writes with generation checks and a process lock.
- Complete superseded stop requests without detaching the audio device. Preserve keyboard focus after deleting clips and support PAD audition during count-in.
- Maintain the stereo limiter peak in a fixed tree. Check both output channels against the direct window calculation, including resets and peak expiry.
- Preserve the preferred BEAT split across window sizes and support the focused divider's arrow keys.
- Check iPad Simulator process identity, audio consumption, stereo exports, memory limits and recovery after a write error.
- Share one slider implementation across Mac, Windows, Android and iPad. Update Kotlin to 2.5.0, Compose Multiplatform and Material 3 to 1.13.0, and Kotlin serialization to 1.13.0.
- Compile against Android 37.1 with Compose BOM 2026.12.00 and AGP 9.5.3. Continue supporting Android 10 and targeting API 36.
- Pin installer inputs, deliver the standalone media tool notices and restrict release signing to tag pushes from the verified source repository.

### Earlier rebuild work

- Consolidate product contracts into nine documents, with ROADMAP as the only current progress and acceptance index.
- Preserve ADR1–5 and research; record Android/Windows focus and concise development governance in ADR6–7.
- Preserve historical planning/status records through immutable Git revisions; use the original four-stage UI and the current ROADMAP for ongoing work.
- Add a Mac NEXT preview build (`mac-preview.yml`): an ad-hoc signed, not notarized Apple Silicon app for CI artifact review. It is not a public release.
- Spotify import browses by artist and album and adds only the tracks chosen; connecting an account no longer downloads the whole library.
- Move the strict project JSON codec (schema 15) into `core` common so JVM and iPadOS hosts share one reader and writer; JVM output bytes are unchanged.

- Protect project transitions, STEP/lyrics drafts, picker cancellation, and editing availability after recording; keep compact mixer controls reachable at large font sizes (PR239).
- Reject stale Android instrumentation XML, preserve current host diagnostics, and consolidate branch/issue tracking into main and ROADMAP. Unfinished iPad and inception work remains explicitly tracked.

## 0.18.0 baseline

[PR101](https://github.com/dj-thank/choplab-sampler/pull/101) integrated the Android/Windows production line, including shared Spotify library import/search and local drum separation. The rebuild baseline is merge `2866683a5118681cf518ef47e29cac8baf882edb`, preserved by `archive/pre-rebuild-v0.18.0`.

The writer is schema7 and the reader accepts schemas1–7. Later local schema8/9 work is outside this baseline. Historical validation does not establish a fresh device, provider or human pass for the rebuild.

Older release notes are available in the [archived release directory](https://github.com/dj-thank/choplab-sampler/tree/2866683a5118681cf518ef47e29cac8baf882edb/docs/releases). Current work and evidence are indexed only in [ROADMAP](docs/ROADMAP.md).
