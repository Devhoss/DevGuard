# Device-testing report — DevGuard 1.0.1

**Device:** Samsung Galaxy A53 5G (SM-A536E), Android 16 (SDK 36), One UI, 1080×2400 (density override 420)
**Build under test:** debug `com.devhoss.devguard` 1.0.1 (versionCode 2), installed with `adb install -r`
**Release artifact:** `dist/DevGuard-1.0.1-release.apk`, 68,984 bytes, signed by `CN=DevGuard, O=DevHoss, C=US`
**Permission:** granted with `adb shell pm grant com.devhoss.devguard android.permission.WRITE_SECURE_SETTINGS`
**Method:** ADB for state reads/writes, `uiautomator` for hierarchy checks and taps, `screencap` for the
screenshots in `docs/screenshots/`, logcat for outcomes observed while ADB was disconnected.

## The debug test harness

Disabling debugging necessarily kills the ADB link used to drive a test, so debug builds ship
`app/src/debug/java/.../DebugProbeReceiver.java`. It is **not** part of release builds (verified:
zero occurrences of `DebugProbeReceiver`, `DevGuardProbe`, `keep_usb` or `stage_dev` in the release dex).

It accepts explicit broadcasts with these extras:

| Extra | Effect |
|---|---|
| `delay_seconds` | Wait, then call the production `ModeController.restoreDevelopmentMode()` |
| `delay_seconds -1` | Arm only: apply fault flags and log them, run nothing (used to confirm a test is armed before a risky restore) |
| `stage_dev` / `stage_usb` / `stage_wifi` | Replace the stored snapshot at restore time (test the "saved OFF" and "USB off" cases without locking myself out) |
| `keep_usb` | Re-enable **only** USB debugging after a delay (needed to keep a test link across the reboot test) |
| `reject` | Comma-separated setting keys whose writes behave like an Android rejection (`Faults`, debug seam only) |

A `restore starting | dev=… usb=… wifi=…` line is written *before* the restore. It survives in the
logcat ring buffer, so the state the device reached while ADB was down can still be read afterwards.

The injection seam (`Faults.java`) is compiled into both variants but its setter is reachable only
from the debug receiver; R8 removes it from release. A real device-policy rejection cannot be produced
on a retail A53, so this is a simulation of the framework refusal path, not a real policy block.

---

## Results

| # | Check | Result | Evidence |
|---|---|---|---|
| 1 | Permission onboarding and recheck | **Pass** | Revoking the grant puts *"DevGuard needs the WRITE_SECURE_SETTINGS permission…"* in the hero card with a **Finish setup** button; the switches stay disabled but still show the real values. Re-granting restores the normal card. Screenshot: `permission-required.png`. |
| 2 | Developer Options write | **Pass** | Safe Mode turns it off, restore turns it back on; both read back and verified. |
| 3 | USB Debugging write | **Pass** | Safe Mode turns it off and the ADB link drops — direct proof the system applied it; restore brings the link back. |
| 4 | Wireless Debugging write | **Pass** | On/off round trip with Wi-Fi connected; UI, tile and widgets follow. |
| 5 | Snapshot capture | **Pass** | Stored payload after this pass: `{"version":1,"timestamp":1795598442095,"devOptions":true,"usb":true,"wireless":1}`. |
| 6 | Safe Mode activation | **Pass** | Probe logged `restore starting … dev=false usb=false wifi=false`. |
| 7 | Full restoration | **Pass** | `restore done status=SUCCESS … dev=true usb=true wifi=true`. |
| 8 | Snapshot preserved across repeated Safe Mode | **Pass** | Timestamp `1795598442095` survived several Safe Mode cycles; `captureIfAbsent` never overwrote it. |
| 9 | Partial restore — Wi-Fi disconnected | **Pass** | `status=PARTIAL … "Wireless debugging could not be restored: Wi-Fi is not connected"`. The setting was accepted, then Android cleared it seconds later, so the PARTIAL verdict matched the end state. Screenshot: `restore-wifi-off-toast.png`. |
| 10 | Android refusing a Wireless write | **Pass** (injected) | `status=PARTIAL … "Wireless Debugging could not be changed. Android rejected the request."` USB was still restored in the same pass. |
| 11 | Android refusing a USB write | **Pass** (injected) | `status=PARTIAL … "USB Debugging could not be changed. Android rejected the request."` The setting stayed on, which is also why the test link survived. |
| 12 | Restore when the saved Developer Options were OFF | **Pass** | Staged snapshot `dev=false usb=false wifi=0`: `status=SUCCESS … dev=false usb=false wifi=false`; a queued recovery probe then restored the full configuration. |
| 13 | Permission revoked | **Pass** | Restore returns `status=FAILURE` with the ADB permission text and changes nothing; the tile does not alter settings; the dashboard shows real values with disabled controls and the setup affordance. |
| 14 | Reboot persistence | **Pass** (see caveat) | After `adb reboot`: permission `granted=true`, snapshot timestamp unchanged, Developer Options still off, widgets re-bound and the pill rendered **Off**, and a tile click restored all three settings. Caveat: Safe Mode leaves USB debugging off, so `keep_usb` re-enabled only that transport before the reboot to keep a test link. Developer Options stayed off, so the device was still in Safe Mode. Screenshot: `after-reboot-safe.png`. |
| 15 | Quick Settings tile after reboot | **Pass** (second click) | The first `click-tile` right after boot was ignored while SystemUI was still starting; a click one minute later logged `State = 2` and restored the configuration. |
| 16 | Locked-device tile | **Not verifiable on this device** | The phone has a swipe-only keyguard (no PIN/pattern/credential), so `unlockAndRun` has nothing to authenticate and runs immediately. The tile therefore applied Safe Mode while the screen was "locked" — expected behaviour for a device with no credential, not a bypass. The authentication path cannot be tested until a device credential exists. |
| 17 | Pill widget tap | **Pass** | Tapping the pill on the home screen dropped ADB; the probe logged `restore starting … dev=false usb=false wifi=false` and the restore returned `status=SUCCESS`. Screenshot: `widget-pill-dev.png`. |
| 18 | Expanded widget layout | **Pass** (after fix) | At 420 dpi the widget cell is 220 dp tall. The 1.0.0 layout needed 227 dp, so the action button was clipped; 1.0.1 uses 191 dp (rows 32 dp, padding 12 dp, action 38 dp) and fits. "Wireless debugging" was truncated behind the On pill and is now "Wireless". Screenshot: `widget-expanded-clear.png`. |
| 19 | Widget accessibility text | **Pass** | Rows read as `Developer options, On`, `USB debugging, On`, `Wireless debugging, On` instead of the app name; the pill reads `DevGuard, Development. Tap to switch mode.` |
| 20 | Widget surface and rim | **Pass** | Clear surface with rim on remains transparent with the wallpaper visible; Default and rim-off variants unchanged since 1.0.0. Screenshots: `widget-clear-rim.png`, `widget-clear-flat.png`, `widget-default-rim.png`. |
| 21 | Light and dark themes | **Pass** | Screenshots `dashboard-dark.png`, `dashboard-light.png`, `settings-dialog.png`; theme preference persisted and was reset to *Follow system* afterwards. |
| 22 | Release build, signing and contents | **Pass** | `assembleRelease` exits 0; 68,984 bytes; `versionCode=2`, `versionName=1.0.1`; permissions are exactly `WRITE_SECURE_SETTINGS` and `ACCESS_NETWORK_STATE` (no `INTERNET`); certificate matches the project key. |
| 23 | Debug-only code excluded from release | **Pass** | Manifest has no probe receiver; dex scan finds 0 occurrences of `DebugProbeReceiver`, `DevGuardProbe`, `keep_usb`, `stage_dev`; `Faults` is inlined away. |
| 24 | Wi-Fi detection | **Pass** (normal) | Restores with Wi-Fi on and off behave as reported; disabling Wi-Fi makes Android clear `adb_wifi_enabled` within the same second. |
| 25 | Wi-Fi detection with a VPN | **Not device-tested** | No VPN transport was active during the pass. The implementation enumerates every network and ignores VPN transports instead of looking only at the active network, which is what fixes the old false "no Wi-Fi". |
| 26 | Android 8–10 (API 26–29) behaviour | **Not device-tested** | One Android 16 device only. Wireless Debugging paths are guarded by `Build.VERSION` checks and the row shows *Requires Android 11 or newer*. |

### Side note from the Wi-Fi test

An automation companion (`app.nectarlink`) also held `WRITE_SECURE_SETTINGS` and was suspected of
toggling wireless debugging during the test. Force-stopping it did not change the result: with Wi-Fi
off, `adb_wifi_enabled=1` is reverted to `0` by the platform immediately, and with Wi-Fi on it sticks.
The behaviour is Android's, not another app's.

---

## Samsung / One UI notes

1. **Injected touch does not reach the notification shade.** `input tap` is ignored inside the Quick
   Settings panel, so the tile is driven with `cmd statusbar click-tile`; the panel itself has to be
   paged by hand for screenshots.
2. **Samsung Freecess** freezes backgrounded apps. Widget and tile entry points wake DevGuard, and the
   debug probe's delayed threads kept running through Safe Mode.
3. Custom implicit broadcasts are blocked for manifest receivers on modern Android; the debug probe
   must be sent explicitly (`-n …/.DebugProbeReceiver`).
4. Turning Developer Options off stops adbd on this device — the reason Safe Mode needs a deliberate
   restore to bring debugging back.
5. The launcher leaves a 220 dp-tall cell for the 4×3 widget; widget layouts must stay below that.
6. The first tile click immediately after boot can be dropped while SystemUI is still starting.

---

## Not verified / follow-ups

- Locked-tile authentication: impossible without a device credential (swipe-only keyguard here).
- A genuine Android/device-policy refusal: simulated through the debug-only seam, not a real policy.
- VPN-present Wi-Fi detection: logic reviewed and reasoned about, but no VPN was active during the pass.
- Android 8–10: code paths guarded, not exercised on hardware.
- Safe-state visuals of the widgets: reaching Safe Mode drops ADB, so the Safe state is proven by the
  probe's log line and the post-reboot screenshot, not by a live screenshot taken during those seconds.

## Screenshots

| File | Shows |
|---|---|
| `dashboard-dark.png`, `dashboard-light.png` | Dashboard in both themes (1.0.1) |
| `settings-dialog.png` | Settings: appearance, widget surface, rim, ADB, pinning, version |
| `permission-required.png` | No permission: setup copy and **Finish setup** in the hero card |
| `restore-wifi-off-toast.png` | Partial-restore toast with Wi-Fi disconnected |
| `widget-expanded-clear.png` | Expanded widget, Clear surface, rim, fitting its cell |
| `widget-clear-rim.png`, `widget-clear-flat.png`, `widget-default-rim.png` | Surface/rim variants |
| `widget-pill-dev.png` | 2×1 pill widget in Development Mode |
| `after-reboot-safe.png` | Home screen after reboot: pill shows Safe |
| `widget-pill.png`, `quick-settings.png` | Earlier visual set (1.0.0, unchanged artwork) |

---

## 1.0.2 — responsive pill on rotation

The launcher transposes the home-screen grid when the device rotates, so the 2×1 pill is handed a
tall single column instead of a wide row. Cell sizes read from `dumpsys appwidget` on the test
device (SM-A536E, Android 16, 420 dpi):

| Orientation | Pill cell | Rendering |
|---|---|---|
| Portrait | 235 × 50 dp | Flat pill: brand left, 44 × 26 dp switch right (unchanged from 1.0.1) |
| Landscape, full column | 50 × 229 dp | Upright pill: rotated "DevGuard" label at the top, 26 × 48 dp switch at the bottom edge |
| Landscape, column shrunk by hand | 50 × 139 dp | Same upright layout, theme surface between label and switch, nothing clipped |

`Widgets` now builds each widget for its own cell from `getAppWidgetOptions` (portrait size = the
minimum, landscape = the maximum) and all three providers rebuild on
`onAppWidgetOptionsChanged`, so rotation re-renders instead of stretching the old layout.

Verified by taking device screenshots in each state above. Not verified: the upright switch in Safe
Mode (muted track, thumb at the bottom) — reaching that state turns USB debugging off and drops
ADB, so it was left to normal use.

### 1.0.3 — upright pill alignment and top inset

Measured from device screenshots in the 50 × 229 dp rotated cell at 420 dpi: the switch's centre sat
at x = 440.7 px and the card's centre at 441.0 px, but the rotated label's ink sat at 444.8 px — the
font's ascent/descent leaves the glyphs low in the line box, and `rotation="-90"` turns that vertical
offset into a horizontal one. A 3 dp bottom padding on the label lifts the ink, giving label ink
440.8 px vs switch 440.7 px, i.e. one shared centre line. The top inset went from 6 dp to 14 dp so
the label clears the card's rounded corner (Tailscale-style gap); the layout needs 130 dp, still
inside the 139 dp cell the home screen can shrink to.

## Foundation & Profiles stack (PRs 1–5, on the v1.0.4 baseline)

The typed environment model, verified application engine, SQLite profile store, and profile
management UI land as five stacked PRs. This section records what was actually tested for that
stack. JVM/Robolectric results and real-device results are kept separate throughout.

### Automated tests (JVM, including Robolectric shadows — not a device)

Repository gained a JVM test source set (`app/src/test`) with test-only JUnit, `org.json`, and
Robolectric dependencies. The shipped APK still contains no AndroidX: the release `classes.dex`
was byte-scanned after the final build and contains zero `androidx` and zero `robolectric`
strings. (`android.useAndroidX=true` exists only so AGP permits Robolectric's test-classpath
transitives; see PR 3.)

Final run for the stack:

```
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

BUILD SUCCESSFUL. 126 tests, 0 failures:

| Test class | Tests | Covers |
|---|---:|---|
| `EnvironmentConfigTest` | 21 | Strict serialization: absent-means-unchanged, explicit recovery unknowns, unknown ids/keys/types, missing kind, schema versions, overlap and completeness rejection |
| `SettingValueTest` / `SettingRegistryTest` | 11 | Typed values, scale bounds, the six-setting allowlist, API 30 wireless floor |
| `SnapshotCompatibilityTest` | 5 | Legacy Snapshot v1 payloads decode unchanged; newer versions rejected |
| `ConfigValidatorTest` / `ConfigDiffTest` | 17 | Contradiction errors, unsupported/deferred warnings, diff states, Applied/Partial/Custom/Unsupported matching |
| `EnvironmentControllerTest` | 15 | Write ordering both directions, skipped no-ops, absent settings untouched, refused/non-sticking/no-permission outcomes |
| `DevSettingsBooleanTest` / `DevSettingsReadRobolectricTest` | 10 | Nullable boolean read: stored 1 true, stored 0 false, invalid values unknown, missing key unknown (never guessed false); exact float reads |
| `ProfileTemplatesTest` | 7 | Starter template values, name/description rules |
| `ScaleOptionsTest` | 6 | Non-preset animation scales (e.g. 0.75) survive editor option round-trips bit-exactly; exact scale labels |
| `ProfileStoreTest` (Robolectric) | 21 | Real SQLite: creation, reopen persistence, CRUD, case-insensitive uniqueness, 20-profile limit, malformed-row skipping, seed-once initialization, explicit restore with atomic limit failure, schema 1→2 migration |
| `ProfilesActivityRestoreTest` (Robolectric) | 1 | Seed-once at UI level: first open seeds, delete-all stays deleted across resume, Restore starter profiles brings the templates back |
| `ProfilePipelineTest` (Robolectric) | 4 | Stored templates applied end-to-end (no-op success, dependency order, deferred animation with zero writes, contradictory profile writes nothing) |
| `LegacyModeRobolectricTest` | 8 | Legacy contracts under shadows: snapshot capture-if-absent, Safe→Development round trip, no-snapshot restore enables Developer Options only, Wi-Fi-off PARTIAL, refused-USB PARTIAL via the `Faults` seam, theme persistence |

Build artifacts from the same run: debug APK 167,062 bytes; release APK 101,140 bytes (signed
with the project keystore). Unmodified-baseline builds before PR 1 also passed
(`assembleDebug` + `assembleRelease` on clean v1.0.4).

### Real-device checks performed (2026-12-05, SM-A536E, Android 16 / SDK 36)

Method: release build installed with `adb install -r` over the existing release install
(debug-signed builds cannot update a release-signed package without uninstalling, which would
destroy the saved snapshot — that trade was not made). Device settings read before and after
every step: `development_settings_enabled=1`, `adb_enabled=1`, `adb_wifi_enabled=0`. The
pre-existing Safe Mode snapshot survived the install and remained visible afterwards.

Verified on device:

- Dashboard unchanged apart from the new **Manage profiles** button; snapshot card intact.
- Profiles screen seeds the three templates into `devguard.db` on first initialization and lists them with correct
  match states against the live device (USB Development = Applied, Wireless Development =
  Partially applied, Animation Testing = Unsupported here). Screenshots:
  `docs/screenshots/profiles-list.png` (dark), `docs/screenshots/profiles-list-light.png` (light).
- Editor opens with correct preselections and a correct live preview (Already matches ×3).
  Screenshot: `docs/screenshots/profile-editor.png`.
- Animation Testing apply preview shows the deferred line
  (`Current unknown → 0.5× (Unsupported · Saved in the profile; applying arrives in a later release)`);
  cancelled with no writes. Screenshot: `docs/screenshots/profile-preview-animation.png`.
- USB Development applied through the preview (already-matching profile): settings verified
  unchanged afterwards. The transient success toast was not captured.
- Light theme: switched via Settings, profiles list re-rendered without clipping, then restored
  to *Follow system*.
- Permission onboarding: `pm revoke WRITE_SECURE_SETTINGS` reproduced the setup state
  (*Finish setup* in the hero card); `pm grant` restored full function
  (`granted=true`, mode action back to *Activate Safe Mode*).
- Seed-once deletion/restore: deleted all three templates through the confirm dialogs, left
  and re-entered Profiles (list stayed empty, `0 saved` — no resurrection), then
  **Restore starter profiles** returned all three templates. Device settings unchanged.
  The same session exercised Save current configuration (editor opened prefilled, backed
  out without saving) and the duplicate-name dialog (opened, cancelled).
- Arbitrary animation scale: with `window_animation_scale=0.75` set on the device,
  Save current configuration captured the exact value as a custom `0.75×` editor option;
  the saved profile kept `0.75×` across two editor save/reopen round-trips. The test profile
  was deleted and the device scale restored to `1.0` afterwards; all settings verified by
  read-back.

### Legacy regression checklist (full device pass still to run)

Run with the debug harness described at the top of this report where ADB survival matters.
Each item ends by reading the actual settings (`settings get global …`), never by trusting UI.

1. **Safe Mode:** activate from the dashboard; Developer Options, USB, and Wireless all read 0;
   ADB link drops; an existing snapshot's timestamp is unchanged.
2. **Development restore:** restores exactly the snapshot values; read back all three.
3. **No-snapshot restore:** forget the snapshot, restore — only Developer Options turns on,
   debugging stays untouched.
4. **Permission:** revoke the grant (setup card + disabled-but-truthful switches, tile inert),
   re-grant, controls re-enable. (Revoke/re-grant mechanics performed 2026-12-05, above.)
5. **Tile:** add the Quick Settings tile; click toggles modes; tile state follows the device;
   repeat after reboot. Locked-tile authentication only on a device with a credential.
6. **Widgets:** pill (including the rotated upright cell), compact, and expanded all pin, tap,
   and individual-toggle correctly; Clear surface with specular rim on/off.
7. **Themes:** dashboard and profiles in light, dark, and follow-system.
8. **Refused writes:** debug probe `reject=adb_enabled` (and separately `adb_wifi_enabled`)
   produces PARTIAL restore wording with the other settings still restored. This simulates the
   framework refusal path; it is not a real device-policy block.
9. **Wi-Fi-off partial:** restore a snapshot with Wireless on while Wi-Fi is off → PARTIAL.
10. **Profile apply (state-changing):** with Wi-Fi connected, apply Wireless Development;
    preview first, then verify `adb_wifi_enabled=1` and `adb_enabled=0` by read-back; apply
    USB Development to return. With Wi-Fi off, the wireless apply must report PARTIAL.
11. **Animation template:** apply Animation Testing; all three scale settings still read their
    previous values (`settings get global *_animation_scale`) and the result dialog names the
    deferred-unsupported reason.
12. **Editor flows on device:** create (including a case-variant duplicate name rejection),
    edit with preview updates, duplicate via the name prompt, delete with confirmation,
    Save current configuration capturing the live booleans, and the 20-profile limit message.
    Delete every profile, reopen the app, and confirm the list stays empty; then use
    **Restore starter profiles** from the empty state and confirm the templates return.
13. **Reboot persistence:** permission, snapshot, profiles, tile, and widgets all survive;
    a profile still shows the correct match state after boot.

### Not verified for this stack

- Tile and widget behavior on device (legacy code paths are untouched by the stack except one
  additive `DevSettings` read and one dashboard button, but untouched is not the same as tested).
- A state-changing profile apply on device (only the already-matching no-op apply was run).
- Completing a duplicate creation, and saving a brand-new manually configured profile from
  the New profile flow, on device (the duplicate dialog was opened and cancelled;
  save-current creation, editor re-save, delete, and restore were exercised — see above).
- Emulator runs: none. All automated results above are JVM/Robolectric or the physical A53.
- Android 8–10 (API 26–29) on hardware: Wireless paths are code-guarded and unit-tested with
  synthetic SDK levels only.
- A genuine OEM/device-policy write refusal: only the debug `Faults` simulation exists.

## Milestone 2 — Animation Controls (on `v0.2.0-foundation-profiles`)

Animation scales (`window_animation_scale`, `transition_animation_scale`,
`animator_duration_scale`) are now read (exact, including non-preset values) and written
through the same verified gateway/engine path as booleans: every write is read back, and
outcomes are SUCCESS / PARTIAL / FAILURE per setting. The deferred-unsupported labelling
from the foundation stack is removed everywhere (engine, validator, preview, editor note).

### Automated tests (JVM/Robolectric — not a device)

```
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

BUILD SUCCESSFUL. **136 tests, 0 failures** (126 through the foundation stack, plus 10 new:
4 provider-level float-write tests — exact round-trip incl. `0.0`, permission-denied writes
nothing, Faults rejection writes nothing; 5 net new controller tests — verified animation
apply, refused→PARTIAL, no-permission→no-writes, Developer-Options-off independence, write
ordering before master-switch-off, and tolerance no-op, replacing the old deferred
test; 1 legacy pin that a Safe Mode round trip leaves all three scales byte-identical).
Deferred-behaviour assertions in validator/diff/pipeline tests were flipped to the new
verified-apply expectations. Debug APK 160,254 bytes; release APK 100,804 bytes; release
`classes.dex` byte-scan: zero `androidx`, zero `robolectric` occurrences.

### Real-device checks performed (2026-12-05, SM-A536E Android 16 + tap37 emulator API 37)

Release build on the A53 (installed `-r` over the previous release; data preserved),
settings read back via `settings get global` after every step:

- Applied **Animation Testing** (0.5× all): preview showed real current values
  (`1× → 0.5× (Will change)`), apply succeeded, all three scales read back `0.5`, profile
  state became **Applied**.
- **Custom value:** set `window_animation_scale=0.75` via ADB, captured it with
  Save current configuration (editor showed the custom `0.75×` option selected), reset all
  scales to `1.0` via ADB, applied the saved profile → read back `0.75 / 0.5 / 0.5`.
- **Zero value:** edited the saved profile's window scale to `0×` in the picker (the
  dropdown lists `0.75×` as its own option), applied → window read back `0.0`, others
  unchanged.
- **Permission:** revoked `WRITE_SECURE_SETTINGS` → Apply opened the setup gate with zero
  writes (scales unchanged); re-granted (`granted=true`).
- Cleanup: test profile deleted (back to the 3 templates), all scales restored to `1.0`,
  debugging settings untouched (`1/1/0`) throughout.

Emulator (API 37, **debug** build — the A53's release-signing install cannot take the
debug-signed APK without uninstalling): armed the debug-only `Faults` seam with
`reject=window_animation_scale` via `DebugProbeReceiver`, then applied Animation Testing.
Result dialog: *"Profile only partly applied: Animation Testing — Window animation scale:
Android rejected the change"*; read-back confirmed window stayed `1.0` while transition
and animator applied `0.5`. Faults cleared and emulator scales restored afterwards.

### Not performed for Milestone 2

- Safe Mode activate/restore cycle **on hardware** (activating it drops the ADB link used
  to drive the test; covered by the Robolectric legacy round-trip pin instead, which now
  also asserts the scales are untouched).
- A state-changing *boolean* profile apply on device this milestone (animation applies
  above changed real settings; boolean apply paths are unchanged merged code covered by
  the unit/Robolectric suites and Milestone 1's device pass).
- Completing a duplicate creation, or saving a brand-new manually configured profile from
  scratch, on device.
- Any non-Samsung OEM: scale refusal/clamping behaviour elsewhere is handled honestly by
  read-back (NOT_CONFIRMED/PARTIAL) but only Samsung evidence exists.

## Milestone 3 — Timed Sessions UI (PR #10, on the PR #9 merge)

### Automated tests (JVM/Robolectric — not a device)

`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease` — BUILD
SUCCESSFUL. **239 tests passed, 0 failed** (224 through PR #9, plus 15 new: `SessionUi`
duration/remaining-time logic 6, `SessionNotifications` status mapping 3,
`SessionActivity` state rendering 4, Profiles start-dialog validation and
exact-blocked states 2; the PR #9 receiver expiry test also now asserts the completion
notification posts). Debug APK 296,794 bytes; release APK 138,688 bytes. Release
`classes.dex` byte-scan: zero `androidx`, zero `robolectric` occurrences. Manifest adds
only `POST_NOTIFICATIONS` (API 33+ runtime request, contextual and once-only) and the
non-exported `SessionActivity`.

### Real-device checks performed (2026-12-06, SM-A536E Android 16 / SDK 36 release build; tap37 emulator API 37 debug build)

Driven over ADB + `uiautomator` dumps (release build on the A53 because its
release-signed install cannot take the debug-signed APK without uninstalling; debug on
the emulator, same split as Milestone 2).

- **Dashboard:** session card renders "No timed session running." on both devices, shows
  "Animation Testing · ends …" while active and "· needs review" for a conflicted
  session; Manage session opens the session screen.
- **Start flow (A53):** Timer button on the Animation Testing row opened the start
  dialog. Exact alarms were off for the sideloaded release build: warning + "Open
  exact-alarm settings" visible, Start disabled, inexact disclosure visible. Chose
  **Inexact timing**, custom **1 minute**, Start → scales applied `1.0 → 0.5` (read back
  via `settings get`), session screen auto-opened showing Active, countdown, ends time
  and the inexact-mode disclosure. The one-time notification-permission request appeared
  in this flow and was granted (`POST_NOTIFICATIONS granted=true`); channel
  `timed_sessions` created and the completion notification enqueued once
  (`dumpsys notification`: `numEnqueuedByApp=1`).
- **Inexact expiry (A53):** **delayed, as disclosed.** At +80s the session still read
  Active with scales `0.5`; `dumpsys alarm` shows the `SESSION_EXPIRY_INEXACT` alarm
  delivered afterwards (07:40:49 RTC, ~1–2 min past the 1-minute deadline —
  `setAndAllowWhileIdle` batching on Samsung), after which scales read back `1.0`, the
  recovery alarm was cancelled, the tile refreshed, and the session screen showed the
  empty state. No early or incorrect restore.
- **End now (A53):** second 1-minute inexact session; End now → confirmation → scales
  restored to `1.0` immediately, empty state shown. Semantics are restore-previous (the
  exact pre-session values), not "enter Safe Mode".
- **Conflict (A53):** third inexact session; while active, `window_animation_scale` was
  changed externally to `0.75` over ADB; End now preserved the external value
  (scales read `0.75`, not overwritten) and the session settled **Needs review** with a
  conflict card: "Window animation scale — Session wanted 0.5×, now 1×" (live value at
  review time), Accept current / Restore original buttons, Discard recovery below.
  Tapped **Accept current** → session cleared ("No timed session" on screen and
  dashboard), external value kept. Scale reset to `1.0` afterwards; device left as found
  (`1/1/0`, scales `1.0`).
- **Exact-alarm grant flow (emulator, API 37):** dialog showed the exact-blocked state;
  tapped **Open exact-alarm settings**, toggled "Allow setting alarms and reminders" on
  the system screen, returned: warning gone, Start enabled, **no auto-start** (scales
  still `1.0`, dialog still open). Started a custom 2-minute **EXACT** session: mode line
  read "Exact timing" (no fallback), scales applied `0.5`, countdown running.
- **Extend +15 (emulator):** ends time moved 8:25 PM → 8:40 PM, remaining read `16:30`
  after extension.
- **Reboot survival (emulator):** `adb reboot` mid-session (~90s boot). Before launching
  the app, scales still read `0.5` (boot receiver rescheduled in the background); after
  launch the dashboard showed the session with its original 8:40 PM end, and the session
  screen showed Active with cross-boot-reconstructed remaining time (`10:57`) and the
  retained Exact mode. End now then restored `1.0` cleanly.

### Not performed for PR #10

- **Restore original / Discard recovery taps on hardware:** both buttons render and are
  wired to the same controller paths Robolectric covers (`overwriteWithOriginal`,
  `discardRecovery`); only Accept current was tapped on the A53. No on-device evidence
  for the other two buttons beyond rendering.
- **Notification-permission denial on hardware:** the A53 request was granted. Denial
  safety (session unaffected) is by construction plus Robolectric coverage, not a device
  tap-through.
- **Exact-alarm on-time precision:** the emulator EXACT session was ended manually (and
  survived reboot) rather than observed firing at its deadline; the A53 exercised only
  the inexact path because exact access starts off for sideloaded builds. The inexact
  delay above is the measured bound for the fallback path.
- Safe-now / snapshot paths were not re-driven this PR (unchanged merged code; covered
  by the suites above and Milestone 1–2 device passes).

## PR #10 — Review Round 1 corrections

### Automated tests (JVM/Robolectric — not a device)

`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease` — BUILD
SUCCESSFUL. **253 tests passed, 0 failed** (239 through the initial PR #10, plus 14 new:
controller remaining-time + recovery-entries 3, `SessionUi` mode-display 2 (duration
bounds updated to 720), `SessionActivity` RESTORING-no-actions / Restore-original
confirm-cancel-confirm-fail / rejected-submission / completion-intent 5,
Profiles session-card + rationale-dialog 4, boot-completion notification assertion in
the receiver suite). Debug APK 260,374 bytes; release APK 142,072 bytes. Release
`classes.dex` byte-scan: zero `androidx`, zero `robolectric` occurrences. Manifest
unchanged this round (still only `POST_NOTIFICATIONS` added over PR #9); no new
dependencies, no Internet permission.

### Real-device / emulator checks (2026-12-06, tap37 emulator API 37 debug build; A53 not re-driven this round)

- **Exact revocation mid-session (emulator):** started a custom 1-minute EXACT session
  ("Exact timing", scales `0.5`, exact+inexact pending). Revoked via the system
  **Settings toggle** ("Allow setting alarms and reminders" off): session screen mode
  line switched to "Exact timing unavailable — restoration uses the inexact backup and
  may be delayed", session stayed Active at `0.5` (no early restore, obligation intact).
  Re-granted via the same toggle (switch state read back on; the session had already
  completed via the inexact backup during the settings visit, so the label-recovery
  moment itself was not captured — the grant-broadcast controller path remains covered
  by Robolectric). **Inexact-backup expiry after revocation:** restored to `1.0` via the
  backup, completing within ~45s of the 60s deadline on the emulator; empty state shown,
  no lost obligation. Note: revoking via `cmd appops set ... SCHEDULE_EXACT_ALARM deny`
  did **not** take effect in an earlier attempt (exact alarm still fired ~on time and
  the mode label stayed Exact) — the Settings toggle is the authoritative path and is
  what the UI links to.
- **Process death (emulator):** `am kill` during an active (extended) session; relaunch
  restored the session screen intact (Active, remaining/ends preserved, scales still
  applied). End now afterwards restored cleanly.
- **Restore original tap (emulator):** conflict cycle (external `0.75` during session,
  End now) → Needs review card → **Restore original** showed the confirmation naming the
  setting with current `0.75×` vs original `1×`; confirming wrote the original back
  (`1.0`) and cleared the session.
- **Discard recovery tap (emulator):** second conflict cycle → **Discard recovery** →
  confirmation ("Current device settings stay as they are") → session cleared, external
  `0.75` kept; scale reset to `1.0` via ADB afterwards.
- **Notification denial (emulator):** with `POST_NOTIFICATIONS` revoked, starting a
  session showed the rationale dialog ("Session alerts" … Enable session alerts /
  Not now); Enable opened the system prompt; **Don't allow** tapped → session remained
  Active with settings applied (denial harmless, verified APPLIED state after denial).
  Ended cleanly afterwards.
- **Reboot recheck after modifications (emulator):** 15-minute session, `adb reboot`
  (~90–180s boot across attempts): scales still applied before app launch (boot receiver
  rescheduled), dashboard showed "Animation Testing · 10:13 left", session screen Active
  with cross-boot remaining; End now restored `1.0`.
- **Extend recheck (emulator):** +15 moved ends by 15 minutes post-changes (10:12 → 10:27 PM).
- **Dashboard compact (emulator):** with no blocking session the dashboard session
  section node is absent from the hierarchy (section GONE); while active it shows
  remaining time ("Animation Testing · 10:13 left" — note the dashboard text is a
  snapshot refreshed on resume/broadcast, so it can lag the session screen's live
  countdown while the dashboard stays in the foreground). Profiles card absent-state is
  Robolectric-covered; its visible-state was device-verified in the denial run above
  (card + hidden Timer buttons while active).

### Still not verified on hardware after Round 1

- Exact-alarm **on-time** firing at deadline (emulator EXACT sessions were ended
  manually, rebooted, or revocation-expired via backup; A53 EXACT path was not driven
  this round — exact access starts off for sideloaded builds there).
- Grant-broadcast label recovery captured live (see above — completed during the
  settings visit; switch re-grant itself verified, controller path Robolectric-covered).
- Restore-original **Cancel** tap on hardware (confirm-cancel is Robolectric-covered;
  device verified the confirm path).
- A53 was not re-driven this round (Round 1 device work was emulator-only; A53 system
  configuration untouched — no `pm clear`, no wipe, data preserved across reinstalls).

## PR #10 — Review Round 2 corrections

### Automated tests (JVM/Robolectric — not a device)

`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease` — BUILD
SUCCESSFUL. **260 tests passed, 0 failed** (253 through Round 1, plus 7 new: controller
malformed-payload/journal discard + acceptCurrent-unknown 3, Profiles rejected-read and
destroy-while-queued and ACTIVE_PARTIAL card 3, SessionActivity accept-hidden-on-unknown
1). Debug APK 261,206 bytes; release APK 143,720 bytes. Release `classes.dex`
byte-scan: zero `androidx`, zero `robolectric`. Manifest/dependency audit unchanged
from Round 1 (only `POST_NOTIFICATIONS` over PR #9; no Internet permission, no new
dependencies).

### Emulator checks (2026-12-06, tap37 API 37 debug build; A53 not re-driven)

- **Natural EXACT expiry:** with exact access granted, started a custom 1-minute EXACT
  session ("Exact timing", scales `0.5`) and did not interfere. Settings polling every
  10s: still `0.5` at +53s after the Start tap, restored to `1.0` at +66s (deadline
  60s; poll granularity 10s, so restoration landed within a few seconds of deadline —
  contrast Round 1's inexact-backup restoration ~45s late on this emulator and ~1–2 min
  on the A53). `dumpsys alarm` history shows `SESSION_EXPIRY_EXACT` delivered; session
  screen empty afterwards, alarms cleaned up.
- **Revoke → re-grant while active:** on a 15-minute EXACT session, revoking via the
  Settings toggle switched the mode line to "Exact timing unavailable — restoration
  uses the inexact backup and may be delayed" (session stayed Active at `0.5`);
  re-granting via the same toggle returned the label to **"Exact timing"** while still
  Active (grant broadcast path, captured live this time), with no early restore
  (scales still `0.5`); End now then restored `1.0` cleanly.
- Round 1 device scenarios were rechecked under the modified code paths where they
  intersect (process death, Restore-original/Discard taps, notification denial, extend,
  reboot, dashboard-compact hide) — all passed on the emulator in Round 1; Round 2
  changes there are covered by the new Robolectric tests above plus the exact-flow
  runs here (same build lineage).

### Still not verified on hardware after Round 2

- A53 re-drive of Round 2 flows (emulator-only this round; A53 configuration untouched).
- Restore-original **Cancel** tap on hardware (Robolectric-covered).
- Dashboard remaining-time text is a snapshot refreshed on resume/broadcast (documented
  in Round 1; session screen countdown remains live).

## PR #10 — Review Round 3 corrections

### Automated tests (JVM/Robolectric — not a device)

`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease` — BUILD
SUCCESSFUL. **267 tests passed, 0 failed** (260 through Round 2, plus 7 new:
audit-gate payload/journal/accepted/superseded + decodable-reject 3,
acceptCurrentTyped unreadable/pending/completed 1 (in the same test class count),
malformed-journal SessionActivity COMPLETED/FAILED discard-only flows 2,
accept-unreadable-after-listing toast 1). Debug APK 262,410 bytes; release APK
144,588 bytes. Release `classes.dex` byte-scan: zero `androidx`, zero `robolectric`.
Manifest/dependency audit unchanged (only `POST_NOTIFICATIONS` over PR #9; no Internet
permission, no new dependencies).

### A53 smoke (2026-12-06, SM-A536E Android 16 / SDK 36, release build, data preserved)

Limited smoke per reviewer safety rules: only animation scales were ever changed by the
app (profile-driven); Developer Options / USB / Wireless read back identical before and
after (`1/1/0` throughout).

- **Idle state:** dashboard timed-session section absent and Profiles session card
  absent (hierarchy dumps contain neither node).
- **Start dialog:** capture/restore explanation text present ("DevGuard captures the
  current values…, applies the profile temporarily, and restores the captured values
  when the session ends or expires. Changes made outside the session are kept for your
  review…"). Exact alarms off for the sideloaded release build (Start disabled with
  warning); chose **Inexact timing**, custom 1 minute → Active, inexact disclosure
  shown, `window_animation_scale 1.0 → 0.5` read back.
- **Profiles card while active:** "Animation Testing · 0:50 left" with detail "A timed
  session is running. End it before starting another. Inexact timing — restoration may
  be delayed"; Timer buttons hidden on profile rows.
- **Natural inexact expiry:** still applied at +95s after the Start tap, restored to
  the pre-test `1.0` by the +111s poll (deadline 60s — Samsung inexact batching delay
  of roughly 35–50s, consistent with Round 1's measurement). Afterwards the dashboard
  section and Profiles card are absent again and all six recorded settings
  (dev/usb/wifi + three scales) match their pre-test values exactly.

### Still not verified after Round 3

- Restore-original **Cancel** tap on hardware (Robolectric-covered; confirm path
  device-verified in Round 1).
- A53 EXACT path (exact access starts off for sideloaded builds; natural EXACT expiry
  and re-grant-while-active were emulator-verified in Round 2).
- Dashboard remaining-time snapshot lag while foreground (documented in Round 1).

## PR #10 — Review Round 4 corrections

### Automated tests (JVM/Robolectric — not a device)

`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease` — BUILD
SUCCESSFUL. **271 tests passed, 0 failed** (267 through Round 3, plus 4 new in
Round 4: one valid-DISCARDED audit-gate test and three damaged-journal Activity
tests; one pre-existing store test's setup was corrected to append the discard
audit event it previously omitted). Debug APK 307,768 bytes (debug packaging now splits into multiple dex
files after Round 4 growth); release APK 144,648 bytes. Release `classes.dex`
byte-scan: zero `androidx`, zero `robolectric`. Manifest/dependency audit unchanged
(only `POST_NOTIFICATIONS` over PR #9; no Internet permission, no new dependencies).

### What changed

- **Audit gate completeness:** the initial blocking-status scan in
  `findBlockingSessionId` now enforces the same rule as the later scans — a
  `DISCARDED` row is exempt only with a latest ACCEPTED `DISCARD_SESSION` audit event;
  status alone (valid decodable rows included) still blocks, and a later FAILED discard
  superseding an accepted one blocks again.
- **Damaged-journal disclosure:** conflicted/interrupted/restore-failed sessions with
  malformed journal rows now show the recovery-data-damaged warning appended to their
  detail text (the visible conflict list may be incomplete), retain whole-session
  confirmed Discard, and cannot appear resolved by per-entry actions (the store's
  fail-closed journal check keeps them blocking until explicit discard — verified by
  test). RESTORE_FAILED keeps its retry action alongside the warning.

### Still not verified after Round 4

- No new device run this round (database/UI-only changes per reviewer instruction);
  A53 and emulator evidence stands from Rounds 1–3.
- Restore-original **Cancel** tap on hardware (Robolectric-covered).
- Dashboard remaining-time snapshot lag while foreground (documented in Round 1).

## PR #10 — Review Round 5 corrections

### Automated tests (JVM/Robolectric — not a device)

`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease` — BUILD
SUCCESSFUL. **273 tests passed, 0 failed** (271 through Round 4, plus 2 new
SessionActivity tests: unaudited-DISCARDED discard-only flow with Cancel/Confirm,
and superseded-discard-event incomplete state). Debug APK 307,768 bytes; release
APK 145,028 bytes. Release `classes.dex` byte-scan: zero `androidx`, zero
`robolectric`. Dependency/permission audit unchanged (only `POST_NOTIFICATIONS`
over PR #9; no Internet permission, no new dependencies).

### What changed

- **Unaudited DISCARDED records are recoverable in the UI:** a decodable session
  blocked solely because its DISCARDED status lacks a latest ACCEPTED
  `DISCARD_SESSION` audit event now renders a clear "Discard record incomplete"
  state in SessionActivity with only the confirmed Discard recovery action (no
  Extend/End/Retry/conflict actions). Confirming appends the accepted audit event
  through the existing controller discard path and clears the blocker; Cancel
  leaves it intact. The same state is reached when a later FAILED discard event
  supersedes an earlier ACCEPTED one (test-verified).

### Still not verified after Round 5

- No device run this round (reviewer instruction: none required for this narrow
  UI/database recovery correction); A53/emulator evidence stands from Rounds 1–3.
- Restore-original **Cancel** tap on hardware (Robolectric-covered).
- Dashboard remaining-time snapshot lag while foreground (documented in Round 1).

## PR #11 — DG-01 full redesign

### Automated tests (JVM/Robolectric — not a device)

`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease` — BUILD
SUCCESSFUL. **288 tests passed, 0 failed** (273 through PR #10, plus 15 new Stage A
component tests: `DgTheme` ThemeHelper delegation/persistence 4, `DialView`
keyboard/accessibility/saved-state 5, `RockerSwitchView` listener/theme/a11y 4,
`Motion` 2). Debug APK 310,020 bytes (multi-dex debug packaging); release APK
157,892 bytes. Release `classes.dex` byte-scan: zero `androidx`, zero `robolectric`.
`lintDebug` passes (three pre-existing errors fixed in passing: SDK-guarded
`canScheduleExactAlarms`, `tools:ignore="NewApi"` on the API-27 theme attr,
`StartActivityAndCollapseDeprecated` + `UnspecifiedRegisterReceiverFlag` +
`ProtectedPermissions` suppressions with rationale comments). Manifest/dependency
audit unchanged (only `POST_NOTIFICATIONS` over PR #9; no Internet permission, no
new dependencies). `devguard-ui/` untouched; the kit was copied into
`com.devhoss.devguard.ui` with fixes applied there. Tick WAV: C2PA chunk stripped
(7,132 → 1,366 bytes), referenced via `R.raw.dial_tick`.

### A53 verification (2026-12-07, SM-A536E Android 16 / SDK 36, release build)

- **Dashboard (light + dark + system screenshots):** cream/charcoal DG panels with
  rivets render cleanly; rockers show true states (Dev ON, USB ON, Wireless OFF with
  matching LEDs/knob positions); Manage profiles now sits directly under the mode
  card (moved above Debugging after the taller rocker rows pushed it below the fold
  in the first capture). Theme switching via Settings dialog (Dark / Light / Follow
  system radios) recreates correctly with data preserved; device left on Follow
  system (disclosed: its pre-test effective appearance was light in daytime).
- **Profiles / Editor / Setup:** profile rows render as panels with hard buttons
  (Apply accent, Timer/Edit/Duplicate normal, Delete in danger ink); editor preview
  panel + hard Save/Cancel (full scale-option fidelity preserved); Setup command
  block renders as LCD. Screenshots captured per screen.
- **Session flow:** 1-minute INEXACT Animation Testing session from Profiles —
  Active screen with LCD countdown, countdown dial pointer near OFF for <1m
  remaining, duration disclosure; End now restored pre-test scales immediately.
  Dev/USB/WiFi untouched throughout (read back `1/1/0` before and after); only
  animation scales changed and restored.

### Emulator interaction checks — not run this round

The tap37 emulator could not boot on this host during Stage D (insufficient free
RAM: exit with emulator RAM troubleshooting message, even at `-memory 2048`), so
live rocker-flip interaction on emulator is **not** claimed. Rocker/dial behavior is
covered by Robolectric tests (performClick/listener discipline, keyboard stepping,
saved-state) and A53 visual state fidelity. Widgets and the QS tile were reviewed
and intentionally left unchanged (RemoteViews cannot host custom Views; existing
contracts preserved — the DevGuard pill widget was visible ON on the A53 home
screen during testing).

### Still not verified after PR #11

- Live rocker flip on a running device/emulator (Robolectric-covered; A53 flipping
  Dev/USB would violate the test-safety rule, emulator unavailable this round).
- TalkBack pass on hardware (node-info semantics are unit-tested; no device
  TalkBack run was performed).

