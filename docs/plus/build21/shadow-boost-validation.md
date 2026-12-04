# Build 21 — experimental Shadow Boost (SDR only)

The levels 0.12, 0.22 and 0.35 use an OUTPUT hook on MPV GPU renderers, opt-in per source. HDR/PQ, HLG and unrecognized transfer functions are excluded; this is not the HDR implementation in V2. The selector is only offered when the renderer and shader-list readback are supported and there is no unrelated shader list. Existing shader chains are not replaced. On source/transfer changes restore the original tuning and remove the owned filter; a failed removal stops unsafe output rather than reusing it.

Host tests cover shader source and eligibility. A shader-list readback only confirms the option, not compilation or visible effect. No physical or performance pass is claimed.

Before merge: verify actual GLSL compilation and pixel comparisons on gpu and gpu-next, off/low/medium/high and reset, black/highlight preservation, unrelated shader chain preservation, source/track changes, failed reset recovery, SDR/HDR/DV transitions, and playback performance. Do not extend eligibility to HDR until the output transfer is verified and real-device color measurements pass. P1-02 evidence must refer to successful checks on the resulting code. No release, signing, dependencies, defaults or stable-branch modifications.
