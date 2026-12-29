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
4. Collections load automatically after login. Pick one, Start Unsaving. Keep Safe Mode on.

## Login: one-time, then one-tap continue
Log in once inside the app and the session persists in the WebView, so next
launch shows "Continue as @username" and loads collections automatically.
It cannot reuse the Instagram app's login: Android sandboxes each app's
cookies, and Instagram offers no OAuth/API access to saved posts for third
parties. Your password is typed only into Instagram's own page; native app
code never reads or stores it. Session ends on Clear session / log out, or
when Instagram expires it.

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

## Changelog
- 0.1.6: signing secret corrected. The CI debug keystore secret had been
  corrupted during setup, so each CI release was signed with a fresh
  ephemeral key and could not install over the previous one. The secret
  is now the project's stable debug keystore; future CI releases install
  over this build and keep the Instagram login. One uninstall is needed
  when upgrading from v0.1.4/v0.1.5 (ephemeral signers, now gone).
- 0.1.5: login detection now uses session cookie presence (username/token
  scraping missed SPA logins, subtitle stayed "log in once" and collections
  never auto-loaded). Collections auto-load after login and on entering
  Automation/Visual, with retry backoff. Live per-post logs (unsaving/unsaved
  each post with count), Start visibly disabled mid-run, logs non-selectable
  so no stuck Copy/Select toolbar.
- 0.1.4: merged PR #2 auto-reload after login. After Instagram SPA login
  completes, the WebView reloads once so the session is detected and
  collections load automatically without a manual reload. CI now creates
  a release only when the version is bumped (no build-suffix tags).
- 0.1.3: merged PR #1 code-review fixes. Release (minified) builds now
  keep the EngineHost JavaScript bridge instead of stripping it. Reopening
  the app during a background run restores live progress and the
  paused/blocked Resume state instead of overwriting it. Thumbnail cache
  is bounded by bytes (8 MB) with streams/connections closed. The
  foreground service no longer restarts as a zombie after a process kill.
  Dialog and external-link crash guards; gradlew is executable.
- 0.1.2: robustness fix for mid-run timeouts / "Failed to fetch". The
  WebView is never paused during a run (pausing it when switching tabs
  throttled its timers and starved requests). Unsave timeout raised to
  30s; each post retries up to 3 times (3s/8s/20s backoff) before counting
  as a failure; 3 consecutive exhausted posts trip a circuit breaker that
  pauses the run at the exact progress with a Resume button/notification
  instead of burning through the list. Timeout, network, rate-limit,
  checkpoint, expired-session and missing-token failures are distinguished
  in the log with what to do; Resume verifies the session first and
  continues at the failed post. Debug builds now sign with a persistent
  local keystore so they install over previous builds. Cancel is immediate:
  it aborts in-flight requests and interrupts pacing/backoff/rate-limit
  waits, stops the foreground service and notification, and unlocks the UI
  with progress kept.
- Background runs: unsaving continues in a foreground service with a
  progress notification (Pause/Resume/Cancel) after you leave the app.
  Limits: force-stopping the app or aggressive OEM battery killing stops
  it; persisted progress lets you resume. Notification permission is asked
  at run start on Android 13+; denying it hides the notification but the
  run still continues.
- 0.1.1: status-bar inset fix, immersive Instagram tab with full-screen
  toggle, auto-load collections on login, one-tap Continue as @username,
  tab/action lock during runs, Select All / Unselect All toggle, compact
  Visual layout, deduped logs with retry backoff visibility.
- 0.1.0: first Android test build.
