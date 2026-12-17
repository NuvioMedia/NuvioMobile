# Personal subtitle library — draft acceptance gates

Base: custom-subtitles at 635e4d753d09c0c1b00b6118a9899889a7554c96.
Upstream sync PR #166 modifies overlapping playback files; reconcile and re-run tests on the actual integration base before merging.

## Architecture
- Explicit work and season context; strict single-episode SxxExx / NxNN matching against known episode numbers (metadata + same-profile downloads). Unknown and duplicate matches are skipped, not guessed.
- Android Storage Access Framework, single ZIP, multiple subtitle documents, or one folder (direct children). Read private copies as UTF-8 using existing charset and cue parser. No storage-wide permissions, no extraction using archive paths.
- Bounded ZIP input, decompression, file count, and decoded payload. Show mappings for owner confirmation; one atomic season index commit, immutable content-addressed copies; normal history prune and download deletion do not touch library.
- Scope by profile, work, season, episode. Manual per-video device preference takes precedence. Per-episode opt-out on manual built-in/addon/off choice; selecting a personal track re-enables it. Preferred-language fallback excludes library tracks so opt-out cannot be bypassed. Library remains selectable in preferred-language filtering.
- Independent per-video/content-hash delay; remote automatic synchronization must not replace local selections. Existing manual cue sync path retained. Release timing is not guaranteed by episode numbering.
- No changes to download manifests, network subtitle requests, video bytes or iOS behavior. iOS import is intentionally unavailable.

## Required gates before release (not yet proven)
1. All compile, host tests, device tests, and upstream reconciliation, including the new matching, zip, and store tests.
2. Android 9 / 14+ on ExoPlayer and mpv: import ZIP, multiple files, folder; offline playback S03E17 → E18, automatic and manual next episode, app relaunch, source and engine change, Arabic SRT and ASS.
3. Manual Off, manual device file, downloaded track, preference-language change, late remote AutoSync result, engine switching, rapid episode switch and profile deletion while picker open. Check no double subtitles, delay leakage, or wrong episode.
4. Corrupt archives, malformed cue content, duplicates, unknown numbering, wrong season, storage failure, canceled picker, permission revoked, failed writes, and download deletion/re-download. Verify no original files overwritten, and no crash. Removing a season must preserve all other seasons, profiles, manual copies and video downloads.
5. Verify Android resources/localization, phone/tablet header and dialogs, bounded memory and playback startup latency. Validate new paths on upgraded install.
6. Known limitations: direct-child folder selection, single active library variant per episode, season-scoped removal is available with confirmation; no library-wide overview or individual deletion UI in this draft, no inferred release timing match or arbitrary absolute anime numbering. Review the opt-out semantics and delay scoping when a video release changes.
7. Do not publish or merge on the basis of static inspection. Require CI and actual playback evidence on both engines.

References: Android SAF https://developer.android.com/training/data-storage/shared/documents-files ; Android app-specific storage https://developer.android.com/training/data-storage/app-specific .

## Upstream integration
Integrated source changes against merged Nuvio beta.7 at `1ac4e96fce54bc959cfa62270acd6ce8024ae458`. Preserved upstream ASS style customization, subtitle language ranking, asynchronous addon load handling and audio-sync paths. Re-run all release and device gates on this exact candidate; prior checks are not evidence for the integration.
