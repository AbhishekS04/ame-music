# Publishing Ame to Official F-Droid (`fdroiddata`)

This repository is configured with a dedicated `foss` product flavor (`prodFoss`) so the official F-Droid build complies with F-Droid's Inclusion Policy while keeping the `prodFull` GitHub release unchanged.

## What `prodFoss` Changes

| Feature | `prodFull` (GitHub Releases) | `prodFoss` (F-Droid) |
|---|---|---|
| Google Cast (`play-services-cast-framework`) | Enabled | Disabled (stubbed) |
| Google Drive Backup (`play-services-auth`) | Enabled | Disabled (local export/import remains) |
| Sentry Crash Telemetry (`io.sentry`) | Enabled (user-toggleable) | Disabled (local crash log remains) |
| In-App GitHub APK Updater + `REQUEST_INSTALL_PACKAGES` | Enabled | Disabled (updates via F-Droid) |
| Google DependencyInfo signing block | — | Disabled (`dependenciesInfo` off for reproducible builds) |

## Metadata & Recipe Files

- Fastlane store metadata: `fastlane/metadata/android/en-US/` (`title.txt`, `short_description.txt`, `full_description.txt`, `changelogs/`, `images/icon.png`)
- F-Droid build recipe: `fdroid/com.abhishek.ame.music.yml`

## Local Verification Commands

Run the same checks F-Droid runs before opening a Merge Request:

```bash
# 1. Build both full and foss release APKs and run unit tests
./gradlew :app:testDevFullDebugUnitTest :app:testDevFossDebugUnitTest
./gradlew :app:assembleProdFossRelease

# 2. Scan the FOSS APK for proprietary classes / extra signing blocks (must report 0 problems)
fdroid scanner -e -v app/build/outputs/apk/prodFoss/release/app-prod-foss-universal-release-unsigned.apk
```

## Submitting to Official F-Droid

1. Tag and push a clean release commit on GitHub (updating `fdroid/com.abhishek.ame.music.yml` `versionName`, `versionCode`, and `commit` to match the tag).
   Note: F-Droid normally prefers a non-beta stable tag (for example `v0.1.7`) for initial submission.
2. Fork `https://gitlab.com/fdroid/fdroiddata`.
3. Copy `fdroid/com.abhishek.ame.music.yml` into `metadata/com.abhishek.ame.music.yml` in your `fdroiddata` fork.
4. Run `fdroid lint com.abhishek.ame.music` and `fdroid readmeta` in your `fdroiddata` clone, then open a Merge Request against `fdroid/fdroiddata`.
5. Optional: To enable **Reproducible Builds** (signed with your own release key instead of F-Droid's key), add `Binaries:` pointing to the matching `prodFossRelease` APK on GitHub Releases and `AllowedAPKSigningKeys:` with your keystore's SHA-256 certificate fingerprint.
