# NuvioRx

**A customizable, Android-only media app.**

NuvioRx brings your own media sources together with discovery, a personal
library, playback, and watch progress in one app. It is built with Kotlin,
Compose Multiplatform, and Android `libmpv`.

> NuvioRx does not provide or host media. You are responsible for the sources
> and services you connect.

## Features

- Add and manage media sources, add-ons, and plugins.
- Browse and organize a personal library, with playback history and watch
  progress.
- Play video with `libmpv`, hardware decoding, subtitle controls, and
  configurable Anime4K quality presets.
- Customize player controls and playback settings.
- Connect supported tracking and media services.
- Review profile watching, saved, upcoming, watched, watch-time, and genre
  insights, and set a custom profile background image URL.
- Optionally use Cloudflare DNS over HTTPS, biometric/device-lock app unlock,
  and password-encrypted settings backups.
- Inspect local redacted debug logs and clear cached metadata without deleting
  watch progress.

Crash reporting is off by default and is available only in builds configured
with a dedicated Nuvio reporting endpoint.

## Download

Get Android APK releases from the [GitHub Releases page](https://github.com/Akuma-Noko/NuvioRX/releases).

The Android release application ID is `com.nuviorx.app`.

## Build from source

You will need JDK 17, Android Studio, and an Android SDK.

```bash
git clone https://github.com/Akuma-Noko/NuvioRX.git
cd NuvioRX
./gradlew :androidApp:assembleFullDebug
```

To build and launch on an emulator or connected device, use:

```bash
./scripts/run-mobile.sh android e full  # emulator
./scripts/run-mobile.sh android p full  # physical device
```

### Runtime configuration

Full builds need the Supabase project URL and anon key in the root
`local.properties` file:

```properties
NUVIO_SUPABASE_URL=https://your-project.supabase.co
NUVIO_SUPABASE_ANON_KEY=your-anon-key
```

Use the configuration supplied for your build. Do not commit `local.properties`
or put a Supabase `service_role` key in the app.

IMDb episode ratings require the build configuration to provide
`IMDB_TAPFRAME_API_BASE_URL`. When it is not configured, episode ratings are
left blank rather than substituted with TMDB ratings.

## Platform support

NuvioRx currently supports Android only.

## License

NuvioRx is distributed under the [GNU General Public License v3.0](./LICENSE).

## Thanks to:

- The [Nuvio Mobile project](https://github.com/NuvioMedia/NuvioMobile) and its
  contributors, whose work this project builds on.
- [mpvRx](https://github.com/Riteshp2001/mpvRx) for its Anime4K implementation
  reference, and the [Anime4K project](https://github.com/bloc97/Anime4K) for
  the shaders.
- The developers of [mpv](https://github.com/mpv-player/mpv),
  [Kotlin](https://github.com/JetBrains/kotlin), [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform),
  AndroidX, and the open-source libraries used by this app.
- The media data, metadata, and service providers whose attribution notices
  appear in the app's **Settings → About → Licenses & Attributions** section.

Their work makes NuvioRx possible. Please see each project's repository and
license for its terms.
