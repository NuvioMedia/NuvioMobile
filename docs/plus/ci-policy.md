# Nuvio Plus — permanent owner-approved quality policy

Owner decision: 2026-12-17. Applies to the Plus fork and its future updates.

- Optimize total delivery cost, not the number of tests. Prefer fast deterministic checks first, select expensive checks by affected paths and dependencies, and retain verified evidence for the exact tested source tree. Do not restart unrelated passed jobs solely because another job failed.
- Never treat an infrastructure timeout, missing evidence, cancelled run, or failed test as a pass. Retry a known transient setup failure once with a bounded timeout and diagnostics. A genuine application failure must be investigated and fixed, not hidden by repeated attempts.
- Playback comparisons use at least three complete alternating pairs on Android 9 and 14, with the existing noise margin, CPU limits, no-stall and playback assertions. Never compare incomplete pairs as a successful run. Keep real-device evidence distinct from emulator evidence.
- Move performance baselines toward the latest actually published stable Plus release, after proving the replacement harness and pinned source identity; retain the historical Build 14 benchmark as audit evidence. Do not merely rename the old baseline.
- For documentation-only changes, use path-aware validation that proves no application, build, dependency, signing, or test-harness inputs changed. Reuse prior expensive evidence only when its relevant inputs are identical and verified. Unknown paths fail closed.
- Maintain one current-candidate quality verdict. Historical Build 15 records are audit evidence, not an excuse to rerun unrelated tests. Migrate historical requirements only after a pinned published baseline and equivalent current gates are validated; never delete evidence or bypass protected branch rules.
- Always keep applicable unit/regression tests, crash checks, user-data migration, downloads and subtitles integrity, vulnerability and signing checks, exact release identity, and owner release approvals.
- Before pushing, validate all coupled manifests (including release-scope and carryover), scripts and targeted tests together. Prefer one coherent patch; do not repeatedly amend an active release candidate for unrelated improvements.
- Publish only after the exact required checks and owner approvals pass. No weakened signatures, fabricated statuses, force merges or secret exposure.

Implementation is incremental: the initial change shortens playback to three complete pairs and retries only bounded setup timeouts. Baseline migration, safe evidence reuse for documentation, and historical gate simplification require their own verified implementation; this policy is not itself a waiver of any current gate.
