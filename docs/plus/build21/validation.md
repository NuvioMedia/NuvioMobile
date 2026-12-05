# Build 21 — scoped HDR/player validation

Baseline custom-20, PR #160. Owner explicitly removed Shadow Boost. No shader, UI control, resource, or test for that feature remains in the candidate. Do not reintroduce it in later builds.

This candidate retains manual SDR picture tuning and HDR-safe ASS overlay routing. Owner cancelled the entire automatic GPU renderer switching feature, including the partial initialization-failure retry. Keep the existing user-selected renderer and ordinary error handling from custom-20.

Display capability logging reads the display hosting each player and reports HDR10/HLG/DV and reported peak luminance where available. Capability metadata does not prove correct HDR output. Window color mode/headroom do not control independent SurfaceView color mode; do not claim pass-through from setting these flags alone. See Android documentation: https://developer.android.com/reference/android/view/Window#setColorMode(int).

The previous script failures were an out-of-date source audit and seven new files without PortKit owners. The registry and derived record are brought up to date, with the cancelled renderer integration removed. Gate evidence P1-02 (and any affected PortKit requirement evidence) must cite successful CI on the final source. No pass claimed for this commit until the checks actually complete.

Remaining pre-release: safe display capability routing without HDR balance or automatic renderer switching, automated/emulator regression tests, native packaging experiment decision, full CI and signed upgrade/release. Preserve all existing Build 20 functionality and signing identity. Physical HDR10/DV/ASS image and playback measurements and 4K 20-minute thermal/battery measurements that require the owner's devices are post-release; no pass or HDR accuracy claim until measured.

## Owner-expanded architecture corrections (Build 21; mandatory before release)

The owner requires integration fixes, not a second layer that overwrites original behavior. Shadow Boost remains cancelled. This scope is part of Build 21, not a future release.

- Content: resolve selected fields before card display (neutral cold-miss placeholders, no original poster download when selected poster is pending); keep automatic fields unchanged; bounded profile-local metadata cache (600 records, one million serialized characters), seven-day on-access refresh, preserve last-known good fields, bounded concurrency and timeout, explicit custom poster priority and localized fallback. Home hero reuses its existing details fetch and rejects stale generation updates. Validate home/search/catalog/library/downloads/continue watching/hero/details/collections including artwork shapes, custom URLs with missing original artwork, failed/offline lookups, restart and profile deletion. Full shared raw TMDB response pipeline between details, cards and hero is still open; measure duplicate HTTP/image requests before closing.
- Player: carry-over before automatic and stored choices; manual selection wins over late restore; coalesce subtitle-delay dispatch; guard late cue/hash results by source/profile/video/request. Route gestures only through enabled handlers. Validate both engines, AutoSync cancellation, source changes, rapid switches, no-caption and all independent gesture toggle combinations. No runtime race test pass claimed yet.
- Audit remaining subsystems for duplicate network calls, repeated rendering, stale async state, competing writers, unused legacy code, bounded storage/queues, library/account/profile/download/updater integration, and regressions against upstream. Change only demonstrated conflicts. Keep measured evidence and fail closed on release if acceptance is missing.
- Acceptance: no original-to-localized visual flicker on cold or warm cards; no unnecessary original image download; persisted cache resumes offline, per-profile isolation; actual requests and rendering before/after; no extra competing automatic track selection or delay writes; no stale state crossing source/profile; all automated CI and upgrade requirements from the prior scope remain. Owner-device validation is post-release, not a release gate. At source 50b22bca the six functional workflows passed; the Build 15 evidence gate failed, and the full Build 21 acceptance remains open.

## Owner decision — 2026-12-05

The owner explicitly stated that anything requiring their personal testing must occur after the update and must not count toward completion. This applies to Build 21 and subsequent builds. Record owner-only hardware checks as POST-RELEASE VALIDATION, exclude them from the pre-release completion denominator, and do not wait for owner testing or claim it passed. All implementation, automated tests, safety, signing, upgrade/data retention, and independently executable verification remain pre-release obligations. Shadow Boost remains cancelled. This decision does not waive the outstanding architecture work.

## CI evidence on 50b22bca (2026-12-04)

- Device tests API 28/34/36: [passed](https://github.com/Mohammed4421/NuvioMobile/actions/runs/47394651928).
- PortKit plan, transfer/build/test, report: [passed](https://github.com/Mohammed4421/NuvioMobile/actions/runs/47394651772).
- The requirements gate [failed](https://github.com/Mohammed4421/NuvioMobile/actions/runs/47394651835) because P1-02, P7-01, P7-06 and P7-09 cited stale evidence. The register now cites the actual new successful runs for the tested source. Re-run the gate; no waiver, no assertion of full release readiness.

## Targeted color-state hardening — 2026-12-05

Reference review: mpvRx (AGPL-3.0; architecture only, no source copied) HdrScreenOutput.kt and HdrToysManager.kt demonstrate why a color pipeline needs explicit ownership and complete state restoration. HDR Toys (MIT) README warns about double color mapping, gpu-next dependence, and OSD color issues. MPV's documented video-dec-params reports pre-override decoder metadata; video-params may reflect overrides. References: https://github.com/Riteshp2001/mpvRx ; https://github.com/natural-harmonia-gropius/hdr-toys ; https://mpv.io/manual/master/#property-list .

Independent implementation: the existing SDR tuning control now requires both decoder and effective transfer metadata to be recognized SDR; missing or unsupported metadata disables tuning, not playback. A failed rollback quarantines further picture writes until the original baseline is successfully restored. Added host tests for conflicting/unknown transfers and rollback recovery. No external code or shaders, new dependency, renderer defaults, or native HDR output mode change; Shadow Boost remains cancelled. Physical HDR accuracy is not inferred from metadata. Display capability routing remains open; HDR balance is cancelled; verify automated tests on this revision and keep owner-only checks after release.

## Shared TMDB details request — 2026-12-05

The non-Automatic card and full-details/hero pipelines now request the same language and append translations and images in one response. A short-lived generation-local raw cache serializes identical in-flight requests and caps retained responses at 24 entries of at most 256,000 characters; failed requests are retryable and no detached fetches or raw disk data are introduced. Original artwork language requests no longer guess a limited list. Details preserve their previous endpoint fallback if append fails or images are absent; Automatic retains the old path. Added concurrency/retry and query-language tests. These changes require CI and request/render measurement; this is not evidence of complete all-screen acceptance or overall audit closure.

## Owner scope reduction — 2026-12-05

Owner explicitly cancelled both items rated difficulty 9: HDR brightness balance and automatic GPU/GPU-next renderer switching. Neither is a Build 21 requirement, deferred obligation, or release blocker. The partial renderer-init fallback is removed from production code, tests and PortKit ownership; no dropped-frame fallback is added. Keep the existing manual renderer choice, native HDR playback and SDR-only controls, HDR-safe subtitle overlay, Shadow Boost cancellation, and all other approved requirements. Display capability routing may not implement the cancelled HDR balance feature. Re-run CI and update evidence for changed paths before merge. Owner-only device testing remains post-release.
