# libmpv Audio Tap Patch

`0010-audio-tap.patch` adds a lock-free SPSC mono PCM tap to libmpv (`v0.41.0`) so libmpv handles
audio-based subtitle sync through continuous playback audio on both iOS (`MPVKit`) and Android
(`mpv-android-lib`), matching ExoPlayer without disturbing playback, volume/mute, or audio routing.

## Properties

- **Zero overhead when inactive:** `mpctx->audio_tap` is `NULL` when audio sync is not running;
  the audio path runs a single pointer check and allocates 0 bytes.
- **Pre-filter, pre-gain, AO-agnostic hook:** Splices a lightweight pass-through `mp_filter`
  (`audio_tap`) between the audio decoder (or `--lavfi-complex` source) and `mp_output_chain`
  (`ao_c->filter`). Captures native 1.0x decoded PCM with exact media PTS at any playback speed
  (0.5x–2x+, with or without pitch correction), preserves discrete 5.1/7.1 channels before AO
  stereo downmix, ignores user `--af` / `softvol` / `mute`, and survives `ao-reload` and
  Bluetooth route switches.
- **Lock-free & low-end friendly:** Fixed power-of-two mono float32 ring buffer (default
  262,144 samples = 1 MiB, ~5.46 s @ 48 kHz; 4,096 chunk slots), downmixed with center-channel
  weighting (`0.7 * FC + 0.15 * (FL + FR)`) and LFE exclusion in C. Skips `hr-seek` pre-roll
  frames ahead of `hrseek_pts` and never blocks, locks, or allocates on mpv's core/playback
  thread. Consumer-side `mpv_audio_tap_read()` coalesces consecutive contiguous chunks up to
  `max_samples` to minimize JNI/FFI bridge crossings on small AAC/Opus frames.
- **Safe teardown:** Atomically reference-counted between `MPContext` and the caller so
  `mpv_audio_tap_destroy()` is safe before or after `mpv_terminate_destroy()`.
- **Format guards:** Skips non-PCM passthrough frames (`MPV_AUDIO_TAP_FLAG_NON_PCM`), letting
  audio sync degrade cleanly to spot sampling for passthrough streams (matching ExoPlayer's
  `PlaybackAudioTap`). `MPV_AUDIO_TAP_FLAG_SPEED_MISMATCH` is retained for ABI compatibility.

## Applying to iOS / macOS (`NuvioMedia/MPVKit`)

1. Copy `0010-audio-tap.patch` into `Sources/BuildScripts/patch/libmpv/` in `NuvioMedia/MPVKit`.
2. Rebuild `Libmpv.xcframework` with the existing `MPVKit` build script.
3. `0010-audio-tap.patch` retains all five `MPV_EXPORT` entrypoints from `mp_audio_tap_shutdown`
   so `ld64` dead-code stripping cannot drop them from statically linked `Libmpv.xcframework`.
   Note for archived Release IPAs: Xcode's default app `STRIP_STYLE` ("All Symbols") can still
   strip globals that have no direct call-site reference, which would cause `dlsym(RTLD_DEFAULT)`
   to return `nil` in archived Release builds even when Debug runs work. Once `MPVKit` ships
   `include/mpv/audio_tap.h`, either bind the five `mpv_audio_tap_*` functions directly through
   `import Libmpv` in `AudioSyncNativeBridge.swift` (recommended, removes `dlsym` entirely) or set
   `STRIP_STYLE = non-global` / `-Wl,-exported_symbol,_mpv_audio_tap_*` on the `iosApp` target
   and verify with `nm -gU` on the archived binary.

## Applying to Android (`mpv-android-lib`)

1. Apply `0010-audio-tap.patch` to `libmpv` when building `libmpv.so`.
2. Expose these five JNI methods on `is.xyz.mpv.MPV`:
   - `int audioTapApiVersion()` -> `mpv_audio_tap_api_version()`
   - `long audioTapCreate(int ringCapacitySamples)` -> `mpv_audio_tap_create(mpv, &cfg)`
   - `int audioTapRead(long tapHandle, float[] outSamples, int maxSamples, long[] outMeta)`
     writing `[sampleRate, sampleCount, generation, ptsUs, flags]` into `outMeta[0..4]`
   - `void audioTapSetPaused(long tapHandle, boolean paused)` -> `mpv_audio_tap_set_paused(...)`
   - `void audioTapDestroy(long tapHandle)` -> `mpv_audio_tap_destroy(...)` (must only call
     `mpv_audio_tap_destroy` on `tapHandle` without dereferencing `mpv_handle`, so concurrent
     teardown remains safe before or after `mpv_terminate_destroy`)
