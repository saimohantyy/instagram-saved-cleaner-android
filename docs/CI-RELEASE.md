# CI auto-release

Every merge to `main` that touches the app (`app/**`, Gradle files, or the
workflow itself) triggers `.github/workflows/release.yml`: unit tests run,
a debug APK is built by GitHub Actions, and a GitHub Release is published
with the APK attached. Docs-only pushes do not release. A manual run is
available under Actions > "Auto release on main" > Run workflow.

## Versioning

`versionName`/`versionCode` come from `app/build.gradle`. The release tag is
`v<versionName>` if that tag is free, otherwise
`v<versionName>-build.<run_number>`. So merging without a version bump still
releases (as a build-suffixed pre-release) instead of failing on a duplicate
tag. Bump `versionName`/`versionCode` in the PR when you want a clean
versioned release.

## Signing secret (do this once)

CI runners are ephemeral. Without a secret, each run generates a new debug
keystore, the APK signature changes every release, and Android refuses to
install the new APK over the old one (uninstall first, Instagram login lost).
The workflow therefore restores a stable debug keystore from a repo secret
when present, and warns in the release notes when it is absent.

The keystore to use is the existing `.local/debug.keystore` (the one all
v0.1.x APKs were signed with). It already uses the standard debug
credentials Gradle's debug signing config expects: store password `android`,
alias `androiddebugkey`, key password `android`. No password secrets are
needed. Never commit the keystore file; `.gitignore` already excludes
`*.keystore`.

### Option A: GitHub CLI

From the project folder on a machine that has `.local/debug.keystore`:

```sh
base64 -w0 .local/debug.keystore | gh secret set ISC_DEBUG_KEYSTORE_BASE64 --repo saimohantyy/instagram-saved-cleaner-android
```

On macOS, `base64 -i .local/debug.keystore | tr -d '\n' | gh secret set ...`.
On Windows PowerShell:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes(".local\debug.keystore")) | gh secret set ISC_DEBUG_KEYSTORE_BASE64 --repo saimohantyy/instagram-saved-cleaner-android
```

### Option B: GitHub web UI

1. Encode the keystore as one line of base64 (commands above, without the
   `gh secret set` part; or any base64 encoder, output must be a single line
   with no spaces).
2. Repo > Settings > Secrets and variables > Actions > New repository secret.
3. Name: `ISC_DEBUG_KEYSTORE_BASE64`, value: the base64 line. Save.

### Verify

Trigger a release (merge to main, or Actions > Run workflow) and check the
"Restore debug keystore from secret" step log says the signature matches
previous releases, and the release notes no longer carry the signature
warning. Optionally compare fingerprints:

```sh
keytool -list -v -keystore .local/debug.keystore -storepass android -alias androiddebugkey
```

### If the keystore is lost or rotated

Generate a new one and update the secret. From that release on, signatures
are stable again, but users of older builds must uninstall once before
installing the new-signed APK. Keep a private backup of
`.local/debug.keystore` (password manager attachment or encrypted drive);
it is the app's update identity until a real release keystore exists.

## Notes and risks

- Every qualifying push to main publishes a public pre-release. That is the
  point, but it means broken code merged to main becomes a public release;
  unit tests gate the build, lint is non-blocking.
- Builds depend on Google Maven/Maven Central availability; a 429/rate-limit
  fails the run and no release is created. Re-run the workflow from the
  Actions tab; tag derivation is rerun-safe.
- `gradlew` in this repo is a stub and the wrapper jar has no Main-Class,
  so the workflow invokes `GradleWrapperMain` via classpath. Regenerating a
  standard wrapper (`gradle wrapper --gradle-version 8.7`) would let CI and
  contributors use `./gradlew` normally; do that as a separate change.
- This publishes debug-signed builds. A Play Store / F-Droid release needs a
  proper release keystore and `assembleRelease` signing config; that is a
  separate step, and its keystore must be backed up even more carefully.
