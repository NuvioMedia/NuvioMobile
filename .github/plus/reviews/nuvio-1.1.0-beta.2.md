# Review: Nuvio 1.1.0-beta.2 into `custom-subtitles`

status: approved

<!-- Review in the pull request: write each decision after its box and tick it, then set
status: approved (or rejected). The approval counts only when the owner merges the pull request
with the nuvio-plus/checks and nuvio-plus/review statuses green; the publish gate confirms that
with GitHub. Deleting this file does not skip the review. -->

Nuvio `81f836d40` · common base `511ebd5f` · 132 files changed by Nuvio, 31 of them also by Nuvio Plus.

## Git conflicts (resolve in this branch)

- [x] `README.md` — features: unregistered. Keep Plus: the Plus README (what differs, features); Nuvio's download links are for the official app.
- [x] `composeApp/src/androidHostTest/kotlin/com/nuvio/app/features/player/SubtitleCuePresenterTest.kt` — features: subtitle-style. Combine: Nuvio's new tests (positions, colours, italics, line numbers) kept; the Plus case "plain cues stay in the Plus overlay without a styled appearance" kept, plus a new test that positioned cues stay native without a styled appearance.
- [x] `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/PlayerEngine.android.kt` — features: player-engines. Combine: mpv primary subtitle uses Nuvio's ASS text parsing (position, colours); the Plus secondary subtitle (upper, no touch area) and its lower cap of 480 for the primary stay; Nuvio's `apply-profile fast` command replaces the option, Plus `sub-use-margins` kept.
- [x] `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/SubtitleCuePresenter.kt` — features: subtitle-style. Combine: Nuvio's positioned, rich cues (StyledSubtitleCues); the Plus rule kept: plain cues are drawn by the Plus overlay even without a styled appearance (brightness, touch to move/resize), while positioned, bitmap or rich cues stay in Media3 unless a styled appearance is chosen.
- [x] `composeApp/src/commonMain/composeResources/values-he/strings.xml` — features: arabic. Adopt Nuvio: Plus had no Hebrew texts of its own (no key of ours is missing from Nuvio's file).
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/MainAppContent.kt` — features: library-downloads, addon-link-confirmation. Combine: add-on links still install only after the Plus confirmation; the new tracking-consent answer of Nuvio is handled after confirming (the consent sheet opens in Add-ons, where the link already navigates).
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/ImdbEpisodeRatingsRepository.kt` — features: bounded-caches. Combine: Nuvio's episode-order remap (external episode list) on the Plus BoundedCache(64).
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadsRepository.kt` — features: download-location. Adopt Nuvio as ported in PR #163 (commit b41e33aee, the four Nuvio library/downloads commits on top of custom-subtitles): identical content, so #163 merges on top cleanly. SAF folder, .part resume, Wi-Fi only and free space code unchanged.
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadsScreen.kt` — features: download-location. Adopt Nuvio's redesign exactly as ported in PR #163 (b41e33aee); the Plus library reorganisation stays in #163.
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerSettingsRepository.kt` — features: subtitle-style. Combine: Plus repairs outline widths synced from an earlier build, then Nuvio's 1..5 slider range applies; Plus bottom offset range (0..1000) kept.
- [x] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/StyledSubtitle.kt` — features: subtitle-style. Combine: Nuvio's cue blocks (top/middle/sides, file colours, outline layout without colours); bottom cues keep the Plus placement (0..1000 bias), touch bounds (now from the drawn box for start/centre/end), brightness (file colours dimmed too) and right-to-left line marks (applied to styled text with spans shifted). Plus outline thickness kept (stroke = 2 × width) so existing subtitles look the same. String overload kept for the settings preview.
- [x] `iosApp/Configuration/Version.xcconfig` — features: unregistered. Adopt Nuvio: iOS only; Nuvio Plus is Android and its versionCode, name and identity are unchanged.

## Nuvio Plus features touched by this release

### subtitle-style — Subtitle brightness, gray colors, wider position range, outline repair

- [x] Decision: Combine (see the conflicts above). Data kept: appearance JSON (brightness), bottom offset 0..1000, outline width (repaired, then 1..5). Nuvio adds an outline width slider in the player panel and settings; it now draws the Plus overlay when the width is not the default, as Nuvio intended. (keep Plus / adopt Nuvio / combine), data kept (subtitle appearance JSON (brightness), subtitle bottom offset, outline width), tests: SubtitleAppearanceTest, PlusSubtitleMigrationTest
  - changed by Nuvio: `composeApp/src/androidHostTest/kotlin/com/nuvio/app/features/player/SubtitleCuePresenterTest.kt`
  - changed by Nuvio: `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/SubtitleCuePresenter.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerSettingsRepository.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/StyledSubtitle.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/SubtitleAppearance.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/SubtitleAppearanceControls.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/SubtitleAudioModels.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/SubtitleAppearanceSettings.kt`
  - changed by Nuvio: `composeApp/src/commonTest/kotlin/com/nuvio/app/features/player/SubtitleAppearanceTest.kt`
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
    outlineWidth = style.outlineWidth.coerceIn(subtitleOutlineWidthRange),
    stringResource(Res.string.subtitle_outline_width), style.outlineWidth, subtitleOutlineWidthRange, 1,
    val outline = with(density) { (style.outlineWidth.dp * scale).toPx() } / 2f
    val outlineWidth: Int = SUBTITLE_OUTLINE_WIDTH_DEFAULT,
    value = style.outlineWidth, valueText = { it.toString() },
    ```

### player-engines — Brightness and offsets in ExoPlayer and mpv, HDR-safe subtitle dimming

- [x] Decision: Combine: brightness and offsets unchanged in ExoPlayer and mpv; mpv now gives the overlay its ASS text so positioned/coloured cues keep their place. mpv-android-lib 0.1.12 -> 0.2.1 comes with Nuvio (#2682); the device matrix in CI covers playback. (keep Plus / adopt Nuvio / combine), data kept (none), tests: device matrix: subtitles on ExoPlayer and mpv, SDR/HDR
  - changed by Nuvio: `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/PlayerEngine.android.kt`

### subtitle-gestures — Move subtitles by swipe or two fingers, pinch to resize

- [x] Decision: Keep Plus: Nuvio only adds add-on player tracking fields to PlayerScreenRuntimeState; gesture state untouched. Only bottom cues are draggable; cues placed elsewhere by the file have no touch area. (keep Plus / adopt Nuvio / combine), data kept (font size and bottom offset (shared with subtitle-style)), tests: device matrix: gestures do not fight seek and brightness swipes, SubtitlePinchGestureTest
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeState.kt`

### download-location — Download folder (SAF), .part files with resume, Wi-Fi only, free space check (playback of content:// downloads included)

- [x] Decision: Combine: the downloads redesign (via #163's port) reads the same records; Plus storage, .part resume, Wi-Fi only and free space paths unchanged. PlayerScreenRuntimeEffects only adds add-on tracking events; iOS change is the 1.0.1 backup flag already merged. (keep Plus / adopt Nuvio / combine), data kept (download records (targetFolderUri, wifiOnly), download_preferences, transfer store documentUri; subtitlePolicy snapshot and allSubtitleLanguages), tests: PlusDownloadsMigrationTest, DownloadSubtitlesTest, DownloadsTransferWorkerTest, AndroidDownloadLifecycleTest, DownloadFreeSpaceTest, PlusWifiOnlySchedulingTest
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadsRepository.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadsScreen.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeEffects.kt`
  - changed by Nuvio: `composeApp/src/iosMain/kotlin/com/nuvio/app/features/downloads/DownloadsPlatformDownloader.ios.kt`

### library-downloads — Downloads tab in the library with posters and progress

- [x] Decision: Combine: library filters (genre, year, watched; remembered list and type) and the downloads screen arrive exactly as #163 ported them; the Plus library reorganisation (one place for downloads, Movies/Series tabs, delete) stays in #163. MainAppContent change is the add-on link only. (keep Plus / adopt Nuvio / combine), data kept (none (reads download records and the season queue)), tests: LibraryDownloadEntriesTest, LibraryDownloadsJourneyTest
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/MainAppContent.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/library/LibraryScreen.kt`

### arabic — Arabic texts for Plus features and the 46 texts missing in Nuvio 1.0.0

- [x] Decision: Combine: Arabic added for every new Nuvio text (library filters and downloads with #163's wording, tracking add-ons, outline width, Plex and Silo); five Arabic texts whose English keys Nuvio removed are dropped (as in #163). Hebrew, Polish, Ukrainian and Chinese from Nuvio; locale_config gains uk and zh. (keep Plus / adopt Nuvio / combine), data kept (none), tests: CI: build fails on duplicate resource names, PlusReferenceScreenshotsEnglishPhoneTest, PlusReferenceScreenshotsArabicPhoneTest, PlusReferenceScreenshotsEnglishTabletTest, PlusReferenceScreenshotsArabicTabletTest, CI: all locale resource names, format arguments, system language registration, Indonesian alias parity
  - changed by Nuvio: `composeApp/src/androidMain/res/xml/locale_config.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-he/strings.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-pl/strings.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values/strings.xml`

### addon-link-confirmation — Add-on links ask before installing

- [x] Decision: Combine: the link still needs the Plus confirmation; afterwards a tracking add-on asks for Nuvio's consent before anything is installed. (keep Plus / adopt Nuvio / combine), data kept (none (nothing stored until the user confirms)), tests: composeApp/src/commonTest/kotlin/com/nuvio/app/features/addons/AddonLinkConfirmationTest.kt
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

- [x] Decision: Keep Plus: false match; the lines listed are from Plex/Silo, cast filmography and other new Nuvio code, not the subtitle parsers. Nuvio's new ASS override parsing (parseMpvSubtitleText) runs on one mpv cue at a time with simple regexes. (keep Plus / adopt Nuvio / combine), data kept (none), tests: composeApp/src/commonTest/kotlin/com/nuvio/app/features/player/SubtitleParserWorstCaseTest.kt
  - Nuvio code that may duplicate or alter this feature:
    ```
    
    !(current?.protocol == URLProtocol.HTTPS && next?.protocol == URLProtocol.HTTP)
    !container.isNullOrBlank() -> container.uppercase()
    !isTalkShowGuestAppearance(it.genreIds.orEmpty(), it.character)
    !timeline.canSeekAnywhere && delivery.startsWith("server_remux") && (source.durationSeconds ?: 0.0) > 0.0 &&
    !videoResolution.isNullOrBlank() -> videoResolution.uppercase().let { if (it.all(Char::isDigit)) "${it}p" else it }
    ""
    "" -> null
    """{"MediaContainer":{"Directory":[
    """{"MediaContainer":{"Metadata":[
    """{"MediaContainer":{"generalDecisionCode":1001,"transcodeDecisionText":"Direct play not available; Conversion OK.",
    """{"MediaContainer":{"totalSize":120,"Metadata":[{
    """{"access_token":"a","refresh_token":"r","expires_in":3600,"user":{"id":"u1","username":"paul","password_change_required":true}}"""
    """{"content_id":"movie-tmdb-603","versions":[{"file_id":"f1","resolution":"1080p","codec_video":"h264","container":"mkv",
    """{"content_id":"movie-tmdb-603","versions":[{"file_id":"f1","resolution":"2160p","codec_video":"hevc","container":"mkv",
    ```

### safe-network-logging — Redact configured addon, catalog and plugin URLs from runtime logs

- [x] Decision: Keep Plus: Nuvio's AddonRepository change adds tracking consent state and an install helper; no new log lines with URLs (checked the diff for log calls with url/token/manifest). (keep Plus / adopt Nuvio / combine), data kept (none; removes potentially credential-bearing log output), tests: test_no_secret_logging.py; static review of actual call sites and alias regressions
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/addons/AddonRepository.kt`

### bounded-caches — In-memory caches have a size limit and are safe to use from several coroutines

- [x] Decision: Combine: ImdbEpisodeRatingsRepository keeps BoundedCache; TmdbMetadataService only adds the talk-show filter and genre_ids. (keep Plus / adopt Nuvio / combine), data kept (none (memory only)), tests: composeApp/src/commonTest/kotlin/com/nuvio/app/core/cache/BoundedCacheTest.kt, composeApp/src/androidHostTest/kotlin/com/nuvio/app/features/details/MetaDetailsPosterNavigationTest.kt
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/ImdbEpisodeRatingsRepository.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/tmdb/TmdbMetadataService.kt`

### content-languages — Content languages chosen per field (titles, descriptions, episode titles, genres, posters, backdrops and logos, fallback), independent of the app language

- [x] Decision: Keep Plus: Nuvio's TmdbMetadataService change (talk-show guest appearances hidden from filmography) does not touch content language code paths. (keep Plus / adopt Nuvio / combine), data kept (plus_content_languages (profile-scoped string in nuvio_tmdb_settings; absent = automatic, the previous behaviour; not in the account sync)), tests: composeApp/src/commonTest/kotlin/com/nuvio/app/features/tmdb/ContentLanguagesTest.kt, composeApp/src/androidHostTest/kotlin/com/nuvio/app/features/tmdb/ContentLanguagesRepositoryTest.kt, composeApp/src/commonTest/kotlin/com/nuvio/app/features/home/HomeHeroContentLanguagesTest.kt, composeApp/src/commonTest/kotlin/com/nuvio/app/features/tmdb/CatalogContentLanguagesTest.kt, composeApp/src/commonTest/kotlin/com/nuvio/app/features/tmdb/ContentLanguageSurfacesTest.kt
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/tmdb/TmdbMetadataService.kt`

## Nuvio CI and build files

- [x] `.github/workflows/android-release.yml` — not applied (Nuvio Plus keeps its own CI); confirm nothing here is needed. Confirmed: iOS beta sideload source for Nuvio's own releases.
- [x] `.github/workflows/update-store-source.yml` — not applied (Nuvio Plus keeps its own CI); confirm nothing here is needed. Confirmed: Nuvio's store-beta.json sideload source; not used by Nuvio Plus.
- [x] `gradle/libs.versions.toml` — merged; check versions, signing and the Plus build properties. Only mpv-android-lib 0.1.12 -> 0.2.1 (Nuvio #2682); recorded in docs/plus/build15/scope-guard.json. No signing or identity change.

## Checked by hand (not flagged by the tool)

- [x] Overlap with open pull requests. #163: the downloads/library files equal its port commit b41e33aee, so only its own commits remain; values-ar/strings.xml and docs/plus/build15/initial-pass.md will need a small rebase (both add at the same place; generated table re-run). #160 (MPV picture controls) and #161 (gesture tuning) touch PlayerEngine.android.kt and StyledSubtitle.kt and will need a rebase after this merge. #162 and #164: no overlap.
- [x] Nuvio 1.1.0-beta.2 is a pre-release. Merged on the owner's instruction of 2026-12-10 to catch up with Nuvio; beta.3 to beta.7 follow in a separate pull request.
- [x] PortKit upstream base moves to 1.1.0-beta.2 (81f836d4); inventory, matrix, feature records and the initial-pass table regenerated.

## Registry gaps (Plus files without a feature entry)

- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/debrid/LocalDebridService.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerLayout.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/trakt/TraktLibraryRepository.kt`
