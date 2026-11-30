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

The application unit-test job passed at bf87d251 in [run 46470691709](https://github.com/Mohammed4421/NuvioMobile/actions/runs/46470691709). The combined run failed because the device-test APK could not compile and the PortKit matrix was out of date. Commit 85178010 corrects both and adds a transient-provider resume test. The six English and Arabic phone reference images for audio, subtitles and controls are in the plus-reference-screenshots artifact of [run 46466174553](https://github.com/Mohammed4421/NuvioMobile/actions/runs/46466174553). These host-rendered images document the controls.
