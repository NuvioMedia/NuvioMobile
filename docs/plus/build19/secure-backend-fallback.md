# Build 19 V2 §1.2 — backend fallback safety

This isolated change prevents Supabase fallback replay to cleartext or ambiguous configured endpoints and avoids raw host/path-prefix collisions. Both REST endpoint selection and retry eligibility use the same HTTPS eligibility rules. No global HTTP restriction is added: streaming, add-ons and Emby/Jellyfin are unaffected.

Scope limits: this does not prove HTTPS enforcement on all primary authentication transports, redirect paths or custom Nuvio backend configurations. Existing custom-server HTTP behavior is intentionally not silently changed in this patch. Review primary Supabase authentication and the remaining sensitive clients separately before claiming §1.2 complete.

Validation: common regression tests cover correct path/query preservation, HTTP, userinfo, fragments, host/port/path-prefix collisions and network-path suffixes. CI is required on this exact change; no pass is claimed here.

Release blocker: V2 §1.1 requests v2 + v3 signing, but docs/plus/signing-migration.md documents the owner-approved v3-only rotation lineage, rejection of the old compromised signer, and Android 9+ requirement. Keep the proven release identity and lineage; do not enable v2 or change keys without a validated migration and explicit owner decision. No signing files changed here. Validate with the existing release-verify and release-upgrade gates.

Other release evidence: actual Build 18 → 19 upgrade with downloads including SAF, subtitle retention and timing, native APK/installed storage A/B and 16 KB alignment, real device verification, verified app links, and signed release evidence remain necessary. This document is not a substitute for test results.
