# Nuvio Plus — permanent owner-approved quality policy

Owner decision: 2026-12-25 (80/20 security update to 2026-12-17 policy). Applies to the Plus fork and its future updates.

- Apply the 80/20 rule to delivery and security: keep high-impact, fast deterministic security and correctness gates while removing redundant rebuilds, historical Build 14/15 comparison blockers, and duplicate multi-emulator matrices.
- Pull request checks (`plus-ci.yml` + `static-analysis.yml`) build `arm64-v8a`, run all unit and queue-race tests, verify OSV vulnerabilities, manifest/security surface (`security-surface.py`), update compatibility (`check-update-compat.sh`), Android Lint + Detekt on HEAD against the checked-in baseline, merge review records, and workflow security policy tests.
- Heavy comparison and specialty device suites (`playback-compare.yml`, `download-compare.yml`, `performance-compare.yml`, `nuvio-device-tests.yml`, `download-notification-test.yml`, `portkit.yml`, `plus-pipeline.yml`) remain available via manual `workflow_dispatch` rather than blocking every PR or running on daily schedules.
- Releases (`custom-android-build.yml` `workflow_dispatch`) build all target ABIs (`armeabi-v7a`, `arm64-v8a`, `x86_64`), require `review-gate.py publish`, isolate `RELEASE_KEYSTORE` inside `plus-release` with single owner approval on `release-sign`, verify APK Signature Scheme v3 lineage and byte-identical contents (`release-verify.py`), run a real emulator upgrade test from the latest published release on Android 14 (`API 34`) with user data intact, and publish automatically once verified.
- Never weaken signing isolation, expose secrets, allow `pull_request_target`, skip OSV/security-surface/unit/lint checks, or bypass branch protection.
