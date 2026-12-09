# DevGuard

**Developer control. Simplified.**

<p align="center">
  <img src="docs/icon.png" width="104" alt="DevGuard app icon">
</p>

DevGuard is a small, offline Android utility that gives you one-tap control over the three
developer settings that everyday apps complain about:

| Setting | Android global setting | Availability |
|---|---|---|
| Developer Options | `development_settings_enabled` | Android 8.0+ |
| USB Debugging | `adb_enabled` | Android 8.0+ |
| Wireless Debugging | `adb_wifi_enabled` | Android 11+ |

It is a framework-only Java app: no backend, no accounts, no analytics, no ad libraries and
no `INTERNET` permission. It makes no network requests at all; the only network-related
declaration is `ACCESS_NETWORK_STATE`, used to ask Android whether a Wi-Fi transport exists.
Everything happens on the device through `Settings.Global` and the one-time
`WRITE_SECURE_SETTINGS` grant.

- Package: `com.devhoss.devguard`
- Min SDK 26 (Android 8.0), target/compile SDK 35
- Native Views + XML, `TileService`, three `AppWidgetProvider`s
- Version 1.1.0 (release candidate) · Release APK: ~270 KB

---

## What it does

### Safe Mode

- Captures the current development configuration **once** and never overwrites it just because
  Safe Mode is activated again (explicit save/replace/forget lives in *Saved configuration*).
- Turns Wireless Debugging off, then USB Debugging, then Developer Options.
- Reads every setting back and reports anything that did not change, instead of claiming success.

### Development Mode

- Restores Developer Options first, then USB and Wireless debugging **exactly as the snapshot
  recorded them** — never "turn everything on".
- If no snapshot exists, only Developer Options is enabled; debugging is left alone.
- The result is always read back from the device and reported as one of three states: **success**,
  **partial** (the mode changed but a setting did not) or **failure** (nothing changed). A refused
  USB or Wireless write is never reported as a successful restore.

### Surfaces

- **Dashboard** with live state, three rows and switches, snapshot card and setup card.
- **Quick Settings tile** that switches modes without opening the app, with lock-screen unlock
  handling and correct active/inactive state.
- **Pill widget** (2×1): the DEVGUARD wordmark and a miniature switch — tap the pill anywhere to
  switch between Safe and Development Mode. It follows the cell it is given: in tall cells the pill
  turns upright (LED at the top, label running down the card, switch at the bottom edge), with a
  shorter variant for the smallest rotated cells.
- **Compact widget** (2×2): brand header with status LEDs, an LCD mode readout and the one-tap
  mode action. A tall composition keeps the header at the top, the LCD centred and the action key
  at the bottom when the launcher gives it a narrow, tall cell.
- **Expanded widget** (4×3): brand header with an LCD mode chip, all three settings with individual
  switches plus the mode action. Its tall composition gives every row a 48dp touch target.
- **Widget surface** — *Default* (solid card) or *Clear* (transparent glass, no fill, so the
  wallpaper shows through), each with an optional **Specular highlight rim**: a brighter edge
  plus a thin top-edge reflection. Pill, compact and expanded widgets follow the choice instantly.
- Widgets select their layout from the exact cell sizes the launcher reports (Android 12+
  `OPTION_APPWIDGET_SIZES`), falling back to the reported min/max bounds on older hosts.

All surfaces read the same `DevSettings` controller and are refreshed through `RefreshCenter`
after every write, so the dashboard, tile and widgets always mirror the real system state.
A `ContentObserver` keeps the dashboard honest when settings change elsewhere.

---

## Build

Requirements: JDK 17+ (JDK 21 works), Android SDK Platform 35 and Build-Tools 35.0.0.

```bash
cd devguard

# Debug APK  -> app/build/outputs/apk/debug/DevGuard-1.1.0.apk
./gradlew assembleDebug

# Release APK -> app/build/outputs/apk/release/DevGuard-1.1.0.apk
./gradlew assembleRelease
```

`dist/` keeps the historical APKs of earlier releases. The current candidate is built from
source or downloaded from GitHub Releases.

`local.properties` points at `X:/Android/Sdk` on this machine; change `sdk.dir` if your SDK
lives elsewhere. Release signing reads `keystore.properties` + `devguard-release.jks` locally,
or the `ANDROID_KEYSTORE_PATH` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` /
`ANDROID_KEY_PASSWORD` environment variables in CI. See [`docs/RELEASING.md`](docs/RELEASING.md).

---

## Install

**Easiest method:** download the latest signed release APK from the
[GitHub Releases](https://github.com/Devhoss/DevGuard/releases) page directly to your phone,
open it, and install. No computer or ADB is needed for the install itself.

**ADB method** (alternative, from a computer, for a locally built APK):

```bash
# from the repository root, after ./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/DevGuard-1.1.0.apk
adb shell pm grant com.devhoss.devguard android.permission.WRITE_SECURE_SETTINGS
```

`android.permission.WRITE_SECURE_SETTINGS` is a protected permission: Android has no runtime
dialog for it. Grant it once from a computer with USB debugging enabled. It survives reboots
and app updates until it is revoked or the app is uninstalled.

The app shows the same command on its setup screen with a copy button and a *Check permission*
action, so nothing needs to be typed by hand. No wireless debugging, Shizuku or root is required
for setup.

> Note: after you activate Safe Mode, USB debugging is off — that is the point. To grant the
> permission again later you have to switch USB debugging back on from Android Settings. The app
> can restore it with one tap as long as the permission is still granted.

---

## Project structure

```
app/src/main/java/com/devhoss/devguard/
  DevSettings.java            Single source of truth: read / write / verify the three settings
  Snapshot.java               Immutable snapshot model (versioned JSON)
  SnapshotStore.java          Private SharedPreferences storage, capture-if-absent semantics
  Faults.java                 Test seam for refused-write tests (inert in release; see below)
  ModeController.java         Safe Mode / Development Mode orchestration + honest outcomes
  Actions.java                Single-setting actions with user-facing errors
  RefreshCenter.java          Refreshes widgets, tile and open activities after a change
  ThemeHelper.java            Light / dark / system appearance (uiMode, no AndroidX)
  MainActivity.java           Dashboard, dialogs, tile + widget pinning
  SetupActivity.java          ADB onboarding
  SettingsTileService.java    Quick Settings tile
  Widgets.java                RemoteViews building + widget refresh
  WidgetSurface.java          Widget material (Default / Clear) + specular rim preference
  WidgetActionReceiver.java   Widget button actions
  PillWidgetProvider.java     Pill widget (2×1 switch only)
  CompactWidgetProvider.java  Compact widget
  ExpandedWidgetProvider.java Expanded widget
  settings/                   SettingId allowlist, typed SettingValue, SettingRegistry
  environment/                EnvironmentConfig, ConfigValidator, ConfigDiff,
                              EnvironmentController (validate/diff/apply/verify),
                              OperationResult, SettingGateway
  profiles/                   Profile + SQLite ProfileStore, starter templates,
                              ProfilesActivity, ProfileEditorActivity
  sessions/                   Timed-session model, store, controller, AlarmManager scheduler,
                              recovery receivers, notifications and session UI
  ui/                         DG-01 drawing system: DgTheme tokens, DgUi surfaces,
                              PanelDrawable, LcdDrawable, DialView, RockerSwitchView,
                              HardButton and Motion
app/src/debug/java/.../DebugProbeReceiver.java
                              Debug-only test hook (never in release): schedules a restore so
                              ADB comes back after on-device Safe Mode tests
```

Layouts: `activity_main`, `activity_setup`, `dialog_settings`, `dialog_snapshot`,
`activity_profiles`, `row_profile`, `activity_profile_editor`, `activity_session`, and the
widget families `widget_pill` (+ `widget_pill_tall`, `widget_pill_tall_short`),
`widget_compact` (+ `widget_compact_tall`) and `widget_expanded` (+ `widget_expanded_tall`).

The DG-01 interface is drawn at runtime from `DgTheme` tokens: warm charcoal and panel cream
in light, near-black graphite in dark, signal orange for active controls, and an olive LCD
with dark green ink. Space Mono and VT323 are bundled as fonts; there is no AndroidX or
Material dependency. The launcher icon is the adaptive DevGuard toggle mark (charcoal field,
cream track, orange knob) with a monochrome layer for themed icons.

---

## Privacy

- No `INTERNET` permission, no analytics, no advertising, no accounts, no telemetry, and no
  network requests of any kind. The app declares `ACCESS_NETWORK_STATE` for one read-only
  question — "is a Wi-Fi transport connected?" — because Wireless Debugging needs one.
- No installed-app lists, no accessibility service, no background service.
- App-persisted user data is stored locally in app-private storage. SharedPreferences holds
  the saved snapshot (three booleans + timestamp + version) and app preferences (theme,
  widget surface choice). A local SQLite database (`devguard.db`) stores user profiles
  (names, descriptions and setting configurations) and timed-session records, including
  session metadata and status, the requested configuration, recovery/applied configuration
  payloads, result/error details, write journals, reconciliation records and resolutions.
  After a session reaches `COMPLETED` or `DISCARDED` with no unresolved journal entries, the
  recovery and applied configuration payloads are cleared; the requested configuration and
  journal/provenance records remain in the session record. Android backup is disabled.
- DevGuard only controls your own developer settings. It does not hide debugging state from
  other apps and makes no promise that a particular banking app will accept the device.

---

## Testing

Automated suite (JVM unit tests plus Robolectric-backed SQLite and legacy-contract tests;
test-only dependencies, nothing extra ships in the APK):

```bash
./gradlew :app:testDebugUnitTest
```

449 tests across 43 suites cover the typed config model, the application engine,
profile storage and pipeline, the persistent timed-session engine (store, controller,
AlarmManager scheduler and recovery receivers), session UI, notifications and conflict
resolution, the DG-01 setup screen, widget layout/size selection, and the legacy Safe
Mode/snapshot contracts. See
[`docs/TESTING.md`](docs/TESTING.md) for the Foundation & Profiles stack results, the
real-device checks performed, and the full legacy regression checklist still to run on
hardware (tile, widgets, state-changing profile applies).

Device: **Samsung Galaxy A53 5G (SM-A536E), Android 16 / One UI, build SDK 36**, arm64.

Verified on the real device: permission onboarding and recheck, wireless toggle, snapshot
capture, Safe Mode (all three settings off, ADB link drops), restore through the saved
snapshot, repeated Safe Mode without overwriting the snapshot, tile click and tile state,
all three widgets (pill, compact and the full expanded one), a pill-widget tap, individual
widget action delivery, live sync after an external settings change, light/dark themes, the
Clear widget surface with the specular rim on and off, partial restoration with Wi-Fi off,
injected USB and Wireless write refusals, a snapshot whose Developer Options were OFF,
permission revocation, and reboot persistence (permission, snapshot, widgets, tile and a
restore after boot). Screenshots live in `docs/screenshots/`. The detailed report, including
what was *not* covered and how the debug harness works, is in
[`docs/TESTING.md`](docs/TESTING.md).

---

## Known limitations

- Wireless Debugging exists from Android 11; on older releases the row is shown as unavailable
  and snapshots record it as unknown.
- Wireless debugging needs a Wi-Fi transport. Android may accept the setting while Wi-Fi is
  disconnected; the app reports the real state and warns when the network is missing.
- Manufacturer policies can reject a write. Every write is read back, and the app reports a
  refusal instead of a false success.
- A snapshot stores booleans only: it does not preserve wireless debugging port/pairing details.
- Wireless debugging cannot work without a Wi-Fi transport. Android also clears the setting when
  Wi-Fi drops, so a restore with Wi-Fi off is reported as partial instead of pretending the
  wireless link is back.
- Wi-Fi detection enumerates every network, so a connected VPN does not look like "no Wi-Fi".
- No app rules, no Tasker/Shizuku integration, no remote control — deliberately out of scope.
- Timed sessions restore through an AlarmManager alarm: exact when the scheduling mode and
  permission allow it, with an inexact alarm as the guaranteed fallback. Android may delay an
  inexact alarm; the restore then happens when it fires and the session screen reports the delay.
- Widgets refresh on actions and whenever the app refreshes; there is no polling.

---

## Changelog

### 1.1.0 (release candidate) — DG-01 redesign, profiles, sessions, widgets

The redesigned interface, profile management and editor, timed sessions with restoration,
responsive widgets with Default/Clear surfaces and the Specular Highlight Rim, and the
redesigned ADB onboarding screen. Full notes: [`docs/releases/v1.1.0.md`](docs/releases/v1.1.0.md).

### 1.0.4 — Clear-surface toggle takes the specular rim

The off-state toggle on the **Clear** widget surface now takes the clear theme effect instead of
showing a gray track:

- Clear surface with **Specular highlight rim off**: off-state toggle is transparent with a
  subtle outline so it stays faintly visible against the wallpaper.
- Clear surface with **Specular highlight rim on**: off-state toggle keeps the brighter specular
  rim stroke, matching the widget card's rim style.
- Default surface unchanged.

Also: install docs now cover the easier method of downloading the signed release APK directly
from GitHub Releases to the phone.

Signed with `CN=DevGuard, O=DevHoss, C=US`. `WRITE_SECURE_SETTINGS` grant required (one-time,
survives updates).
