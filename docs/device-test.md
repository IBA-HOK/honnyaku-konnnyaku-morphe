# Android device testing

This page is the device-side companion to the host tests in `tests/`. It defines
the manual regression matrix, the latency protocol and the release screenshot
process for HKM Keyboard release candidates.

**This file contains no device results.** A result is valid only when it was
observed on the connected device for the build under test. Do not copy results
from another build, another device or an earlier run. A case that cannot be run
is `SKIP`, not pass.

Host benchmarks in `tests/benchmark-native.py` measure PC timings and never
replace an Android measurement.

## Ground rules

- Use a **dedicated test device and test account**. Assume the device is
  untrusted for private content: do not type real messages, passwords, account
  names or one-time codes, and do not open personal apps.
- Use only the synthetic strings in this document and
  `tests/device-fixture.html`. The fixture is self-contained and makes no
  network requests.
- **No live text logs.** Do not run `adb logcat`, `uiautomator dump`, clipboard
  dumps or screen-content scrapers during real input. The scripts here never do
  so. Do not attach logcat/bugreport output that might contain typed text
  without first checking it on the dedicated device.
- The default `tests/device.sh` mode is **read-only**: it only reads package,
  IME, property and storage information. It changes no device setting and writes
  no file.
- Interactive regression, screen capture and recording are **explicitly
  opt-in** and require a terminal so you can confirm each step. They use
  synthetic data only.
- The scripts never press **Send**, never write or clear the clipboard (apart
  from the fixture's explicit test buttons) and never change the IME selection.
- Avoid testing password, banking, health or work accounts, even on a test
  device. The documented field restrictions are a privacy feature, not a
  guarantee for mislabelled fields.

## Host and device prerequisites

Required on the host: `adb` (with USB debugging authorized), a POSIX shell and
coreutils `timeout`. Python 3 is only needed for the optional local fixture
server.

The documented device target is ARM64 Android 9 (API 28) or later, with at least
1 GiB free for the model. Keep official Gboard installed and enabled as a
fallback.

On the device:

1. Install the release-candidate `hkm-keyboard.apk`, ideally over an earlier HKM
   build with `adb install -r` only when testing updates. Verify the APK hash
   against the release `SHA256SUMS` and record the tag/commit.
2. Open **HKM Keyboard** and download the model (about 480 MiB) if it is not
   installed. The model is obtained under the PLaMo Community License.
3. Enable HKM Keyboard in Android input-method settings and select it. Confirm
   official Gboard remains installed and enabled.
4. Clear recent notifications, the clipboard, autofill suggestions and recent
   apps of real content before interactive testing.
5. Record: device model, Android build, locale, display size/density, font
   scale, HKM version, installed model release, release tag and APK hash.

A fresh install with no saved preferences must start with **Auto -> English**
and translation **off**. The UI follows the device locale (Japanese labels on
Japanese-locale devices, English otherwise).

### Read-only preflight

```sh
./tests/device.sh
```

The default check verifies, without prompting:

- Android API 28+ and an `arm64-v8a` ABI;
- `com.google.android.inputmethod.latin` (Gboard) and `jp.hkm.gboard`
  (HKM Keyboard) are both installed and enabled as IMEs;
- both have different UIDs;
- free space on `/data` is sufficient (a warning below 1 GiB);
- and prints the package versions, current IME, display and locale.

It does not install, select or enable anything. Use `ANDROID_SERIAL` or
`--serial SERIAL` when more than one device is attached.

If adb is usable but no device is connected, the check prints a `SKIP:` line,
changes nothing and exits with status **2**. Exit **1** means a connected
device failed a check, an opt-in run failed or a screenshot set was left
incomplete by a skipped shot. Exit **64** is a usage error. The script's help
lists all modes and environment variables.

The preflight does not read app-private files, so the installed model must be
confirmed in the app's settings screen (see SET-1).

## Synthetic fixture

Serve the fixture from the repository root on localhost and forward it over
USB. This replaces nothing on the device except an `adb reverse` rule and the
browser screen; both are removed when done. Do not bind the server to a LAN
interface.

```sh
# terminal 1, from the repository root
python3 -m http.server 8765 --bind 127.0.0.1

# terminal 2
adb reverse tcp:8765 tcp:8765
adb shell am start -a android.intent.action.VIEW \
  -d http://127.0.0.1:8765/tests/device-fixture.html
```

When finished, remove the rule with `adb reverse --remove tcp:8765` and stop
the server. If port 8765 is busy, use another local port consistently for both
commands.

The fixture has:

| Control | Purpose |
| --- | --- |
| Normal text, e-mail, URL | supported text fields for live translation |
| Password and numeric fields | must not show the HKM bar |
| 97-unit field | live translation skips it; details can read it |
| 4097-unit field | details must refuse it |
| Selection sample | pre-filled text for selection checks |
| Protected-token sample | `@hkm_test`, a URL, an e-mail, inline code and two synthetic names |
| Copy message A / B | synthetic received-message samples |
| Copy 480-unit / 481-unit message | receive-limit boundary samples |
| Clear clipboard | test-only attempt; some browsers refuse to write an empty clipboard |

The page has no external resources and sends nothing to a server. The copy
buttons need a foreground browser and may be denied; if so, select the text and
copy it manually. Use **Chrome Incognito** for the no-learning field check, not
a saved login.

## Opt-in regression checklist

```sh
./tests/device.sh --interactive
```

The script prompts once for confirmation, prints the cases below and records
each as pass, fail or skip. It does not automate the UI. You can quit at any
point; the summary lists all failed and skipped case IDs, and an aborted run is
not a pass. Reproduce the steps manually on the device.

Use a notes app for bar tests and Chrome (through the fixture) unless a case
says otherwise. Keep the HKM bar visible and confirm Gboard's candidate strip is
still usable in every supported field.

### SET-1 Setup, release identity and model

- Confirm the installed HKM version matches the artifact under test (and its
  host-side hash matches `SHA256SUMS`).
- On a first run, the setup guide shows the four steps (model, language pair,
  keyboard, try it out). Status must become ready as each step is completed.
  The "try it out" field is not saved or sent.
- HKM Settings must report the model as installed. The default pair on clean
  data is Auto -> English; translation starts off.
- Official Gboard remains installed, enabled and selectable.
- If testing an update over an earlier HKM build, confirm the model, language
  pair and other settings survive. Drafts, previews and undo history must not.

### UI-1 Bar modes and controls

- In portrait, with translation on, the normal bar shows the original and
  preview lines above its control row. Compact layout shows the two lines side
  by side in a shorter bar. With translation off, the preview area collapses
  and the bar remains as a control row; the close button, not the switch,
  dismisses it for that field.
- Gboard's candidate strip remains visible and tappable. The switch, language
  buttons, receive action, undo (when present), details (`...`), settings gear
  and close button all respond and are not clipped.
- The close button hides the bar only for the current field. Moving to another
  field shows it again.
- The switch is persisted according to the scope chosen in APP-1.

### UI-2 Appearance and readability

- In Settings > Appearance > Theme choose Follow system, Light and Dark in
  turn. Return to a field and reopen the keyboard (then a card or language
  menu).
- Bar, receive card, panel, menus and settings must use the selected palette,
  keep all text readable and keep every control tappable. No old-theme surface
  should remain.
- With Follow system, changing the device's day/night mode changes the palette
  on the next opening. Record the selected mode in the result.

### UI-3 Insets and touchability

- Open the fixture in Chrome and focus its normal field. Also test one
  `adjustResize` app and one edge-to-edge app if available.
- With the bar visible, the app's input, cursor and content lift above the bar;
  the bar and candidate strip both accept touches; typing works; no blank gap
  or dead touch band appears.
- Hide/reopen the keyboard and confirm the inset returns. Switch from a
  supported to an unsupported field and back: no stale inset or hidden touch
  region remains.
- State the apps and versions used. Receive-card and details-panel insets are
  covered by RCV-4 and DET-1.

### UI-4 Rotation, extract, floating, split and multi-window

- Rotate portrait/landscape with enough room, then into a landscape layout
  with very little room above the keyboard.
- Enter fullscreen extract mode if the system/app offers it. Try Gboard's
  floating and split layouts and one app in multi-window.
- Expected: with enough room the bar is above the keyboard; with too little
  room or in fullscreen extract the bar is absent rather than clipped. The
  keyboard and editor stay usable.
- Floating and split keyboards are documented as experimental. Record their
  position or absence; a crash, stuck overlay or blocked input is a failure.

### SEL-1 Live translation and text selection

- Type a synthetic phrase, wait for the live translation, then select part of
  the text with the handles.
- Live preview must pause/clear and show no stale translation; a hint pointing
  to details is expected. Tapping the bar while a selection exists must not
  overwrite the selection or apply an old result.
- Clear the selection and translation resumes for the current line. Switching
  fields while a selection exists must not carry that text into the next field.
- Live translation never translates a selection; DET-1 is the explicit path for
  that.

### DET-1 Details and manual translation

- Open details with the `...` button and by long-pressing the preview.
- With a live result present, the panel shows the complete original, the
  complete result and the language pair. Nothing is truncated and there is no
  Send or Share action.
- With no current live result, select synthetic text or put the cursor at the
  end of a line longer than 96 UTF-16 units and open details. Opening reads the
  text but must not translate it until **Translate** is pressed. Text above
  4096 UTF-16 units is refused with a message instead of being truncated.
- **Reverse** translates the result back for comparison. It is not a guarantee
  of accuracy and is never the text written by Apply.
- **Apply** writes the forward result only when the captured field/connection,
  selected text or line, and selection offsets still match. It must never press
  Send. Cancel stops an in-flight operation.
- Closing the panel restores the bar. Applying a long selection/line does not
  make the bar automatically re-translate the whole replacement into a loop.
- On editors that refuse replacement, the panel may show "cannot apply"; record
  the app. The panel reads a selection or long text only after you explicitly
  open it.

### UND-1 Staged replies and undo

- With translation on, focus the end of a line, type a synthetic phrase and
  apply the result. The Undo button appears.
- Type an additional synthetic suffix and wait: only the suffix translates,
  because the committed prefix still matches. Apply that result.
- Tap Undo: the newest commit reverts while text typed after the commit is
  preserved. Repeat to check multiple levels. The last eight commits of this
  input session are kept in memory; older history is not undoable.
- The bar may read back the committed prefix (up to 4096 units plus a boundary
  unit) to verify it still matches. It must not write when the current text
  differs from what was translated.
- Editing the committed prefix, moving the cursor mid-line, changing fields or
  switching translation off invalidates the undo history. Undo must never apply
  to another field.
- Applying requires the cursor at the line end and no selection. Text typed
  while a translation is pending must not be overwritten by a late result.
- Some editors support preview only; record the app if apply/undo is refused.

### PRV-1 Unsupported fields and URL setting

- In the fixture, focus the password field and the numeric field. No HKM bar,
  card or panel may appear; official Gboard must still type.
- Open the fixture in Chrome Incognito and focus the URL/search field. No HKM
  bar may appear there (no-learning/Incognito field).
- In normal Chrome the URL/search field is supported by default. Turn off
  Settings > Privacy > Translate in URL and search fields: a URL field then
  gets no bar, while ordinary text still translates. Turn it back on and
  confirm the URL field works again.
- Move from a supported text field directly to a password field: the bar/card
  must disappear and no preview or card may survive. Apps can misreport field
  types; do not test this with real secrets.

### PRV-2 Protected names and built-in tokens

- In Settings > Privacy > Protected names enter synthetic names `Zorblax` and
  `Qwintar`, then Save. The list is literal and case-sensitive, not a regular
  expression; blank lines and duplicates are removed and the UI enforces the
  entry limits (up to 200 names, 64 characters each).
- Translate the fixture's protected-token sample. Every literal name, the
  `@mention`, URL, e-mail address and the closed backtick span must appear
  unchanged while ordinary words are translated.
- Remove the names and translate again: the built-in mention/URL/e-mail/code
  protection still applies, while the former names are no longer specially
  protected.
- Protected spans are not sent to the model; the remaining gaps are translated
  separately and whitespace is restored exactly. At most 12 translated gaps are
  allowed per request; a request that would need more must fail as a whole
  rather than return a partial mix.
- Check the same sample through the receive card and details panel, since all
  three paths use the same protection step.

### PRV-3 Local-only operation and data minimisation

- After the model is installed, switch to airplane mode (or disable Wi-Fi and
  mobile data) and translate synthetic text from the bar and a receive card.
  Both must still work. Restore the network afterwards.
- Force-stop HKM (or reboot) and reopen a field: typed text, previews, received
  text, undo history and detail-panel text must not reappear. Model, language
  pair and user settings may persist.
- Confirm HKM's text is not exposed in a notification or lock-screen preview.
- This is an observational offline check, not a packet capture. Translation is
  local; the model downloader is the documented network user.

### APP-1 Application rules and translation-mode scope

- Settings > Translation > Remember the bar's on/off has three choices: This
  field only, This app only and All apps. Verify that the Translate switch
  starts off in a new field (field mode), is remembered across fields within the
  toggled app (app mode), or is remembered across apps (global mode).
- Find a test app's package ID with `adb shell pm list packages` and a known
  name filter, for example `... | grep -i chrome` for Chrome. Do not dump UI
  text. In Settings > Per-app profiles enter that package ID and load it.
- Block translation in that app: no bar or card may appear there, while another
  app still translates. Unblock it. If an app is blocked, its automatic-on
  choice is stored but inactive.
- Turn on "Turn translation on automatically" for the app: translation starts
  on when that app opens, unless the app is blocked.
- Give the app its own language pair (choose a non-"Follow global" pair). The
  bar in that app must use it. Changing the pair from that bar must update the
  app profile, not the global pair. Remove the profile and confirm the app falls
  back to the global pair. The same profile state must survive reopening
  Settings and restarting the keyboard.

### PWR-1 Lock screen and screen off

- With translation on and a receive card open, lock the device and turn the
  screen off. No bar, translation, card or typed text may be visible on the
  lock screen or in notifications.
- Unlock, return to the field and confirm the keyboard recovers without a crash
  or a background clipboard update. Repeat with HKM Settings open when the
  device locks.
- Record the lock-screen/notification behaviour, not just whether the app
  restarted.

### PWR-2 Restart, process death and keyboard switch

- Rotate several times, switch official Gboard -> HKM -> back, then force-stop
  HKM (for example `adb shell am force-stop jp.hkm.gboard`) or reboot with
  translation on and a receive card open.
- Reopen a field. The keyboard must restart without a crash; model, language
  pair and saved settings persist; translation-mode persistence must match the
  chosen scope; and selected app rules still apply. There must be no ghost bar
  or stuck touch region.
- Draft text, preview, receive card contents, clipboard-driven updates and undo
  history must not persist.

### PWR-3 Power-saving setting and battery saver

- Turn on Settings > Power saving, reopen the field or start a fresh
  translation, and compare with it off. Translation must still work, may be
  slower, and must not crash. It persists across reopening. Then also test with
  Android's system battery saver enabled.
- The setting deliberately lengthens bar polling/typing delays and reduces the
  inference thread count for the lower-power path. Do not claim a specific
  thread count from the UI; if you report a speed change, measure warm latency
  with the protocol below, with the setting on and off.

### RCV-1 Receive card, pin, refresh, collapse and close

- Use the fixture to copy synthetic message A. In an empty reply field on the
  HKM bar, tap Translate received. The card shows translation first, then the
  original, with source/target dropdowns in the header.
- The card stays open while you type and while the bar translates a reply.
- Pin it, hide the keyboard, copy B and reopen the keyboard. Translate received
  opens automatically and shows B with automatic clipboard updates enabled.
  Repeat with an empty clipboard and a new eligible input field. Protected
  fields must not open the card. No clipboard listener runs while hidden.
- Unpin, hide and reopen: the card stays closed. Repeat with Pin followed by
  X or Close received; both must cancel automatic opening.
- Collapse hides only the reading area, keeping the header and actions and the
  message state; Expand restores it. Collapse is per card. Pin lasts for the
  keyboard process only, not across a force-stop.
- Close with X, with Close received, and by switching fields. The card must
  never write to or clear the clipboard. Opening a card reads the clipboard
  once even when automatic updates are off (see RCV-3).

### RCV-2 Reply priority, reply pair and card languages

- With the card open, copy a new synthetic message and immediately type a
  reply worth translating. The reply must not be starved; an in-flight receive
  translation may be preempted but must then restart or finish, and the card
  must not be left blank forever.
- Use the card's Reply action with a concrete received source. It must set the
  reply pair to the received target as source and the received source as
  target (your language -> the other language) without changing the received
  message. Check the bar's Src/Tgt and the saved pair. If the received source is
  Auto, Reply asks for a concrete source first instead of guessing.
- Change each card dropdown while a message is present: the card re-translates
  immediately, tapping the same dropdown again closes it, and the bar's
  outgoing pair is unchanged until Reply is used.
- The card's languages are per card; they are not settings.

### RCV-3 Clipboard opt-out, limits and lifetime

- Turn off Settings > Privacy > Refresh the received card from the clipboard.
  Copy message A, then open the card. Opening still reads the current clipboard
  once. While the card stays open, copy message B: it must not update by
  itself. Refresh explicitly loads B.
- Test an empty clipboard, whitespace, a message longer than 480 UTF-16 units
  and a copied non-text item. Expect no crash, a clear hint/refusal and no
  silent truncation. A 480-unit synthetic message works; 481 is refused.
- Close the card, copy another message, wait: no background listener activity
  or update may occur. Reopening reads the current clipboard once, as expected.
- Confirm that none of these operations changed the clipboard. Paste it into a
  synthetic field to verify.

### RCV-4 Receive-card insets and layout

- Open the card in the fixture in Chrome and in a chat app that resizes or pans
  for the keyboard. The app's input area must lift above the entire card, not
  only the HKM bar.
- Collapsing the card reduces the reported inset; closing restores the bar
  height. Header dropdowns open below the tapped button, stay reachable, and
  close on a second tap.
- Long card content scrolls instead of covering or trapping the editor.
- On rotation or when there is too little space, the card may refuse to open
  with a message. It must never hide the editor or leave a touch dead zone.

### LNG-1 Language menus, saved pairs and swap

- From either bar language menu choose a language, save the current pair and
  use Swap with a concrete pair (for example English -> Japanese becomes
  Japanese -> English). Select a saved pair and then unsave it.
- Re-selecting the active language must close the menu without discarding the
  current draft.
- Open Settings and change source/target: this edits the global pair. On
  returning to an app with no profile, the bar uses it. Settings save
  immediately and survive reopening.
- On an app with its own pair, the bar's pair changes that profile only. The
  global pair must not change.
- With Auto as a source there is no Auto target, so the swap behaviour is
  device-specific; record what the build does rather than assuming.

### LNG-2 Defaults, receive pairing, locale and Easy Japanese

- On clean data, the outgoing pair is Auto -> English regardless of device
  locale. The primary UI language follows the device locale: Japanese labels on
  a Japanese-locale device, English otherwise.
- The card's initial pair is derived from the outgoing pair: the outgoing target
  becomes the card's source; the outgoing source becomes the card's target;
  when the outgoing source is Auto, the device language becomes the card's
  target; if both ends would match, the card's source becomes Auto. Examples:

  | Device locale | Outgoing pair | Card initial pair |
  | --- | --- | --- |
  | English | Auto -> English | Auto -> English |
  | Japanese | Auto -> English | English -> Japanese |
  | any | English -> Japanese | Japanese -> English |
  | English | Auto -> Japanese | Japanese -> English |

- Verify English -> Japanese and the default Auto -> English case. Confirm Easy
  Japanese (`やさしい日本語`) is selectable as a target and translates.
- Change the device locale (or test a second device) and reconfirm UI labels and
  receive defaults. Saved language pairs must not be corrupted. Do not clear
  app data of a device whose model you need for other cases unless you plan to
  download it again.

## Optional slow setup and model-management checks

Not part of `--interactive` because they need network and can take minutes or
delete the model. Do them only on a dedicated test device, and restore the
model before the regression run.

- **Try it out:** on the setup guide, the sample field accepts typing with HKM
  and is not saved or sent.
- **Wi-Fi only:** enable Download over Wi-Fi only, turn off Wi-Fi while keeping
  mobile data, and start/retry a model download. It must wait rather than
  consume mobile data; connecting Wi-Fi must let it proceed.
- **Check/install update:** with network available, check for an update and
  install a newer published model if offered. The status must distinguish
  checking, downloading, verifying and installed states.
- **Reinstall/delete:** delete the model only after recording that translation
  refuses with a clear message. Reinstall, confirm the SHA-256 check succeeds and
  translation works again. Never delete the only copy of a model the release
  test still needs.

## Latency measurement

Latency here means **end-to-end, user-visible time on the device**: from the
last typed character on screen to the first frame where the complete
translation is visible in the bar. It includes the bar's own typing debounce
and, for a cold run, model loading. It excludes the network (translation is
local) and does not use host benchmark timings.

Record these definitions:

- **Warm:** HKM and the model are already loaded; at least one bar translation
  has succeeded since the last HKM process start.
- **Cold:** the first translation after HKM's process was stopped/restarted
  (force-stop or reboot) with its model already installed. It includes model
  loading.
- **Receive:** optional, from tapping Translate received (or changing the
  clipboard while the card is auto-updating) to the complete card text visible.
  State which trigger was used.

### Fixed conditions

For a comparable measurement, keep all of these fixed and record them:

- device, Android build, HKM version/model release, release tag and APK hash;
- language pair and source mode, including whether source is Auto;
- the exact phrase, screen orientation, keyboard layout (normal/compact) and
  bar settings (theme, scope, power saving on/off, protected names list);
- display size/font scale, locale, screen brightness/refresh rate if relevant,
  battery/thermal state and whether the device was charging;
- the same app/field and a field with no selection and no existing committed
  text unless the run is specifically staged.

Use the fixed phrases in the fixture:

- English: `Good morning. Where is the station?`
- English longer: `Good morning. Could you tell me where the nearest station is?`
- Japanese: `明日の会議は午後三時からです。`

### Recording frame-accurate runs

`tests/device.sh --latency DIR` records one run at a time with
`screenrecord --bugreport`, which adds timestamp information for frame-by-frame
reading. It records for `DEVICE_RECORD_SECONDS` (default 45, 5..180), pulls the
video into `DIR`, writes a sidecar metadata file, and removes the temporary
device copy. It does not analyse the video or produce a number for you.

Before starting the recorder:

1. Put the device in the fixed state, with the field empty, keyboard and bar
   showing, and the phrase ready to type.
2. For a cold run, force-stop HKM first, then start the recorder and reopen the
   field; type only after the keyboard and bar are ready. For a warm run, do at
   least one successful translation first.
3. Review the privacy checklist: only synthetic text may be visible; no
   notifications, recents or clipboard hints with real content.

Answer the script's synthetic-data confirmation and then its start prompt. Once
recording starts, type the phrase promptly, stop typing, and wait until the
complete translation is visible. Let the recording finish. Repeat for at least
five warm runs and at least three cold runs (more for noisy devices). For a
power-saving comparison, record a separate set with the setting on, using the
same order and conditions.

### Reading the timing

1. Open the recording in a player that can step frame by frame. Read the
   timestamp overlay (`--bugreport`) or the frame timestamps; do not use a
   wristwatch or adb wall-clock time.
2. Find the frame where the last typed character of the phrase appears and the
   frame where the full translation first appears.
3. Subtract those timestamps. This is the reported latency. Use the same
   definition for every run. Note any dropped frames or visible stutter.
4. Report individual values plus median, minimum and maximum. Do not invent a
   number for a run that was not recorded; mark it not measured. If the device
   cannot produce a usable recording, record that fact and use an external
   60 fps camera with the same definition, clearly labelled as external.
5. Keep raw recordings with the run metadata if they are needed for review; they
   contain synthetic content only. If they do not need to be retained, delete
   them.

`ffprobe` can list frame timestamps when a player does not expose them, for
example:

```sh
ffprobe -v error -select_streams v:0 \
  -show_entries frame=best_effort_timestamp_time -of csv=p=0 RECORDING.mp4
```

Use the video's timestamps, not the host's wall clock. A 60 fps recording has
about 16.7 ms between frames; do not report precision the recording cannot
support.

## Release screenshot process

Screenshots are release documentation, not proof that a test passed. Take them
only from a real device (or clearly label an emulator screenshot as such) and
only after reviewing the corresponding regression run. Never composite,
repaint, replace UI text or use another build's image.

### Prepare a reproducible device state

- Use the release-candidate APK whose hash you will publish, with the model
  installed and both keyboards installed and enabled.
- Use a dedicated test device with synthetic content only. Remove real
  notifications, accounts, clipboard content, autofill, recents and personal
  backgrounds/icons. Turn off or clear notification previews; consider Do Not
  Disturb.
- Fix and record: device, Android build, locale, theme (Follow system/Light/Dark
  plus day/night), display size/density, font scale, keyboard layout, language
  pair, source mode, scope and any compact/power-saving settings. The capture
  script writes most device metadata to `manifest.txt`.
- For consistent status-bar time/battery you may use Android's demo mode on a
  dedicated device if it is supported; record that you used it and exit demo
  mode afterwards. It is not required.
- Use the fixture via the local server for the password/no-bar and card shots.
  Have Chrome and the notes app pre-opened with synthetic content.

### Capture

```sh
./tests/device.sh --capture build/device/screenshots/<release-tag>
```

`DIR` must be new or empty. The script asks you to confirm synthetic-only data,
then prompts for each shot; press Enter when the device shows the requested
state, `s` to skip or `q` to stop. Skipping or stopping marks the manifest
incomplete. For a release set, do not present an incomplete set as complete.

| File | State to show |
| --- | --- |
| `01-settings.png` | HKM Settings with model installed and language controls visible |
| `02-bar-idle.png` | Empty synthetic field, bar in its translation-off/normal state |
| `03-bar-translated.png` | Synthetic phrase with original and translated preview, candidates visible |
| `04-bar-compact.png` | Compact layout with a synthetic translation (skip only if the build has no compact mode) |
| `05-bar-applied-undo.png` | Applied translation with Undo visible |
| `06-details.png` | Details panel with full result and, if shown, reverse translation |
| `07-language-menu.png` | Bar language menu with saved pair/swap entries |
| `08-receive-card.png` | Receive card with synthetic message, translation/original and actions |
| `09-password-no-bar.png` | Fixture password field with keyboard open and no HKM bar |
| `10-landscape.png` | Landscape bar above the keyboard with enough room (skip if no usable landscape state; record why) |

The script saves raw `adb exec-out screencap -p` PNGs and `manifest.txt` with
the device/package/display metadata, firmware fingerprint, capture list and
complete/incomplete status. It deliberately does not record the device serial
number. Do not stream the screen or use a live-text log to prepare a shot.

### Review and publish

- Inspect every PNG at full size. If any personal content, notification,
  account name or real message appears, discard the shot (and the file) and
  retake it from a clean state. Do not blur your way past the synthetic-data
  rule.
- Confirm `manifest.txt` says `capture_status: complete` and has no skipped
  entries you intended to include. Confirm each row matches the actual image.
- Raw output is the reference. If cropping or redaction is unavoidable, keep
  the original, record the modification and never change the represented UI
  state. Better to retake.
- Publish only with the release notes and device/build identifiers. Do not use
  screenshots to claim a physical-device test that was not run; the release
  notes must still state what was actually verified.

## Recording results

Use a copy of this structure in the release ticket or test report; leave cells
blank until observed. Record the host time, build/tag/commit, APK SHA-256, model
release, device, Android build and locale.

```text
Release / tag / commit:
APK SHA-256:
Model release:
Device / Android / locale / display / font scale:
Tester / date:
Preflight ./tests/device.sh: PASS / FAIL (note)
Interactive run: 21 cases; passed ___; failed ___; skipped ___ (list)
Failed case IDs and observations:
Skipped case IDs and why:
Screenshots directory / manifest status:
Latency method: bar / receive / other (state)
Warm runs (ms): ___ ___ ___ ___ ___
Cold runs (ms): ___ ___ ___
Median / min / max:
Conditions (pair, phrase, power saving, charging, thermal):
```

A release check is complete only when every non-optional case has a result, all
skips are explained, the release-candidate build and model are identified, and
the latency and screenshot conditions are recorded. Never fill in the blanks
with estimates or results from a different device.

## 日本語の要点

- 既定の `./tests/device.sh` は **読み取り専用** です。端末設定・パッケージ・
  クリップボード・入力文字を変更せず、ファイルも書きません。端末未接続なら
  `SKIP:` を表示して終了コード 2 で終わります。
- `--interactive` は明示的なオプトインです。確認後に 21 ケースを順に表示する
  ので、テスト担当者が端末を操作して pass / fail / skip を記録します。テスト
  データは合成文字列と `tests/device-fixture.html` だけを使ってください。
- 個人のメッセージ・パスワード・クリップボード・通知・実アカウントを表示し
  ないでください。`adb logcat`、`uiautomator dump`、クリップボードのダンプ、
  入力内容を含む画面録画の共有は禁止です。壊れた端末や失敗したケースを pass
  として記録せず、未実施は `SKIP` にします。
- 画面のスクリーンショットは
  `./tests/device.sh --capture <空のディレクトリ>`、待ち時間の計測は
  `./tests/device.sh --latency <ディレクトリ>` で行います。どちらも合成データ
  のみを表示して実行し、`manifest.txt` と実測値を残します。実機で観測してい
  ない数値や画像を作らないでください。
- 計測定義、固定フレーズ、実行条件、結果テンプレートは英語本文の該当節を
  参照してください。ホスト PC のベンチマーク値は Android 実機の値ではあり
  ません。
