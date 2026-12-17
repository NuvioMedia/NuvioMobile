# Review: Nuvio 1.1.0-beta.7 into `custom-subtitles`

status: approved

<!-- Review in the pull request: write each decision after its box and tick it, then set
status: approved (or rejected). The approval counts only when the owner merges the pull request
with the nuvio-plus/checks and nuvio-plus/review statuses green; the publish gate confirms that
with GitHub. Deleting this file does not skip the review. -->

Nuvio `f4ac9664d` · common base `3cfc311b` · 758 files changed by Nuvio, 167 of them also by Nuvio Plus.

## Git conflicts (resolve in this branch)

- [x] `composeApp/build.gradle.kts` — features: updater. Combine: Nuvio's Usenet native library packaging and sherpa-onnx download (pinned SHA-256) added; the Plus updater config generation, okhttp-tls test dependency and build properties kept unchanged.
- [x] `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/PlayerEngine.android.kt` — features: player-engines. Combine: Nuvio's ASS style override for mpv (applied only when the codec supports the text overlay), startup attempt tracking and fallback User-Agent memory; Plus secondary subtitle, brightness, bottom offset, MPV picture tuning (#160) and HDR logging kept. Plus `sub-ass-override no` and `sub-pos` writes removed because Nuvio's override block now owns them.
- [x] `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/PlayerPlaybackNetworking.kt` — features: playback-credential-tls. Combine: Nuvio's browser User-Agent fallback now opens connections through the Plus credential-aware `newConnection`, so credentials still go only to hosts with a valid certificate.
- [x] `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/PlayerSettingsStorage.android.kt` — features: subtitle-style. Combine: both sides' new keys (Nuvio night mode, ASS style, still-watching; Plus picture and gesture settings).
- [x] `composeApp/src/commonMain/composeResources/values-ar/strings.xml` — features: arabic. Combine: Plus Arabic kept; Arabic written for every new Nuvio key (497 texts, Usenet included); 12 Arabic keys whose English Nuvio removed were deleted.
- [x] `composeApp/src/commonMain/composeResources/values-hu/strings.xml` — features: arabic. Adopt Nuvio: no Plus text of our own in Hungarian.
- [x] `composeApp/src/commonMain/composeResources/values-ta/autosync_toast_strings.xml` — features: arabic. Adopt Nuvio's consolidated Tamil files, with the Plus keys carried over.
- [x] `composeApp/src/commonMain/composeResources/values-ta/strings_main_001.xml` — features: arabic. As above: Nuvio's consolidated Tamil, Plus keys kept.
- [x] `composeApp/src/commonMain/composeResources/values-ta/strings_main_005.xml` — features: arabic. As above.
- [x] `composeApp/src/commonMain/composeResources/values-ta/strings_main_015.xml` — features: arabic. As above.
- [x] `composeApp/src/commonMain/composeResources/values/strings.xml` — features: arabic. Combine: union of both sides' new keys, no duplicates.
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/AppShellComponents.kt` — features: library-downloads. Combine: Nuvio's calendar destination and the Plus library/downloads destinations.
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/MainAppContent.kt` — features: library-downloads, addon-link-confirmation. Combine: Nuvio's calendar and Usenet routes; add-on links still install only after the Plus confirmation.
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/addons/AddonRepository.kt` — features: safe-network-logging. Combine: Nuvio's AddonRefreshJobs; a job is released before the repository goes idle (`finish(manifestUrl, job)`) and the add-on shows as refreshing as soon as a refresh is asked for (Nuvio now marks it only once the job runs, so AddonJourneyTest saw the old state); Plus log redaction kept.
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/autosync/AutoSyncSubtitleCueParser.kt` — features: subtitle-parser-worst-case. Combine: Nuvio's parser changes; the Plus one-pass TTML paragraph scan and bounded `<tt>` pattern kept. Nuvio's new regex-free tag and ASS-brace stripping searched for the closing `>`/`}` again from every opening one (quadratic on 300k unclosed tags, caught by SubtitleParserWorstCaseTest in the PortKit transfer); the next closing position is now remembered, same output.
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/library/LibraryScreen.kt` — features: library-downloads. Combine: Nuvio's calendar button; no separate downloads button (downloads live inside the library, as in #163).
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenModalHosts.kt` — features: device-subtitles. Combine: Nuvio removed the add-on subtitle fetch callback; Plus device subtitles, secondary subtitle and quick delay kept.
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeUi.kt` — features: subtitle-gestures, device-subtitles. Combine: Nuvio's surface inside the Plus CompositionLocalProvider (touch bounds); a style change goes to the ASS style when an ASS subtitle is active, otherwise to the Plus subtitle style.
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerSettingsStorage.kt` — features: subtitle-style. Combine: both sides' new keys.
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/SubtitleAppearance.kt` — features: subtitle-style. Combine: Nuvio's ASS style model uses the Plus outline repair (`normalizeSubtitleOutlineWidth`) and the Plus bottom offset range (0..1000).
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/SubtitleModal.kt` — features: device-subtitles. Combine: as PlayerScreenModalHosts.
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/profiles/ProfileRepository.kt` — features: season-downloads. Combine: Plus profile snapshot handling kept, Nuvio's Usenet credentials removed with the profile (`UsenetRepository.removeProfile`).
- [x] `composeApp/src/iosMain/kotlin/com/nuvio/app/features/player/PlayerSettingsStorage.ios.kt` — features: subtitle-style. Combine: both sides' new keys (iOS is not built by Nuvio Plus).
- [x] `iosApp/Configuration/Version.xcconfig` — features: unregistered. Adopt Nuvio: iOS only.

## Nuvio Plus features touched by this release

### subtitle-style — Subtitle brightness, gray colors, wider position range, outline repair

- [x] Decision: Combine (see the conflicts above). Data kept: appearance JSON (brightness), bottom offset 0..1000, outline width (repaired). Nuvio adds ASS/SSA style customisation; it reads the same outline and offset ranges. (keep Plus / adopt Nuvio / combine), data kept (subtitle appearance JSON (brightness), subtitle bottom offset, outline width), tests: SubtitleAppearanceTest, PlusSubtitleMigrationTest
  - changed by Nuvio: `composeApp/src/androidHostTest/kotlin/com/nuvio/app/features/player/SubtitleCuePresenterTest.kt`
  - changed by Nuvio: `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/PlayerSettingsStorage.android.kt`
  - changed by Nuvio: `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/SubtitleCuePresenter.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerSettingsRepository.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerSettingsStorage.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/StyledSubtitle.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/SubtitleAppearance.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/SubtitleAppearanceControls.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/SubtitleAudioModels.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/SubtitleStylePanel.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/PlaybackSubtitleSettings.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/SubtitleAppearanceSettings.kt`
  - changed by Nuvio: `composeApp/src/commonTest/kotlin/com/nuvio/app/features/player/SubtitleAppearanceTest.kt`
  - changed by Nuvio: `composeApp/src/iosMain/kotlin/com/nuvio/app/features/player/PlayerSettingsStorage.ios.kt`
  - Nuvio code that may duplicate or alter this feature:
    ```
    (outlineEnabled && outlineWidth != SUBTITLE_OUTLINE_WIDTH_DEFAULT)
    ) { onStyleChanged(style.copy(outlineWidth = it)) }
    ?: SubtitleStyleState.DEFAULT.outlineWidth).coerceIn(subtitleOutlineWidthRange),
    assertFalse(SubtitleStyleState(outlineWidth = 4, outlineEnabled = false).usesStyledOverlay)
    assertFalse(SubtitleStyleState(outlineWidth = SUBTITLE_OUTLINE_WIDTH_DEFAULT).usesStyledOverlay)
    assertTrue(SubtitleStyleState(outlineWidth = 4).usesStyledOverlay)
    fun customOutlineWidthUsesStyledOverlay() {
    internal val subtitleOutlineWidthRange: IntRange = 1..5
    onValueChange = { onStyleChanged(style.copy(outlineWidth = it)) },
    outlineWidth = (PlayerSettingsStorage.loadSubtitleOutlineWidth()
    outlineWidth = (stored.outlineWidth ?: defaults.outlineWidth).coerceIn(subtitleOutlineWidthRange),
    outlineWidth = outlineWidth,
    outlineWidth = style.outlineWidth.coerceIn(subtitleOutlineWidthRange),
    stringResource(Res.string.subtitle_outline_width), style.outlineWidth, subtitleOutlineWidthRange, 1,
    val outline = with(density) { (style.outlineWidth.dp * scale).toPx() } / 2f
    ```

### player-engines — Brightness and offsets in ExoPlayer and mpv, HDR-safe subtitle dimming

- [x] Decision: Combine: brightness and offsets unchanged in ExoPlayer and mpv; Nuvio's ASS override and night mode (ExoPlayer only) added; mpv-android-lib 0.2.1 -> 0.2.2 comes with Nuvio; MPV picture tuning (#160) kept. (keep Plus / adopt Nuvio / combine), data kept (none), tests: device matrix: subtitles on ExoPlayer and mpv, SDR/HDR
  - changed by Nuvio: `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/PlayerEngine.android.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerEngine.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerModels.kt`
  - Nuvio code that may duplicate or alter this feature:
    ```
    mpv.command("loadfile", sourceUrl.toMpvSource(), "replace")
    mpv.command("loadfile", sourceUrl.toMpvSource(), "replace", "-1", startOption)
    val replacedSource = replacedUrl?.toMpvSource()
    val source = originalUrl.toMpvSource()
    ```

### subtitle-gestures — Move subtitles by swipe or two fingers, pinch to resize

- [x] Decision: Keep Plus: gesture state untouched; Nuvio's surface now sits inside the Plus touch-bounds provider. (keep Plus / adopt Nuvio / combine), data kept (font size and bottom offset (shared with subtitle-style)), tests: device matrix: gestures do not fight seek and brightness swipes, SubtitlePinchGestureTest
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeState.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeUi.kt`

### device-subtitles — Load a subtitle file from the device (charset detection, language from name)

- [x] Decision: Keep Plus: device subtitle loading, charset detection and delay unchanged; Nuvio removed only the add-on subtitle fetch button, auto sync now also skips non-HTTP (device) subtitles. (keep Plus / adopt Nuvio / combine), data kept (Private filesDir/local-subtitles copies per profile, work and video; SHA-256 identity; per-video device selection in track preferences; delay uses existing per-video delay storage.), tests: SubtitleAppearanceTest (language from file name)
  - changed by Nuvio: `composeApp/src/androidMain/kotlin/com/nuvio/app/features/addons/AddonPlatform.android.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerAutoSyncAdapter.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerRuntimeAutoSync.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenModalHosts.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeUi.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/SubtitleModal.kt`
  - Nuvio code that may duplicate or alter this feature:
    ```
    * subtitles of other films dropped from 6 to 1, with no fewer files fixed.
    /** mpv: the subtitle's cues come from its file, as mpv shows them without the sidecar. */
    ```

### download-location — Download folder (SAF), .part files with resume, Wi-Fi only, free space check (playback of content:// downloads included)

- [x] Decision: Keep Plus: storage, .part resume, Wi-Fi only and free space paths unchanged; Nuvio's changes are add-on subtitle loading and iOS. (keep Plus / adopt Nuvio / combine), data kept (download records (targetFolderUri, wifiOnly), download_preferences, transfer store documentUri; subtitlePolicy snapshot and allSubtitleLanguages), tests: PlusDownloadsMigrationTest, DownloadSubtitlesTest, DownloadsTransferWorkerTest, AndroidDownloadLifecycleTest, DownloadFreeSpaceTest, PlusWifiOnlySchedulingTest
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadsRepository.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadsScreen.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/AddonSubtitleLoader.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeEffects.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeTrackActions.kt`
  - changed by Nuvio: `composeApp/src/iosMain/kotlin/com/nuvio/app/features/downloads/DownloadsPlatformDownloader.ios.kt`

### season-downloads — Download a season: queue, quality matching, background chaining on Android 14+

- [x] Decision: Keep Plus: season queue and holds unchanged; the profile change only adds Usenet cleanup. (keep Plus / adopt Nuvio / combine), data kept (season_queue, season_queue_holds (Build 15: pause all, paused seasons)), tests: SeasonStreamMatcherTest, PlusDownloadsMigrationTest, ProfileDeletedQueueCleanupTest, ProfileDeletedDataCleanupTest
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/profiles/ProfileRepository.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/streams/StreamsScreen.kt`
  - Nuvio code that may duplicate or alter this feature:
    ```
    assertEquals("Built-in Usenet|movie.2020.1080p.bluray-other", played.behaviorHints.bingeGroup)
    assertEquals(BuiltInUsenetService.bingeGroup("Show.S01E03.1080p.WEB-DL-GRP"), restored.behaviorHints.bingeGroup)
    behaviorHints = StreamBehaviorHints(bingeGroup = bingeGroup(title, series), videoSize = size?.takeIf { it > 0 }),
    bingeGroup = bingeGroup(title, series),
    bingeGroup = listed.behaviorHints.bingeGroup,
    bingeGroup = prepared.behaviorHints.bingeGroup,
    fun bingeGroup(title: String?, series: Boolean = true): String? {
    fun group(title: String) = BuiltInUsenetService.bingeGroup(title)
    preferredBingeGroup = played.behaviorHints.bingeGroup, preferBingeGroupInSelection = true, bingeGroupOnly = true)
    val addon = stream(addonName = "AddonA", url = "https://example.com/a.m3u8", name = "720p", bingeGroup = null)
    ```

### library-downloads — Downloads tab in the library with posters and progress

- [x] Decision: Combine: Nuvio's calendar added to the library header; downloads stay inside the library. (keep Plus / adopt Nuvio / combine), data kept (none (reads download records and the season queue)), tests: LibraryDownloadEntriesTest, LibraryDownloadsJourneyTest
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/AppShellComponents.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/MainAppContent.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/library/LibraryScreen.kt`

### updater — In-app updates from the fork: stable/beta channels, ABI and signature checks

- [x] Decision: Keep Plus: the updater config generation in composeApp/build.gradle.kts unchanged; Nuvio's change there is the Usenet and sherpa-onnx packaging. (keep Plus / adopt Nuvio / combine), data kept (nuvio_updater preferences (channel, ignored tag)), tests: PlusUpdatesTest, PlusUpdateChannelsTest, PlusAppUpdaterControllerTest, AppUpdaterControllerTest, UpdateArchiveCheckTest, UpdateArchiveCheckPackageManagerTest
  - changed by Nuvio: `composeApp/build.gradle.kts`

### identity — Package com.nuvio.app.plus, launcher name, signing, version code, Android 9+

- [x] Decision: Keep Plus: application id, launcher name property, version code, minSdk property and NDK version unchanged. Nuvio's manifest adds a gold launcher alias (disabled by default) and an optional Wi-Fi feature. (keep Plus / adopt Nuvio / combine), data kept (everything: releases are signed with the release key 99c0a98c...1e35 (v3, lineage from the old public key 40335e31...f48a, which signs only CI test builds); changing package or key means a reinstall), tests: CI update check of test builds (package, certificate, version code) against custom-12, CI sign job (test builds, old public key, v2 scheme), CI emulator update test, release-verify (v3 only, pinned certificate, lineage, contents equal to the tested APKs), release-upgrade (emulators: move from the previous release and from build 12, data kept, foreign keys refused), test_workflow_policy.py, test_release_verify.py
  - changed by Nuvio: `androidApp/build.gradle.kts`
  - changed by Nuvio: `androidApp/src/main/AndroidManifest.xml`

### account-and-sync — Official Nuvio account server for sign-in and settings sync

- [x] Decision: Keep Plus: Nuvio's AddonPlatform change is the network error text; account server unchanged. (keep Plus / adopt Nuvio / combine), data kept (account session; synced settings (see subtitle-style outline repair)), tests: device matrix: sign in, sync settings, SecureBackendFallbackTest
  - changed by Nuvio: `composeApp/src/androidMain/kotlin/com/nuvio/app/features/addons/AddonPlatform.android.kt`
  - changed by Nuvio: `composeApp/src/iosMain/kotlin/com/nuvio/app/features/addons/AddonPlatform.ios.kt`

### arabic — Arabic texts for Plus features and the 46 texts missing in Nuvio 1.0.0

- [x] Decision: Combine: Arabic for all 497 new texts, 12 obsolete Arabic keys removed; Nuvio's new Hebrew alias (values-iw) and Traditional Chinese folder accepted in the locale test; Turkish %1 placeholders fixed to %1$s / %1$d. (keep Plus / adopt Nuvio / combine), data kept (none), tests: CI: build fails on duplicate resource names, PlusReferenceScreenshotsEnglishPhoneTest, PlusReferenceScreenshotsArabicPhoneTest, PlusReferenceScreenshotsEnglishTabletTest, PlusReferenceScreenshotsArabicTabletTest, CI: all locale resource names, format arguments, system language registration, Indonesian alias parity
  - changed by Nuvio: `composeApp/src/androidMain/res/xml/locale_config.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-ar/strings.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-bg/strings.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-he/strings.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-hu/strings.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-in/strings.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-nb/strings.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-pl/strings.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-sk/strings.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-ta/autosync_toast_strings.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-ta/strings_main_001.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-ta/strings_main_005.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-ta/strings_main_015.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values/strings.xml`

### addon-link-confirmation — Add-on links ask before installing

- [x] Decision: Keep Plus: links still ask before installing. (keep Plus / adopt Nuvio / combine), data kept (none (nothing stored until the user confirms)), tests: composeApp/src/commonTest/kotlin/com/nuvio/app/features/addons/AddonLinkConfirmationTest.kt
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/MainAppContent.kt`
  - Nuvio code that may duplicate or alter this feature:
    ```
    AddonInstallModalState.Success(result.manifest.name)
    data class TrackingConsentRequired(val manifest: AddonManifest) : AddAddonResult
    installModalState = AddonInstallModalState.Checking
    is AddAddonResult.Error -> AddonInstallModalState.Error(result.message)
    is AddAddonResult.Success -> {
    is AddAddonResult.TrackingConsentRequired -> null
    is AddAddonResult.TrackingConsentRequired -> {
    private fun installManifest(manifestUrl: String, manifest: AddonManifest): AddAddonResult {
    return AddAddonResult.Error(getString(Res.string.addon_already_installed))
    return AddAddonResult.Error(getString(Res.string.profile_primary_addons_required))
    return AddAddonResult.TrackingConsentRequired(manifest)
    suspend fun installWithTrackingConsent(manifest: AddonManifest): AddAddonResult {
    ```

### subtitle-parser-worst-case — Subtitle parsers stay fast on malformed files

- [x] Decision: Combine (see the conflict above); SubtitleParserWorstCaseTest still applies. (keep Plus / adopt Nuvio / combine), data kept (none), tests: composeApp/src/commonTest/kotlin/com/nuvio/app/features/player/SubtitleParserWorstCaseTest.kt
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/autosync/AutoSyncSubtitleCueParser.kt`
  - Nuvio code that may duplicate or alter this feature:
    ```
    
    !(current?.protocol == URLProtocol.HTTPS && next?.protocol == URLProtocol.HTTP)
    !(estimate.separation >= requiredSeparation) &&
    !(estimate.speechSeconds >= MIN_SPEECH_SECONDS) -> "Too little detected speech (need ${MIN_SPEECH_SECONDS.toInt()}s)"
    !(knownFrames >= START_MIN_KNOWN_FRAMES && startsAgree(segments, estimate, track, requiredSeparation - ACCEPT_SEPARATION)) ->
    !(sourceUrl.startsWith("https://", true) || sourceUrl.startsWith("http://", true))
    !PlayerPlaybackNetworking.isBrowserUserAgent(
    !ServerItemRef.isServerId(item.id) &&
    !addon.enabled -> stringResource(Res.string.addons_badge_disabled)
    !allowAmbiguousMargin &&
    !confirmedByBothHalves(segments, estimate, track) -> "Timing does not agree across both halves of the analysed audio"
    !container.isNullOrBlank() -> container.uppercase()
    !credible -> 0
    !fast -> Prefetch.OFF
    !fullDialogue
    ```

### playback-credential-tls — Playback sends credentials only to servers with a valid certificate

- [x] Decision: Combine (see the conflict above): the User-Agent fallback uses the credential-aware connection. (keep Plus / adopt Nuvio / combine), data kept (none), tests: composeApp/src/androidHostTest/kotlin/com/nuvio/app/features/player/PlaybackTlsTest.kt, composeApp/src/androidHostTest/kotlin/com/nuvio/app/features/player/PlaybackRedirectCredentialsTest.kt
  - changed by Nuvio: `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/PlayerPlaybackNetworking.kt`

### safe-network-logging — Redact configured addon, catalog and plugin URLs from runtime logs

- [x] Decision: Keep Plus: redaction unchanged; the new Usenet log line was reviewed (redactUrls keeps scheme and host only) and recorded in test_no_secret_logging.py. (keep Plus / adopt Nuvio / combine), data kept (none; removes potentially credential-bearing log output), tests: test_no_secret_logging.py; static review of actual call sites and alias regressions
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/addons/AddonRepository.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/MetaDetailsRepository.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/streams/StreamSearchSessions.kt`
  - changed by Nuvio: `composeApp/src/fullCommonMain/kotlin/com/nuvio/app/features/plugins/runtime/network/FetchBridge.kt`

### bounded-caches — In-memory caches have a size limit and are safe to use from several coroutines

- [x] Decision: Keep Plus: BoundedCache use unchanged in all three files (counted before and after the merge). (keep Plus / adopt Nuvio / combine), data kept (none (memory only)), tests: composeApp/src/commonTest/kotlin/com/nuvio/app/core/cache/BoundedCacheTest.kt, composeApp/src/androidHostTest/kotlin/com/nuvio/app/features/details/MetaDetailsPosterNavigationTest.kt
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/ImdbEpisodeRatingsRepository.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/MetaDetailsRepository.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/tmdb/TmdbMetadataService.kt`

### content-languages — Content languages chosen per field (titles, descriptions, episode titles, genres, posters, backdrops and logos, fallback), independent of the app language

- [x] Decision: Keep Plus: content-language reads unchanged in all five files (counted before and after the merge). (keep Plus / adopt Nuvio / combine), data kept (plus_content_languages (profile-scoped string in nuvio_tmdb_settings; absent = automatic, the previous behaviour; not in the account sync)), tests: composeApp/src/commonTest/kotlin/com/nuvio/app/features/tmdb/ContentLanguagesTest.kt, composeApp/src/androidHostTest/kotlin/com/nuvio/app/features/tmdb/ContentLanguagesRepositoryTest.kt, composeApp/src/commonTest/kotlin/com/nuvio/app/features/home/HomeHeroContentLanguagesTest.kt, composeApp/src/commonTest/kotlin/com/nuvio/app/features/tmdb/CatalogContentLanguagesTest.kt, composeApp/src/commonTest/kotlin/com/nuvio/app/features/tmdb/ContentLanguageSurfacesTest.kt
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/catalog/CatalogScreen.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/home/components/HomeContinueWatchingSection.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/home/components/HomePosterCard.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/home/components/PosterGrid.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/tmdb/TmdbMetadataService.kt`
  - Nuvio code that may duplicate or alter this feature:
    ```
    "ass", "ssa" -> SubtitleFormatBadge.ASS
    "dvb_subtitle", "dvbsub" -> SubtitleFormatBadge.DVB
    "dvd_subtitle", "dvdsub" -> SubtitleFormatBadge.VOBSUB
    "hdmv_pgs_subtitle", "pgssub" -> SubtitleFormatBadge.PGS
    MimeTypes.APPLICATION_DVBSUBS in mimeTypes -> SubtitleFormatBadge.DVB
    MimeTypes.APPLICATION_PGS in mimeTypes -> SubtitleFormatBadge.PGS
    MimeTypes.APPLICATION_VOBSUB in mimeTypes -> SubtitleFormatBadge.VOBSUB
    SubtitleFormatChip(label = it.label, selected = selected)
    enum class SubtitleFormatBadge(val label: String) {
    formatBadge = format.subtitleFormatBadge(),
    formatBadge = if (isSubtitle) subtitleFormatBadgeForCodec(codec) else null,
    formatBadge = subtitleFormatBadgeForCodec(bridge.getSubtitleTrackCodec(i)),
    if (isAssSubtitleFormat()) return SubtitleFormatBadge.ASS
    if (useCustomSubtitles) return selectedAddonSubtitle?.formatBadge == SubtitleFormatBadge.ASS
    internal fun subtitleFormatBadgeForCodec(codec: String?): SubtitleFormatBadge? =
    ```

## Nuvio CI and build files

- [x] `.github/PULL_REQUEST_TEMPLATE.md` — not applied (Nuvio Plus keeps its own CI); confirm nothing here is needed. Confirmed: Nuvio's contributor template; Nuvio Plus keeps its own.
- [x] `.github/workflows/android-release.yml` — not applied (Nuvio Plus keeps its own CI); confirm nothing here is needed. Confirmed: Nuvio's own release pipeline; not used by Nuvio Plus.
- [x] `.github/workflows/update-store-source.yml` — not applied (Nuvio Plus keeps its own CI); confirm nothing here is needed. Confirmed: Nuvio's store source; not used by Nuvio Plus.
- [x] `androidApp/build.gradle.kts` — merged; check versions, signing and the Plus build properties. Checked: Nuvio adds Usenet native packaging; Plus identity, minSdk, NDK and custom version properties unchanged (scope-guard note updated).
- [x] `composeApp/build.gradle.kts` — merged; check versions, signing and the Plus build properties. Checked: sherpa-onnx 1.13.8 (SHA-256 pinned) and Usenet library; Plus updater config unchanged.
- [x] `gradle/libs.versions.toml` — merged; check versions, signing and the Plus build properties. Checked: Compose Multiplatform and Material 3 1.13.0, mpv-android-lib 0.2.2; no signing change.
- [x] `native/usenet/android.gradle.kts` — merged; check versions, signing and the Plus build properties. Checked: new Nuvio build script for the Usenet engine; no signing or identity settings.

## Checked by hand (not flagged by the tool)

- [x] Overlap with open pull requests. This branch contains PR #165 (beta.2 sync, with Build 21/#160 merged in), so it merges after #165. #161 (gesture tuning) and #163 (library) will need a rebase after both.
- [x] Nuvio 1.1.0-beta.7 is a pre-release. Merged on the owner's instruction of 2026-12-10 (beta.3 to beta.7 as a second pull request after beta.2).
- [x] Initial pass: new risk-pattern hits (Usenet engine process, system CA list for the engine, audio sync worker threads, gold launcher alias) read and recorded in .github/plus/initial-pass.py.

## Registry gaps (Plus files without a feature entry)

- `composeApp/src/androidMain/kotlin/com/nuvio/app/NuvioApplication.kt`
- `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/MpvSurfaceView.android.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/App.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/DownloadsDestinations.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/core/sync/MediaServerSync.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/core/ui/Components.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/core/ui/DropdownChip.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/addons/AddonEvents.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/addons/AddonModels.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/addons/AddonsScreen.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/addons/TrackingAddonConsentDialog.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/EpisodeRatingsAlignment.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/MetaDetailsScreen.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/SeriesGraphApi.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadActionSheet.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadArtwork.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadDisplay.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadRows.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadSpeeds.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadWatchStatus.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/library/LibraryDisplaySettings.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/library/LibraryRepository.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/library/LibrarySavedContent.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/party/PartyChatContent.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/ExternalPlaybackProgress.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerNextEpisodeAutoPlay.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeParty.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimePlaybackActions.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeSourceActions.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerSourceFallbackRun.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/StyledSubtitleCues.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/search/SearchScreen.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/ServerMessages.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/ServerModels.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/ServerPlayback.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/ServerProvider.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/ServerRepository.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/ServerSync.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/plex/PlexAccountClient.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/plex/PlexArtwork.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/plex/PlexClient.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/plex/PlexMapper.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/plex/PlexModels.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/plex/PlexProvider.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/silo/SiloArtwork.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/silo/SiloClient.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/silo/SiloMapper.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/silo/SiloModels.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/silo/SiloPlayback.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/servers/silo/SiloProvider.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/AppLanguage.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/MediaServersSettingsPage.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/PlexSignInFlow.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/PlexSignInSheet.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/ServerSignInParts.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/ServerSignInSheet.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/SiloSignInFlow.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/SiloSignInSheet.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/watched/WatchedRepository.kt`
- `composeApp/src/iosMain/kotlin/com/nuvio/app/features/player/PlayerEngine.ios.kt`
