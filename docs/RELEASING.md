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
only) runs the tests, builds a signed APK, verifies its signature, compares the signer's
SHA-256 certificate fingerprint with the published v1.0.4 identity (failing the run on a
mismatch) and uploads the APK with its SHA-256 checksum as a workflow artifact. It never
creates a tag or a release.

Configure these repository secrets with `gh secret set <NAME>` (paste the value
when prompted; do not pass secrets on a shared command line):

| Secret | Value |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | The keystore file, base64-encoded (see below) |
| `ANDROID_KEYSTORE_PASSWORD` | Store password |
| `ANDROID_KEY_ALIAS` | `devguard` |
| `ANDROID_KEY_PASSWORD` | Key password |

Encode the keystore with the command for your shell. The command prints the encoded
keystore to the terminal; that output is the value for `ANDROID_KEYSTORE_BASE64`.
Work in a private terminal, and paste the value only into the authenticated
`gh secret set` prompt. Do not put it into chat, screenshots, logs, shell transcripts,
source control or shared documents.

GNU/Linux:

```bash
base64 -w0 devguard-release.jks
```

Windows (PowerShell):

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes(".\devguard-release.jks"))
```

Workflow dispatch runs only on the repository's own branches, so fork pull
requests never receive these secrets.

## Release order

The workflow shows up in the Actions "Run workflow" picker only after
`.github/workflows/android-release.yml` exists on the repository's default branch.

1. Merge the approved code to `main`.
2. Configure the four repository secrets (see above).
3. Open GitHub Actions, select **Android release candidate** and dispatch it on `main`.
4. Wait until the tests, the signed build and the certificate-fingerprint verification pass.
   A wrong key fails the run with
   `Release signing certificate does not match the published v1.0.4 identity.`
5. Download and inspect the APK/checksum artifact from that run.
6. Only then create the release tag and GitHub Release manually:
   ```bash
   git tag -a v1.1.0 -m "DevGuard 1.1.0"
   git push origin v1.1.0
   gh release create v1.1.0 DevGuard-1.1.0.apk \
       --repo Devhoss/DevGuard --title "DevGuard 1.1.0" \
       --notes-file docs/releases/v1.1.0.md
   ```
   Attach the checksum next to the APK and verify the downloaded asset before announcing it.
   The workflow itself never creates a tag or publishes anything.
