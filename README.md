# Instagram Saved Cleaner for Android

Bulk unsave your Instagram saved posts and collections from your phone, with
account-safe Safe Mode pacing. Free and open source (GPL-3.0). Android
companion to the Chrome extension of the same name.

## Features
- Automation Mode: All posts or one custom collection, batch progress,
  pause/resume/cancel, progress saved on device across app closes.
- Visual Explorer: collections with covers and counts, grid preview,
  multi-select / select all, download selected media, unsave selected.
- Speed modes: Safe Mode 1.2s delay (default, recommended), Normal, Turbo.
- Live logs, visible 60s rate-limit (429) countdown, blocked/resume state,
  collection load error with Retry.
- Localised key UI: English, Portugues (Brasil), Turkce, Espanol, Francais,
  Russkiy, Deutsch.

## Privacy and security
- You log in to Instagram inside the app's WebView. Your password goes only
  to Instagram; native app code never reads, stores or transmits it.
- Cookies/session stay in the WebView. Clear session wipes cookies, cache
  and web storage. Backups are disabled and exclude all app data.
- No analytics, no telemetry, no ads, no third-party SDKs. Network traffic
  goes to instagram.com (and Instagram's media CDN for thumbnails/downloads).
- The only Android permission is INTERNET. See SECURITY.md.
- Optional feedback opens a Google Form prefilled with app version and last
  run count only; nothing is submitted unless you press Submit.

## Install (APK)
Source: https://github.com/saimohantyy/instagram-saved-cleaner-android

1. Download the APK from Releases (signed release APKs will be published there; debug APKs are for testing), or build it yourself below.
2. Open it on your phone and allow install from your browser/files app.
3. Open the app, log in to Instagram in the Instagram tab.
4. Automation tab: Load collections, pick one, Start Unsaving. Keep Safe Mode on.

## Build from source
Requires JDK 17 and Android SDK (platform 35, build-tools 35).
```
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest lintDebug
```

## Notes
- Instagram can soft-limit accounts that act too fast. Safe Mode is slower
  on purpose. For very large cleanups, let it take breaks.
- Independent tool, not affiliated with, endorsed by, or sponsored by
  Instagram or Meta. Instagram is a trademark of Meta Platforms, Inc.
- Support: saimohanty.dev@gmail.com or Instagram @sai.mohantyy.

## License
GPL-3.0. See LICENSE. Forks that are distributed must stay open source.
