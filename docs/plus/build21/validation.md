# Build 21 — scoped HDR/player validation

Baseline custom-20, PR #160. Owner explicitly removed Shadow Boost. No shader, UI control, resource, or test for that feature remains in the candidate. Do not reintroduce it in later builds.

This candidate retains manual SDR picture tuning, HDR-safe ASS overlay routing, and adds a guarded, one-shot GPU renderer fallback for the explicit MPV video-output initialization failure before playback. The active playlist entry and source generation must match; no retry is triggered for HTTP, decoder, audio, generic or post-start failures. The fallback changes only the active view, not saved preferences. Actual MPV event payloads, renderer property readback and successful retry need device validation. Dropped-frame-based fallback and seamless mid-playback restoration are not implemented.

Display capability logging reads the display hosting each player and reports HDR10/HLG/DV and reported peak luminance where available. Capability metadata does not prove correct HDR output. Window color mode/headroom do not control independent SurfaceView color mode; do not claim pass-through from setting these flags alone. See Android documentation: https://developer.android.com/reference/android/view/Window#setColorMode(int).

The previous script failures were an out-of-date source audit and seven new files without PortKit owners. The registry and derived record are brought up to date, including the surface fallback integration. Gate evidence P1-02 (and any affected PortKit requirement evidence) must cite successful CI on the final source. No pass claimed for this commit until the checks actually complete.

Remaining: physical HDR10/DV/ASS playback and image measurements, 4K 20-minute performance/thermal/battery tests, HDR balance and safe actual display routing, GPU fallback device test, native packaging experiment decision, full CI and signed upgrade/release. Preserve all existing Build 20 functionality and signing identity.
