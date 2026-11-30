# Build 19 #151 — subtitle download policy hardening

- Persist stream filename and video hash as optional policy metadata; old queued records remain compatible.
- Rank explicit hash token first, matching filename second, existing stream/add-on order on ties. No claim of cryptographic verification of subtitle synchronization: only provider metadata is used. No ranking based on URL query tokens.
- Fill remaining successful slots from further candidates if a fetch/parser fails; new downloads retain five per language and ten total, with at most 15 attempts per language and 30 total. Legacy records preserve original behavior.
- Persist progress once per batch and on finalization, including cancellation; do not mark storage failures complete. Avoid overwriting orphaned files after interruption and ignore invalid manifest paths.
- Added tests for ranking, serialization, retry-fill, bounded network work and malformed manifest recovery. Existing tests retain offline/SAF-related lifecycle coverage, but device tests, cancellation and final integrated upgrade evidence are still required.
- No new dependencies or changes to signing, identity, the stable branch or unrelated features.
