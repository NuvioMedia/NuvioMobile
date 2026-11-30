# Build 20 validation

Target com.nuvio.app.plus, custom-20. Baseline custom-19 at efe63323b7a120293904cb10923137d5710fcd9b. The release is pending.

| Acceptance area | Evidence and open checks |
| --- | --- |
| Gesture routing and lock | Android 9, 14 and 16 engine suite passed at intermediate 2143aa70. Check final caption gaps, native authored cues, multi-touch, controls and PiP. |
| Caption placement and preview | Both plain-text rendering paths use the measured overlay. Native authored or bitmap cues retain engine rendering. Use the preview when bounds are unavailable. Measure the final visual positions in both orientations. |
| Imported subtitle identity and timing | Exercise process death, engine and source switch, deletion and return to the original episode on the final candidate. The Build 19 real-device result covers only the baseline. |
| Upper MPV track and timing panel | The shipped arm64 library exports secondary-sid, secondary-sub-pos and secondary-sub-visibility. Verify Arabic and English visible simultaneously and verify 100 ms manual timing changes during playback. |
| Downloads and accounts | Verify retry, cancellation, scoped account TLS, SAF and upgrade on the candidate. Historical public test-key APKs and protected v3-only release APKs have separate signing and upgrade evidence. |
| Packaging experiment #153 | Isolated. The prior controlled arm64 APKs measured 58,583,915 bytes extracted and 88,484,715 bytes with direct loading. Both pass zipalign -P 16 -c -v 4. All arm64 ELF LOAD alignments were at least 16,384 bytes. These measurements compare packaging variants of Build 19. |
| App Links | The fetched nuvio.tv/.well-known/assetlinks.json names com.nuvio.app only. Verified links for com.nuvio.app.plus require the domain owner to list its package and release certificate. |
| Release and performance | Final release-key upgrade, before/after speed and memory, and review remain pending. NEEDS PHYSICAL DEVICE for HDR10, Dolby Vision, real-device overhead and Android 17. |
| Build 21 | Advanced HDR, Shadow Boost and color pipeline changes are deferred. |

[Build 19 release](https://github.com/Mohammed4421/NuvioMobile/releases/tag/custom-19) · [Build 20 pull request](https://github.com/Mohammed4421/NuvioMobile/pull/158) · [Intermediate device suite](https://github.com/Mohammed4421/NuvioMobile/actions/runs/46464139288) · [Native packaging experiment](https://github.com/Mohammed4421/NuvioMobile/pull/153)

The application unit-test report lists 2435 passes, four failures and zero skips at bf87d251 in [run 46470691709](https://github.com/Mohammed4421/NuvioMobile/actions/runs/46470691709). The combined run failed with four PluginSync failures, a device-test APK compilation error and an outdated PortKit matrix. Commit 85178010 corrects both and adds a transient-provider resume test. The six English and Arabic phone reference images for audio, subtitles and controls are in the plus-reference-screenshots artifact of [run 46466174553](https://github.com/Mohammed4421/NuvioMobile/actions/runs/46466174553). These host-rendered images document the controls.

### Candidate 2e5a2ed9

[Three physical devices](https://app-automate.browserstack.com/dashboard/v2/builds/a57b7e2e54fcbd5a3f2d765c315d38dffdfa0e7f) ran seven tests each. Import playback and portrait/landscape placement passed on all three. Pixel 8 Android 14 passed five, including the upper Arabic track. Pixel 9 and Galaxy Tab S12 Plus on Android 17 passed four each. Both Android 17 devices failed the upper-track visibility check. Both engines on all devices failed the old assertion that resetting a plain-text cue to default styling must remove it from the Compose overlay. That cue is now the gesture target even with default styling.

[Emulator tests](https://github.com/Mohammed4421/NuvioMobile/actions/runs/46473993234) measured equal plain-text cue centre fractions on Android 14 portrait (0.6939935) and Android 16 landscape (0.6875). Android 16's portrait check encountered a landscape viewport. Four of 2441 host tests failed in PluginSync with no skips. These are intermediate results.

| ABI | Published Build 19 APK bytes | Build 20 test-key APK bytes | Difference |
| --- | ---: | ---: | ---: |
| arm64-v8a | 58591931 | 58616798 | +24867 |
| armeabi-v7a | 56965861 | 56990728 | +24867 |
| x86_64 | 59992700 | 60021663 | +28963 |
| x86 | 59079229 | 59108192 | +28963 |

All four candidate archives passed the 16 KiB ZIP check. Minimum ELF LOAD alignment was 16 KiB on arm64 and x86_64, and 4 KiB on 32-bit ABIs. DebugProbesKt.bin is 1728 bytes on arm64 and remains packaged. [Build artifacts](https://github.com/Mohammed4421/NuvioMobile/actions/runs/46473993420) · [Build 19 performance comparison](https://github.com/Mohammed4421/NuvioMobile/actions/runs/46476000104)

A separate [Pixel 8 Appium session](https://app-automate.browserstack.com/dashboard/v2/sessions/b7226fa596d5e2c7b3af20467912b225d1ab4489) imported Build19.ar.srt through DocumentsUI, adjusted quick timing twice to +0.200 s, terminated the app, reopened the same movie and sought to 3 seconds. The original Arabic cue rendered in ExoPlayer and the timing panel retained +0.200 s. Switching to MPV retained the record and timing but did not reliably attach the file. The carry-over path had searched add-on results for the private device file.

### Candidate d7ab1e9d

[Device CI](https://github.com/Mohammed4421/NuvioMobile/actions/runs/46478554479) passed on Android 9, 14 and 16. Only the Android 14 job was retried after SDK Manager downloaded an invalid system image before instrumentation. Android 16 measured identical text centres across engines for this fixture, at 0.6875 landscape and 0.69453126 portrait. [Real-device suite](https://app-automate.browserstack.com/dashboard/v2/builds/f6080cd899d26fb0f9f8f28533e3f4aa70943391) passed 21/21 on Pixel 8 Android 14, Pixel 9 Android 17 and Galaxy Tab S12 Plus Android 17. [Application unit-test report](https://github.com/Mohammed4421/NuvioMobile/actions/runs/46478554528) recorded 2442 tests with zero failures and zero skips.

A [separate Appium session on Pixel 8](https://app-automate.browserstack.com/dashboard/v2/sessions/0abe7df33b927d12acef67e53ac013a3401504c4) exercised the episode fixture. ExoPlayer restored the external Arabic cue and +0.200 s after terminating the application. MPV retained both after the switch. Episode 2 had no imported cue or record and zero delay. Returning to episode 1 restored the file and +0.200 s, including after another process termination in MPV and a switch back to ExoPlayer.

The physical gesture check also found that the 72 dp exclusion for side controls intercepted a low caption. The follow-up preserves mandatory system navigation insets and allows caption gestures above them.

### Candidate cd8df0c4

The [host test report](https://github.com/Mohammed4421/NuvioMobile/actions/runs/46481738778) recorded 2443 passes with no failures or skips. The [physical suite](https://app-automate.browserstack.com/dashboard/v2/builds/f60d457c64ff8082e26edd6d7725384582d50392) passed 7/7 on each of the same three devices.

In a [Pixel 8 gesture session](https://app-automate.browserstack.com/dashboard/v2/sessions/0b4f9a5ec15763940f550ac64fca624b038484cc), the imported Arabic cue started at y=919–1004 px. Dragging it upward moved its text node to y=782–867 px. Pinching it increased the text node height from 85 to 164 px. After locking the player, repeating the drag and pinch left it at y=717–881 px. The unlock control restored access to the player. With subtitles off, pinching the video removed the 480 black side-bar pixels measured on a 2400-pixel scanline through the 16:9 fixture.

The Build 19 comparison on x86_64 Android 14 measured median cold launch 296.5 to 297 ms and PSS 57,262 to 57,241 kB. Android 9 measured 548.5 to 522.5 ms and 64,192 to 62,869 kB. These observations from candidate 2e5a2ed9 were within the measured noise. The production signing key, lineage and protected upgrade still require validation on the approved release commit.

The cd8df0c4 test-key APKs passed ZIP alignment for all four ABIs. arm64 measured 58,620,894 bytes (Build 19: 58,591,931). x86_64 measured 60,021,663 bytes (Build 19: 59,992,700). These APKs support candidate testing. Production identity and upgrade require the protected v3 signing workflow. Predictive Back remains opted out in the manifest. The physical journey exercised existing Back navigation through the picker, player, episode and source screens. Predictive Back animations, physical HDR10/Dolby Vision fidelity, and launcher icon migration have no new device evidence.
