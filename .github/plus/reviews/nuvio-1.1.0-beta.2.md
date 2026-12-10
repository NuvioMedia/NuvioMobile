# Review: Nuvio 1.1.0-beta.2 into `custom-subtitles`

status: pending

<!-- Review in the pull request: write each decision after its box and tick it, then set
status: approved (or rejected). The approval counts only when the owner merges the pull request
with the nuvio-plus/checks and nuvio-plus/review statuses green; the publish gate confirms that
with GitHub. Deleting this file does not skip the review. -->

Nuvio `81f836d40` · common base `511ebd5f` · 132 files changed by Nuvio, 31 of them also by Nuvio Plus.

## Git conflicts (resolve in this branch)

- [ ] `README.md` — features: unregistered
- [ ] `composeApp/src/androidHostTest/kotlin/com/nuvio/app/features/player/SubtitleCuePresenterTest.kt` — features: subtitle-style
- [ ] `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/PlayerEngine.android.kt` — features: player-engines
- [ ] `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/SubtitleCuePresenter.kt` — features: subtitle-style
- [ ] `composeApp/src/commonMain/composeResources/values-he/strings.xml` — features: arabic
- [ ] `composeApp/src/commonMain/kotlin/com/nuvio/app/MainAppContent.kt` — features: library-downloads, addon-link-confirmation
- [ ] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/ImdbEpisodeRatingsRepository.kt` — features: bounded-caches
- [ ] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadsRepository.kt` — features: download-location
- [ ] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadsScreen.kt` — features: download-location
- [ ] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerSettingsRepository.kt` — features: subtitle-style
- [ ] `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/StyledSubtitle.kt` — features: subtitle-style
- [ ] `iosApp/Configuration/Version.xcconfig` — features: unregistered

## Nuvio Plus features touched by this release

### subtitle-style — Subtitle brightness, gray colors, wider position range, outline repair

- [ ] Decision (keep Plus / adopt Nuvio / combine), data kept (subtitle appearance JSON (brightness), subtitle bottom offset, outline width), tests: SubtitleAppearanceTest, PlusSubtitleMigrationTest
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

- [ ] Decision (keep Plus / adopt Nuvio / combine), data kept (none), tests: device matrix: subtitles on ExoPlayer and mpv, SDR/HDR
  - changed by Nuvio: `composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/PlayerEngine.android.kt`

### subtitle-gestures — Move subtitles by swipe or two fingers, pinch to resize

- [ ] Decision (keep Plus / adopt Nuvio / combine), data kept (font size and bottom offset (shared with subtitle-style)), tests: device matrix: gestures do not fight seek and brightness swipes, SubtitlePinchGestureTest
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeState.kt`

### download-location — Download folder (SAF), .part files with resume, Wi-Fi only, free space check (playback of content:// downloads included)

- [ ] Decision (keep Plus / adopt Nuvio / combine), data kept (download records (targetFolderUri, wifiOnly), download_preferences, transfer store documentUri; subtitlePolicy snapshot and allSubtitleLanguages), tests: PlusDownloadsMigrationTest, DownloadSubtitlesTest, DownloadsTransferWorkerTest, AndroidDownloadLifecycleTest, DownloadFreeSpaceTest, PlusWifiOnlySchedulingTest
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadsRepository.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/downloads/DownloadsScreen.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeEffects.kt`
  - changed by Nuvio: `composeApp/src/iosMain/kotlin/com/nuvio/app/features/downloads/DownloadsPlatformDownloader.ios.kt`

### library-downloads — Downloads tab in the library with posters and progress

- [ ] Decision (keep Plus / adopt Nuvio / combine), data kept (none (reads download records and the season queue)), tests: LibraryDownloadEntriesTest, LibraryDownloadsJourneyTest
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/MainAppContent.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/library/LibraryScreen.kt`

### arabic — Arabic texts for Plus features and the 46 texts missing in Nuvio 1.0.0

- [ ] Decision (keep Plus / adopt Nuvio / combine), data kept (none), tests: CI: build fails on duplicate resource names, PlusReferenceScreenshotsEnglishPhoneTest, PlusReferenceScreenshotsArabicPhoneTest, PlusReferenceScreenshotsEnglishTabletTest, PlusReferenceScreenshotsArabicTabletTest, CI: all locale resource names, format arguments, system language registration, Indonesian alias parity
  - changed by Nuvio: `composeApp/src/androidMain/res/xml/locale_config.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-he/strings.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values-pl/strings.xml`
  - changed by Nuvio: `composeApp/src/commonMain/composeResources/values/strings.xml`

### addon-link-confirmation — Add-on links ask before installing

- [ ] Decision (keep Plus / adopt Nuvio / combine), data kept (none (nothing stored until the user confirms)), tests: composeApp/src/commonTest/kotlin/com/nuvio/app/features/addons/AddonLinkConfirmationTest.kt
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

- [ ] Decision (keep Plus / adopt Nuvio / combine), data kept (none), tests: composeApp/src/commonTest/kotlin/com/nuvio/app/features/player/SubtitleParserWorstCaseTest.kt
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

- [ ] Decision (keep Plus / adopt Nuvio / combine), data kept (none; removes potentially credential-bearing log output), tests: test_no_secret_logging.py; static review of actual call sites and alias regressions
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/addons/AddonRepository.kt`

### bounded-caches — In-memory caches have a size limit and are safe to use from several coroutines

- [ ] Decision (keep Plus / adopt Nuvio / combine), data kept (none (memory only)), tests: composeApp/src/commonTest/kotlin/com/nuvio/app/core/cache/BoundedCacheTest.kt, composeApp/src/androidHostTest/kotlin/com/nuvio/app/features/details/MetaDetailsPosterNavigationTest.kt
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/ImdbEpisodeRatingsRepository.kt`
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/tmdb/TmdbMetadataService.kt`

### content-languages — Content languages chosen per field (titles, descriptions, episode titles, genres, posters, backdrops and logos, fallback), independent of the app language

- [ ] Decision (keep Plus / adopt Nuvio / combine), data kept (plus_content_languages (profile-scoped string in nuvio_tmdb_settings; absent = automatic, the previous behaviour; not in the account sync)), tests: composeApp/src/commonTest/kotlin/com/nuvio/app/features/tmdb/ContentLanguagesTest.kt, composeApp/src/androidHostTest/kotlin/com/nuvio/app/features/tmdb/ContentLanguagesRepositoryTest.kt, composeApp/src/commonTest/kotlin/com/nuvio/app/features/home/HomeHeroContentLanguagesTest.kt, composeApp/src/commonTest/kotlin/com/nuvio/app/features/tmdb/CatalogContentLanguagesTest.kt, composeApp/src/commonTest/kotlin/com/nuvio/app/features/tmdb/ContentLanguageSurfacesTest.kt
  - changed by Nuvio: `composeApp/src/commonMain/kotlin/com/nuvio/app/features/tmdb/TmdbMetadataService.kt`

## Nuvio CI and build files

- [ ] `.github/workflows/android-release.yml` — not applied (Nuvio Plus keeps its own CI); confirm nothing here is needed
- [ ] `.github/workflows/update-store-source.yml` — not applied (Nuvio Plus keeps its own CI); confirm nothing here is needed
- [ ] `gradle/libs.versions.toml` — merged; check versions, signing and the Plus build properties

## Registry gaps (Plus files without a feature entry)

- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/debrid/LocalDebridService.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerLayout.kt`
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/trakt/TraktLibraryRepository.kt`
