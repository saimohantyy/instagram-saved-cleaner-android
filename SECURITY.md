# Security

## Trust model
Instagram credentials exist only inside the app WebView session with
instagram.com. Native code never reads passwords, cookies or tokens, and
logs never contain cookies, tokens or post captions (counts/status only).

## Hardening
- WebView navigation locked to https://*.instagram.com; other navigation is
  blocked, never handed to external apps. Media thumbnails/downloads load
  from Instagram CDN URLs returned by Instagram itself.
- JavaScript enabled only because instagram.com requires it. File access,
  content access, file-URL access and mixed content are disabled. Safe
  Browsing on. Multiple windows and JS-opened windows off.
- Cookies: first-party only, third-party cookies rejected.
- JavascriptInterface surface is one method (`ISCBridge.post`) accepting a
  fixed set of UI event types with primitive fields. It cannot trigger
  native actions beyond updating labels/state; there is no command channel
  from page script to native code. Commands flow native -> injected engine
  only, and the engine is injected only on instagram.com pages.
- `android:allowBackup=false` plus backup/data-extraction rules excluding
  all domains, so the WebView session is never backed up or transferred.
- Cleartext traffic off, networkSecurityConfig forbids cleartext.
- Exported components: only the launcher activity. Only permission: INTERNET.
- Clear session wipes cookies, cache, history, form data and web storage.
- No analytics/crash/ads SDKs. Dependencies: AndroidX core/appcompat and
  Material Components only (see app/build.gradle).

## Reporting
Email saimohanty.dev@gmail.com. Please do not include your Instagram
password or session cookies in reports; they are never needed.

## Permissions (0.1.1)
- INTERNET: instagram.com in the WebView.
- FOREGROUND_SERVICE + FOREGROUND_SERVICE_DATA_SYNC: keep an active unsave
  run alive in the background with a visible progress notification.
- POST_NOTIFICATIONS (Android 13+, asked at run start): that notification.
  Denying it does not stop the run.
- WAKE_LOCK: partial, only during an active run so pacing timers are not
  throttled with the screen off; released on finish/cancel/blocked.
No other permissions. No analytics or third-party SDKs.
