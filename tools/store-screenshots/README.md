# Play Store screenshot bot

Replays a scripted UI flow on a device over `adb` + `uiautomator`, takes a screenshot at each `screenshot` step, and checks the results against Play Console rules. Python 3 standard library only.

```
python3 store_screenshots.py run flows/default.json --dry-run     # validate + print adb commands, no device touched
python3 store_screenshots.py run flows/default.json                  # boots AVDs, builds + installs automation, runs all profiles
python3 store_screenshots.py run flows/default.json --serial emulator-5554
python3 store_screenshots.py run flows/default.json --profile phone
python3 store_screenshots.py check output                          # re-validate existing shots
python3 store_screenshots.py check-graphics ../../app/src/main/ic_launcher-playstore.png feature.png
python3 -m unittest test_store_screenshots                          # tool's own tests
```

Output: `output/<profile>/NN_<name>.png`, one folder per Play device type (phone, tablet-7, tablet-10).

## The `automation` build type
The bot uses a dedicated build type, `automation` (`./gradlew :app:assembleAutomation`), not plain debug. It is debug-derived (so `FLAG_SECURE` is off and the Keystore key needs no biometric - release builds would screenshot blank), plus bypasses guarded by `BuildConfig.AUTOMATION`, which is true only in this type:

- **Skip onboarding** - launch extra `automation_skip_onboarding` sets up the biometric lock so the flow lands on Home.
- **Seed demo secrets** - launch extra `automation_seed` inserts five made-up secrets (only into an empty vault). See `AutomationBootstrap.kt`.
- **No analytics** - events are dropped, so bot runs don't pollute real usage data.
- **No Developer Options** entry in Settings.

Pass the extras from a flow with `{ "action": "launch", "extras": { "automation_seed": true } }`. Release and plain debug builds ignore them. It installs as `com.pulse.rune.vault.auto` (debug is `.debug`), so it sits next to your real install. `activity` in the flow file must be the fully qualified class, since a relative `.MainActivity` would resolve against the suffixed package.

## Emulators
A profile can name an AVD (`"avd": "Pixel_8_API_34"`; list yours with `store_screenshots.py emulators`). The tool boots it if it isn't running, reuses it across profiles, and shuts down only emulators it started itself (`--keep-emulator` to leave them up). `--serial` overrides this and uses that device for every profile. With `apk` and `gradleTask` set in the flow file it installs the build for you; it runs gradle first by default (incremental, so quick when nothing changed) so screenshots never come from a stale APK; `--no-build` skips that, `--no-install` skips installing.

## Flow file (JSON)
Top level: `package`, `activity`, `apk`, `gradleTask`, `outputDir`, `demoMode` (clean status bar: 12:00, full battery, no notifications; default true), `stepDelay`, `defaultTimeout`, `profiles`, `setup`, `flow`.

**profiles** - each `{ "name", "folder"? }`. Add `"size": "1200x1920", "density": 320` to override the display with `wm size/density` (always reset afterwards, even on failure). That lets one phone produce 7" and 10" tablet layouts (sw600dp / sw800dp); with no `size` the device is used as-is - but tall 20:9 phones (e.g. 1080x2400) exceed Play's 2:1 limit, which is why the sample phone profile forces 1080x1920. Use an emulator if you would rather not change a real device's display.

**steps** - objects with an `action`:

| action | fields |
|---|---|
| `launch` | `extras` (object of intent extras) |
| `stop`, `clear_data` | |
| `tap` | a selector, or `"xy": [x, y]` |
| `type` | `text`; with a selector it taps that field first |
| `key` | `BACK HOME ENTER TAB DEL APP_SWITCH DPAD_UP DPAD_DOWN ESCAPE` |
| `swipe` | `direction`: up/down/left/right |
| `wait` | `seconds` |
| `wait_for` | a selector, `timeout` |
| `screenshot` | `name` |
| `grant_permission` | `permission` |
| `night_mode` | `enabled` true/false - system dark theme (`cmd uimode night`); the device's original setting is restored when the profile finishes |

Selector keys: `text`, `text_contains`, `desc` (content-desc), `desc_contains`, `text_or_desc` (matches either - e.g. a label that is text in a drawer but only a content description on an icon rail), `id` (resource-id suffix), `class`, `index` (nth match). Any step also takes `timeout`, `profiles` (run only for the named profiles, e.g. a drawer shot that only exists on phones), `optional` (skip the step instead of failing when it can't be done, e.g. a button that only exists on phones), `then_wait`, `comment`.

Compose screens have no resource ids, so match on visible `text` or on `contentDescription`. To find what to match, run `adb exec-out uiautomator dump /dev/tty` on the screen in question.

`setup` runs before `flow` in every profile, so each profile starts from a clean state.

## Play rules checked (edit the constants at the top of the script)
Screenshots: PNG/JPEG, each side 320-3840 px, longer side at most 2x the shorter, under 8 MB, 2-8 per device type. Icon 512x512, feature graphic 1024x500. Verify against the current Play Console help before upload - Google changes these.

## Not covered yet
Feature graphic generation, device frames/marketing captions, and per-locale runs.
