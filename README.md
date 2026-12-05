<div align="center">
  <img src="assets/brand/icon.svg" alt="Streamplus" width="160" />
  <h1>Streamplus</h1>
  <p>A media app for your own sources.</p>
</div>

Streamplus is a modified version of [Nuvio Mobile](https://github.com/NuvioMedia/NuvioMobile),
rebranded in December 2026. It is not affiliated with or endorsed by the Nuvio project.

## Get the app

Releases are published on [this repository's releases page](https://github.com/alejandrokundrah/Streamplus--android/releases).
The in-app updater checks the same place.

## Build

On GitHub: **Actions → Build APK → Run workflow**, then download the `streamplus-debug-apk` artifact.

Locally (needs Android Studio and the Android SDK):

```bash
./gradlew :androidApp:assembleFullDebug
```

## Configuration

Optional keys go in `local.properties` (never commit it):

| Key | Enables |
| --- | --- |
| `TMDB_API_KEY` | Movie and TV metadata and artwork |
| `NUVIO_SUPABASE_URL`, `NUVIO_SUPABASE_ANON_KEY` | Accounts and sync, using your own backend |
| `TRAKT_CLIENT_ID`, `TRAKT_CLIENT_SECRET` | Trakt (redirect URI `streamplus://auth/trakt`) |
| `SIMKL_CLIENT_ID` | Simkl (redirect URI `streamplus://auth/simkl`) |
| `SENTRY_DSN` | Crash reporting |

The `NUVIO_` prefixes are internal property names kept from upstream.

Some components are still downloaded from upstream's public GitHub releases: the Usenet engine,
the iOS torrent engine and the speech models used by audio subtitle sync.

## Brand assets

Sources are in `assets/brand/`. Regenerate icons with `python3 scripts/generate_brand_assets.py`.

## Privacy

No privacy policy has been published yet. Add one here before distributing the app.

## Terms

No terms of use have been published yet.

## FAQ

Nothing here yet.

## License

[GNU General Public License v3.0](./LICENSE), the same as the original project.
