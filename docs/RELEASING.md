# Releasing DevGuard

The release identity is the published certificate
`CN=DevGuard, O=DevHoss, C=US` with SHA-256 fingerprint
`E3:0E:F6:1B:3D:25:43:48:F3:89:D9:A2:AC:DF:12:50:0C:32:54:A7:5D:46:63:04:AB:7C:4A:44:9B:91:3A:B1`
(also printed by `apksigner` for the v1.0.4 release APK). A build signed with any
other key cannot update an existing installation without uninstalling it, which
would erase the user's data.

## The keystore is irreplaceable

The private key in `devguard-release.jks` is the only way to ship updates to the
existing install base. Back it up in at least two secure, offline locations, keep
the passwords in a password manager, and never commit the file or the credentials.
`.gitignore` already excludes `keystore.properties`, `*.jks`, `*.keystore`,
`*.p12` and `*.pfx`.

If the key is lost, users must uninstall and lose their profiles, snapshot and
preferences. Do not generate a replacement key and label it an upgrade.

## Local signing configuration

`app/build.gradle` reads signing values in this order:

1. Environment variables (intended for CI):
   - `ANDROID_KEYSTORE_PATH`
   - `ANDROID_KEYSTORE_PASSWORD`
   - `ANDROID_KEY_ALIAS`
   - `ANDROID_KEY_PASSWORD`
2. The ignored `keystore.properties` file at the repository root:
   ```
   storeFile=devguard-release.jks
   storePassword=...
   keyAlias=devguard
   keyPassword=...
   ```

`keystore.properties.example` shows the shape with placeholders. A release build
fails with a clear message when no complete signing configuration is available;
debug builds and unit tests do not need one.

## Build a signed release locally

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleRelease
```

The APK is written to `app/build/outputs/apk/release/DevGuard-1.1.0.apk`.

## Verify the certificate fingerprint

Compare the keystore certificate with the published v1.0.4 APK (or any previous
release) before publishing:

```bash
keytool -list -v -keystore devguard-release.jks -alias devguard
apksigner verify --verbose --print-certs DevGuard-1.0.4-release.apk
```

Both must print the SHA-256 fingerprint shown at the top of this document. Never
rely on the subject name alone.

## Verify the APK signature and checksum

```bash
apksigner verify --verbose --print-certs app/build/outputs/apk/release/DevGuard-1.1.0.apk
sha256sum app/build/outputs/apk/release/DevGuard-1.1.0.apk
```

## GitHub Actions signing

The manual workflow `.github/workflows/android-release.yml` (`workflow_dispatch`
only) runs the tests, builds and verifies a signed APK and uploads it with its
SHA-256 checksum as a workflow artifact. It never creates a tag or a release.

Configure these repository secrets with `gh secret set <NAME>` (paste the value
when prompted; do not pass secrets on a shared command line):

| Secret | Value |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | The keystore file, base64-encoded: `base64 -w0 devguard-release.jks` |
| `ANDROID_KEYSTORE_PASSWORD` | Store password |
| `ANDROID_KEY_ALIAS` | `devguard` |
| `ANDROID_KEY_PASSWORD` | Key password |

Workflow dispatch runs only on the repository's own branches, so fork pull
requests never receive these secrets.

## Publish a release manually (after review)

1. Merge the reviewed candidate to `main`.
2. Download the verified APK artifact from the workflow run.
3. Create the tag and release explicitly (never from the workflow):
   ```bash
   git tag -a v1.1.0 -m "DevGuard 1.1.0"
   git push origin v1.1.0
   gh release create v1.1.0 DevGuard-1.1.0.apk \
       --repo Devhoss/DevGuard --title "DevGuard 1.1.0" \
       --notes-file docs/releases/v1.1.0.md
   ```
4. Attach the checksum next to the APK and verify the downloaded asset before announcing it.
