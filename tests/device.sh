#!/usr/bin/env bash
# Android device checks for HKM Keyboard.
#
# The default run is a read-only coexistence and setup check. It changes no
# device setting and writes no file. Guided regression, screenshot capture and
# latency recording require an explicit flag and a terminal, and ask for
# confirmation before interaction. They use synthetic test data only.
#
# See docs/device-test.md for the manual regression matrix, the latency
# protocol and the release screenshot process.
set -euo pipefail

STOCK_IME=com.google.android.inputmethod.latin
HKM_IME=jp.hkm.gboard

ADB_TIMEOUT=${ADB_TIMEOUT:-15}
RECORD_SECONDS=${DEVICE_RECORD_SECONDS:-45}

MODE=''
OUT_DIR=''
SERIAL=${ANDROID_SERIAL:-}
SERIAL_OVERRIDE=''

PREFLIGHT_FAILS=0
RESULT_PASS=0
RESULT_FAIL=0
RESULT_SKIP=0
FAILED_IDS=()
SKIPPED_IDS=()

usage() {
  cat <<'EOF'
Usage:
  tests/device.sh [--serial SERIAL]
      Read-only setup and coexistence check (the default). Changes no device
      setting, writes no file and asks no question.

  tests/device.sh --interactive [--serial SERIAL]
      Opt-in guided manual regression checklist. Uses a terminal; the script
      itself only reads device state, while you operate the device.

  tests/device.sh --capture DIR [--serial SERIAL]
      Opt-in guided release screenshot capture. DIR must not exist or must be
      empty. Only show synthetic test data. Writes PNG files and manifest.txt.

  tests/device.sh --latency DIR [--serial SERIAL]
      Opt-in screen recording for one latency run. Records for
      DEVICE_RECORD_SECONDS with --bugreport timestamps into DIR, removes the
      temporary copy on the device, and does not analyse or invent results.

  tests/device.sh --help
      Show this help.

Environment:
  ANDROID_SERIAL         Device serial when more than one device is attached.
  ADB_TIMEOUT            Per-command adb timeout in seconds (default 15).
  DEVICE_RECORD_SECONDS  Latency recording length, 5..180 (default 45).

Exit status:
  0   Check passed, capture with no skipped shots completed, recording
      completed, or interactive run finished with no failed cases.
  1   A check failed, a case failed, a capture set was incomplete, or an
      opt-in run was aborted. Also used for I/O failures such as a failed
      screenshot.
  2   Skipped: adb is unavailable, no usable device is connected, the selected
      device is offline/unauthorized, or the connection to it failed. Nothing
      was changed.
  64  Usage error: unknown option, missing argument, or no controlling terminal
      for an interactive mode.

The interactive modes only read device state, except that --latency creates one
temporary screenrecord file on the device and removes it afterwards. They never
shell out typed text, never read the clipboard, never run logcat and never
modify settings or packages. See docs/device-test.md for the manual steps.
EOF
}

die_usage() {
  printf 'error: %s\n\n' "$*" >&2
  usage >&2
  exit 64
}

die_skip() {
  printf 'SKIP: %s\n' "$*" >&2
  exit 2
}

die_error() {
  printf 'ERROR: %s\n' "$*" >&2
  exit 1
}

info() { printf '  %s\n' "$*"; }
section() { printf '\n== %s ==\n' "$*"; }

mark_pass() { printf '  PASS  %s\n' "$*"; }
mark_fail() {
  printf '  FAIL  %s\n' "$*"
  PREFLIGHT_FAILS=$((PREFLIGHT_FAILS + 1))
}
mark_warn() { printf '  WARN  %s\n' "$*"; }

set_mode() {
  if [[ -n $MODE ]]; then
    die_usage "Choose only one of --interactive, --capture and --latency."
  fi
  MODE=$1
}

while (($# > 0)); do
  case "$1" in
    -h|--help)
      usage
      exit 0
      ;;
    --interactive)
      set_mode interactive
      shift
      ;;
    --capture)
      (($# >= 2)) || die_usage "--capture needs an output directory."
      [[ -n $2 ]] || die_usage "--capture needs a non-empty output directory."
      set_mode capture
      OUT_DIR=$2
      shift 2
      ;;
    --latency)
      (($# >= 2)) || die_usage "--latency needs an output directory."
      [[ -n $2 ]] || die_usage "--latency needs a non-empty output directory."
      set_mode latency
      OUT_DIR=$2
      shift 2
      ;;
    --serial)
      (($# >= 2)) || die_usage "--serial needs an adb device serial."
      [[ -n $2 ]] || die_usage "--serial needs a non-empty device serial."
      SERIAL_OVERRIDE=$2
      shift 2
      ;;
    --)
      shift
      (($# == 0)) || die_usage "Unexpected argument: $1"
      ;;
    *)
      die_usage "Unknown option: $1"
      ;;
  esac
done

if [[ -z $MODE ]]; then MODE=preflight; fi
if [[ -n $SERIAL_OVERRIDE ]]; then SERIAL=$SERIAL_OVERRIDE; fi

if [[ ! $ADB_TIMEOUT =~ ^[0-9]+$ ]] || ((ADB_TIMEOUT < 1)); then
  die_usage "ADB_TIMEOUT must be a positive integer number of seconds."
fi
if [[ ! $RECORD_SECONDS =~ ^[0-9]+$ ]] || ((RECORD_SECONDS < 5 || RECORD_SECONDS > 180)); then
  die_usage "DEVICE_RECORD_SECONDS must be an integer from 5 to 180."
fi

command -v adb >/dev/null 2>&1 || die_skip "adb is not installed or not on PATH."
command -v timeout >/dev/null 2>&1 || die_skip "timeout(1) is required to bound adb calls."

adb_list() {
  timeout "$ADB_TIMEOUT" adb devices 2>/dev/null
}

# Resolve exactly one usable adb device. Sets SERIAL.
select_device() {
  local devices state ready=() unavailable=() line
  if ! devices=$(adb_list); then
    die_skip "adb could not list devices. Check that the adb server can start."
  fi

  while IFS=$'\t' read -r line state; do
    [[ -n $line ]] || continue
    if [[ $state == device ]]; then
      ready+=("$line")
    else
      unavailable+=("$line ($state)")
    fi
  done < <(printf '%s\n' "$devices" | tr -d '\r' |
    awk 'NF >= 2 && $1 != "List" { print $1 "\t" $2 }')

  if [[ -n $SERIAL ]]; then
    local found='' selected_state=''
    while IFS=$'\t' read -r line state; do
      [[ -n $line ]] || continue
      if [[ $line == "$SERIAL" ]]; then
        found=1
        selected_state=$state
      fi
    done < <(printf '%s\n' "$devices" | tr -d '\r' |
      awk 'NF >= 2 && $1 != "List" { print $1 "\t" $2 }')
    if [[ -z $found ]]; then
      die_skip "Device '$SERIAL' is not connected. Attached: ${ready[*]:-none}$( [[ ${#unavailable[@]} -gt 0 ]] && printf '; not ready: %s' "${unavailable[*]}" )."
    fi
    if [[ $selected_state != device ]]; then
      die_skip "Device '$SERIAL' is $selected_state, not ready. Authorize USB debugging or reconnect it."
    fi
    return 0
  fi

  if ((${#ready[@]} == 0)); then
    if ((${#unavailable[@]} > 0)); then
      die_skip "No usable device. Attached but not ready: ${unavailable[*]}. Authorize USB debugging and reconnect."
    fi
    die_skip "No Android device connected. Connect a device with USB debugging enabled or set ANDROID_SERIAL."
  fi
  if ((${#ready[@]} > 1)); then
    die_skip "More than one device is ready (${ready[*]}). Set ANDROID_SERIAL or pass --serial SERIAL."
  fi
  SERIAL=${ready[0]}
}

# Read-only adb against the selected device. Every call is bounded.
run_adb() {
  timeout "$ADB_TIMEOUT" adb -s "$SERIAL" "$@"
}

device_prop() {
  local value
  value=$(run_adb shell getprop "$1" 2>/dev/null | tr -d '\r' | awk 'NR == 1' || true)
  printf '%s' "$value"
}

package_version() {
  local value
  value=$(run_adb shell dumpsys package "$1" 2>/dev/null | tr -d '\r' |
    awk '/versionName=/ { line = $0 } END { sub(/^.*versionName=/, "", line); if (line != "") print line }' || true)
  printf '%s' "$value"
}

current_ime() {
  local value
  value=$(run_adb shell settings get secure default_input_method 2>/dev/null | tr -d '\r' || true)
  printf '%s' "$value"
}

system_locales() {
  local value
  value=$(run_adb shell settings get system system_locales 2>/dev/null | tr -d '\r' || true)
  if [[ -z $value || $value == null ]]; then
    value=$(run_adb shell getprop persist.sys.locale 2>/dev/null | tr -d '\r' || true)
  fi
  printf '%s' "$value"
}

or_unknown() {
  if [[ -n ${1:-} ]]; then printf '%s' "$1"; else printf 'unknown'; fi
}

print_device_info() {
  local model manufacturer release sdk abi wm_size wm_density font_scale hkm_version stock_version ime locales
  manufacturer=$(device_prop ro.product.manufacturer)
  model=$(device_prop ro.product.model)
  release=$(device_prop ro.build.version.release)
  sdk=$(device_prop ro.build.version.sdk)
  abi=$(device_prop ro.product.cpu.abilist)
  wm_size=$(run_adb shell wm size 2>/dev/null | tr -d '\r' | tr '\n' ' ' |
    sed 's/[[:space:]]*$//' || true)
  wm_density=$(run_adb shell wm density 2>/dev/null | tr -d '\r' | awk 'NR == 1' || true)
  font_scale=$(run_adb shell settings get system font_scale 2>/dev/null | tr -d '\r' || true)
  hkm_version=$(package_version "$HKM_IME")
  stock_version=$(package_version "$STOCK_IME")
  ime=$(current_ime)
  locales=$(system_locales)

  section "Device"
  info "serial: $SERIAL"
  info "model: $(or_unknown "$manufacturer") $(or_unknown "$model")"
  info "Android: $(or_unknown "$release") (API $(or_unknown "$sdk")) / $(or_unknown "$abi")"
  info "HKM Keyboard: $(or_unknown "$hkm_version") / Gboard: $(or_unknown "$stock_version")"
  info "current IME: $(or_unknown "$ime")"
  info "locale: $(or_unknown "$locales") / font scale: $(or_unknown "$font_scale")"
  info "display: $(or_unknown "$wm_size") / density: $(or_unknown "$wm_density")"
}

package_uid() {
  local packages=$1 id=$2
  awk -v target="package:$id" '
    $1 == target {
      for (i = 2; i <= NF; i++) {
        if ($i ~ /^uid:/) {
          sub(/^uid:/, "", $i)
          print $i
          exit
        }
      }
    }' <<<"$packages"
}

ime_enabled() {
  local imes=$1 id=$2
  [[ -n $imes ]] && grep -Fq -- "$id/" <<<"$imes"
}

preflight() {
  local packages='' imes='' api='' abi='' free_kb='' uid_stock='' uid_hkm=''

  PREFLIGHT_FAILS=0
  section "Read-only preflight"
  printf '  No device setting is changed by this check.\n'

  api=$(device_prop ro.build.version.sdk)
  abi=$(device_prop ro.product.cpu.abilist)
  if [[ -z $api ]]; then
    mark_warn "Android API level could not be read."
  elif ((api < 28)); then
    mark_fail "Android API $api is below the documented Android 9 (API 28) target."
  else
    mark_pass "Android API $api (Android 9+ required)."
  fi
  if [[ -z $abi ]]; then
    mark_warn "ABI list could not be read."
  elif [[ $abi == *arm64-v8a* ]]; then
    mark_pass "ABI list includes arm64-v8a."
  else
    mark_fail "ABI list '$abi' has no arm64-v8a. Use the documented ARM64 target."
  fi

  if ! packages=$(run_adb shell pm list packages -U 2>/dev/null | tr -d '\r'); then
    mark_fail "Could not list installed packages. Check the USB connection and retry."
    packages=''
  fi
  if ! imes=$(run_adb shell ime list -s 2>/dev/null | tr -d '\r'); then
    mark_fail "Could not list enabled input methods."
    imes=''
  fi

  for id in "$STOCK_IME" "$HKM_IME"; do
    local uid label
    if [[ $id == "$STOCK_IME" ]]; then label=Gboard; else label='HKM Keyboard'; fi
    uid=$(package_uid "$packages" "$id")
    if [[ -n $uid ]]; then
      mark_pass "$label is installed: $id (uid $uid)."
    else
      mark_fail "$label is not installed or has no readable uid: $id."
    fi
    if ime_enabled "$imes" "$id"; then
      mark_pass "$label is enabled as an input method."
    else
      mark_fail "$label is not enabled as an input method: $id."
    fi
    if [[ $id == "$STOCK_IME" ]]; then uid_stock=$uid; else uid_hkm=$uid; fi
  done

  if [[ -n $uid_stock && -n $uid_hkm ]]; then
    if [[ $uid_stock != "$uid_hkm" ]]; then
      mark_pass "Gboard and HKM Keyboard have different UIDs."
    else
      mark_fail "Gboard and HKM Keyboard share UID $uid_stock; the separate-IME setup is not intact."
    fi
  fi

  free_kb=$(run_adb shell df -k /data 2>/dev/null | tr -d '\r' |
    awk 'NR == 2 { print $4 }' || true)
  if [[ $free_kb =~ ^[0-9]+$ ]]; then
    if ((free_kb < 1048576)); then
      mark_warn "Free space on /data is below 1 GiB ($((free_kb / 1024)) MiB). The model needs about 480 MiB plus working room."
    else
      mark_pass "Free space on /data is sufficient for model installation."
    fi
  fi

  if ((PREFLIGHT_FAILS > 0)); then
    printf '\nPreflight failed: %d check(s). Fix the device and run again; nothing was changed.\n' "$PREFLIGHT_FAILS"
    return 1
  fi
  printf '\nPreflight passed. No device settings were changed.\n'
  return 0
}

require_tty() {
  if ! { : </dev/tty; } 2>/dev/null; then
    die_usage "Interactive modes need a terminal and a controlling TTY for their prompts."
  fi
}

ask_yes_no() {
  local question=$1 reply
  while :; do
    printf '%s [y/N] ' "$question"
    if ! IFS= read -r reply < /dev/tty; then
      printf '\nInput closed.\n'
      return 1
    fi
    case "${reply:-}" in
      y|Y|yes|YES) return 0 ;;
      ''|n|N|no|NO) return 1 ;;
      *) printf 'Please answer y or n.\n' ;;
    esac
  done
}

# --------------------------------------------------------------------------
# Interactive regression checklist
# --------------------------------------------------------------------------

check_case() {
  local id=$1 title=$2 answer
  printf '\n[%s] %s\n' "$id" "$title"
  cat
  while :; do
    printf 'Result: [p]ass [f]ail [s]kip [q]uit: '
    if ! IFS= read -r answer < /dev/tty; then
      printf '\nInput closed; stopping.\n'
      finish_interactive
      exit 1
    fi
    case "$answer" in
      p|P|pass|PASS)
        RESULT_PASS=$((RESULT_PASS + 1))
        return 0
        ;;
      f|F|fail|FAIL)
        RESULT_FAIL=$((RESULT_FAIL + 1))
        FAILED_IDS+=("$id")
        return 0
        ;;
      s|S|skip|SKIP)
        RESULT_SKIP=$((RESULT_SKIP + 1))
        SKIPPED_IDS+=("$id")
        return 0
        ;;
      q|Q|quit|QUIT)
        finish_interactive
        printf 'Stopped by the tester; the run is incomplete.\n'
        exit 1
        ;;
      *)
        printf 'Enter p, f, s or q.\n'
        ;;
    esac
  done
}

finish_interactive() {
  printf '\nInteractive summary: %d passed, %d failed, %d skipped\n' \
    "$RESULT_PASS" "$RESULT_FAIL" "$RESULT_SKIP"
  if ((${#FAILED_IDS[@]} > 0)); then
    printf 'Failed cases: %s\n' "${FAILED_IDS[*]}"
  fi
  if ((${#SKIPPED_IDS[@]} > 0)); then
    printf 'Skipped cases: %s\n' "${SKIPPED_IDS[*]}"
  fi
  printf 'A skipped case is not a passed case. Record case IDs and observations in the release notes.\n'
}

run_interactive() {
  require_tty
  section "Opt-in interactive regression"
  cat <<'EOF'

You are about to run the manual regression checklist. The script only reads
device state; you operate the device. Use a dedicated test device, a test
account and synthetic text only. Never use real messages, passwords, clipboard
contents, contacts or notifications. Do not collect logcat or UI dumps that
could contain live text. Details and expected results are in
docs/device-test.md.

Keep the device unlocked while you work. A result is one of pass, fail or skip;
skips are not passes. Quitting early leaves an incomplete run.
EOF
  if ! ask_yes_no "I understand and will use synthetic test data only."; then
    printf 'Aborted; no cases were run.\n'
    exit 1
  fi

  check_case SET-1 "Setup, release identity and model" <<'EOF'
Confirm this is a dedicated test device and that the installed HKM package
version matches the release-candidate artifact under test. Open HKM Settings:
the model must show as installed. Official Gboard must still be installed and
enabled (the automatic preflight checked packages, UIDs and IME registration).
Before changing any language, a fresh install must show Auto -> English. If you
are updating an earlier HKM build, check that the model and language pair
survived the update.
Pass = artifact identity, installed model and untouched Gboard confirmed.
EOF

  check_case UI-1 "Bar modes and controls" <<'EOF'
In a notes app, focus an empty field with HKM active in portrait. Check the
normal bar, the compact bar (enable it in Settings > Appearance > Compact
layout if the build offers it) and the layout with translation off. Expected:
the bar sits immediately above
Gboard's candidate strip; candidates stay visible and tappable; the switch,
language buttons, details, Translate received, Undo when present and the close
button all respond normally; nothing overlaps or clips. Close with X: the bar
must be dismissed only for that field and return in another field.
EOF

  check_case UI-2 "Appearance and readability" <<'EOF'
In Settings > Appearance > Theme switch between Follow system, Light and Dark,
then return to a text field and reopen the keyboard (and open a receive card or
language menu). Expected: bar, card, menus and settings use the selected
palette, stay readable and keep all controls tappable. No stale old-theme
surface or unreadable text remains. With Follow system selected, the palette
follows the device's day/night mode.
EOF

  check_case UI-3 "Insets and touchability" <<'EOF'
Open tests/device-fixture.html in Chrome and focus its normal text field. Also
test one adjustResize app and one edge-to-edge app if available. With the bar
visible, expected: the app's input, cursor and content lift above the bar; the
bar and candidate strip both accept touches; typing works; there is no blank
gap or dead touch band. Hide and reopen the keyboard and confirm the inset
returns to normal. Switch to an unsupported field and back: no leftover touch
region from the hidden bar.
EOF

  check_case UI-4 "Rotation, extract, floating, split and multi-window" <<'EOF'
Rotate between portrait and landscape with enough room, then into a landscape
layout with too little room. Enter fullscreen extract mode if the system offers
it. Try Gboard's floating and split keyboard layouts and an app in multi-window.
Expected: with enough room the bar stays above the keyboard; with too little
room or fullscreen extract it is absent rather than clipped; the keyboard and
editor remain usable. Floating and split are experimental: record position or
absence, but a crash, a stuck overlay or blocked input is a failure.
EOF

  check_case SEL-1 "Live translation and text selection" <<'EOF'
Type a synthetic phrase and wait for the live translation. Select part of the
text with the handles. Expected: live preview pauses or clears (a details hint
is fine) and no stale result remains; tapping the bar while the selection is
active must not overwrite the selection or apply an old translation. Clear the
selection and translation resumes for the current line. Switch fields while a
selection exists: no selected text leaks into the next field.
EOF

  check_case DET-1 "Details and manual translation" <<'EOF'
Open details from the details button and by long-pressing the preview. Expected:
the full current result is shown, with a reverse-translation comparison for
checking; nothing is truncated; there is no Send or share action. With no live
result, select synthetic text, or put the cursor at the end of a line longer
than 96 units, and open details. Opening reads the text for you but must not
translate it until you press Translate. Manual translation works up to 4096
UTF-16 units; longer text is refused with a message instead of being silently
truncated. Reverse translates the result for comparison only. Apply writes the
forward result into the editor and never presses Send. Closing the panel
restores the bar and does not auto-translate a long replacement into a loop.
Details is the only path that reads a selection or long text.
EOF

  check_case UND-1 "Staged replies and undo" <<'EOF'
At the end of a line, apply a translation. Type a further synthetic suffix and
wait: only the suffix should translate while the committed prefix still matches.
Apply that result too. Tap Undo: the newest commit reverts while text you typed
after the commit is preserved. Apply again and undo across multiple commits
(the last eight are kept in memory for this input session). Editing the
committed prefix, placing the cursor in the middle of the line, changing fields
or switching translation off must clear or invalidate the history instead of
writing over unknown text. Text typed while a translation is pending must never
be overwritten by a late result.
EOF

  check_case PRV-1 "Unsupported fields and URL setting" <<'EOF'
Using only synthetic data, test the fixture's password and number fields and a
Chrome Incognito URL/search field. Expected: no HKM bar and no translation there;
official Gboard still types. A normal Chrome URL/search field does show the bar.
If Settings offers a URL translation switch, turn it off: URL fields must then
get no bar while ordinary text still translates. Move directly from a supported
field to a password field: no stale bar, preview or receive card remains.
EOF

  check_case PRV-2 "Protected names and built-in tokens" <<'EOF'
In Settings, add synthetic protected names such as Zorblax and Qwintar, then
translate a synthetic sentence containing them, an @mention, a URL, an e-mail
address and `inline code`. Expected: every protected span appears unchanged in
the result while ordinary words are translated. The names are matched literally
(case-sensitive, not regular expressions), trimmed, deduplicated, and the spans
are not sent through the model. Remove the names and confirm cat- and
URL/mention protection still works. Report any mismatch instead of working
around it with personal data.
EOF

  check_case PRV-3 "Local-only operation and data minimisation" <<'EOF'
After the model is installed, enable airplane mode (or disable Wi-Fi and mobile
data) and translate synthetic text from the bar and from a receive card: both
must still work. Restore the network. Force-stop HKM and reopen a field: typed
text, previews, receive contents and undo history must not reappear; model and
user settings may persist. Check that HKM text does not appear in notification
or lock-screen previews. This verifies local operation and no history; it is not
a packet capture.
EOF

  check_case APP-1 "Application rules and translation-mode scope" <<'EOF'
In Settings, test the translation-mode retention choices (field, app and
global): the switch must reset for each new field in field mode, persist across
fields inside one app in app mode, and persist across apps in global mode. Add a
test app to the blocked list: no bar or card there, while another app still
translates. Remove it. If automatic enable is offered per app, confirm it starts
translation in that app (unless blocked). Give an app its own language pair,
change the pair from its bar, then check the global pair is unchanged; remove
the app profile and confirm the global pair is used again.
EOF

  check_case PWR-1 "Lock screen and screen off" <<'EOF'
With translation on and a receive card visible, lock the device and turn the
screen off. Expected: no bar, translation, card or typed text is visible on the
lock screen or notifications. Unlock, return to the field and confirm the
keyboard recovers and nothing crashes or updates in the background. Repeat with
HKM Settings open while the device locks.
EOF

  check_case PWR-2 "Restart, process death and keyboard switch" <<'EOF'
Rotate several times, switch official Gboard -> HKM and back, then force-stop
HKM (or reboot) with translation on and a receive card open. Open a field again.
Expected: the keyboard restarts without a crash; the model and language pair
persist; translation-mode persistence matches the chosen scope; draft text,
preview, receive card, clipboard state and undo history do not persist; there is
no ghost bar and no stuck touch region.
EOF

  check_case PWR-3 "Power-saving setting and battery saver" <<'EOF'
Turn on Settings power saving and reopen the field or start a fresh translation.
Compare with off: translation must still work, updates may be slower and the
documented lower-power path must be selected, with no crash; the setting
persists. Also test with the system battery saver enabled. Do not claim a thread
count from visual inspection; if reporting a performance change, measure warm
latency with the fixed protocol in docs/device-test.md.
EOF

  check_case RCV-1 "Receive card, pin, refresh, collapse and close" <<'EOF'
Copy synthetic message A in the fixture, open an empty reply field and tap
Translate received. Expected: the card shows translation first, then the
original, with source/target dropdowns. It stays open while you type and while
the bar translates a reply. Pin it, copy message B: the card must not change;
tap Refresh and it loads B. Collapse and expand only hide and show the reading
area without losing the message. Close with X, with Close received, and by
switching fields. The card must never write or clear the clipboard.
EOF

  check_case RCV-2 "Reply priority, reply pair and card languages" <<'EOF'
With the card open and a clipboard message present, trigger a received
translation and then immediately type a reply worth translating. Expected: the
reply is not starved; an interrupted receive run restarts or completes, and the
card is not left blank forever. Use the card's Reply action: it must set the
reply pair from the received pair (your language -> the other language) without
changing the received message; check the bar's Src/Tgt. If the received source
is Auto, Reply should ask you to choose a source language first instead of
guessing. Change each card dropdown with text present: re-translation is
immediate; tapping the same dropdown again closes it; the outgoing pair is not
changed until Reply is used.
EOF

  check_case RCV-3 "Clipboard opt-out, limits and lifetime" <<'EOF'
Turn off "Refresh the received card from the clipboard", copy message A, then
open the card. Expected: opening still reads the current clipboard once; while
the card stays open, copy message B and confirm it does not update by itself;
Refresh explicitly loads B. Test an empty clipboard, whitespace, a message
longer than 480 units and a copied non-text item: no crash, a clear hint or
refusal, and no silent truncation; a 480-unit synthetic message still works.
Close the card, copy something else: no background update or listener activity;
reopening reads the current clipboard as intended.
EOF

  check_case RCV-4 "Receive-card insets and layout" <<'EOF'
Open the card in the fixture in Chrome and in a chat app. Expected: the app's
input area lifts above the entire card, not only the bar; collapsing reduces the
inset and closing restores the bar height. Header dropdowns open below the
tapped button and stay reachable; long card content scrolls instead of covering
or trapping the editor. On rotation, or when there is too little space, the card
follows the layout, may refuse to open with a message, and never hides the
editor; no touch dead zone remains.
EOF

  check_case LNG-1 "Language menus, saved pairs and swap" <<'EOF'
From the bar's source and target menus: select a new language, save the pair,
select another pair and use Swap, then select the saved pair and unsave it.
Re-selecting the active language must close the menu without discarding the
draft. Open Settings and change source/target: the bar uses the new global pair
when you return; changes are saved immediately and survive reopening. When an
app has its own pair, changing it from the bar must not alter the global pair.
EOF

  check_case LNG-2 "Defaults, receive pairing, locale and Easy Japanese" <<'EOF'
On a fresh install the pair is Auto -> English. On a Japanese-locale device the
UI labels are Japanese; on other locales they are English. The receive card
starts from the inverse of the outgoing pair: the outgoing target becomes the
receive source, the outgoing source becomes the receive target, Auto resolves to
the device language, and if both ends would be equal the receive source falls
back to Auto. Check English -> Japanese and the Auto -> English default. Verify
Easy Japanese is selectable as a target and translates. Change device locale
and reconfirm labels and receive defaults; saved pairs must not be corrupted.
EOF

  finish_interactive
  if ((RESULT_FAIL > 0)); then
    exit 1
  fi
  exit 0
}

# --------------------------------------------------------------------------
# Opt-in capture and latency helpers
# --------------------------------------------------------------------------

# Write a privacy-safe manifest. No serial number and no screen content.
write_manifest_header() {
  local target=$1 purpose=$2
  local model manufacturer release sdk abi fingerprint wm_size wm_density font_scale locales
  manufacturer=$(device_prop ro.product.manufacturer)
  model=$(device_prop ro.product.model)
  release=$(device_prop ro.build.version.release)
  sdk=$(device_prop ro.build.version.sdk)
  abi=$(device_prop ro.product.cpu.abilist)
  fingerprint=$(device_prop ro.build.fingerprint)
  wm_size=$(run_adb shell wm size 2>/dev/null | tr -d '\r' | tr '\n' ' ' |
    sed 's/[[:space:]]*$//' || true)
  wm_density=$(run_adb shell wm density 2>/dev/null | tr -d '\r' | awk 'NR == 1' || true)
  font_scale=$(run_adb shell settings get system font_scale 2>/dev/null | tr -d '\r' || true)
  locales=$(system_locales)

  {
    printf '# HKM Keyboard device %s\n' "$purpose"
    printf 'captured_utc: %s\n' "$(date -u '+%Y-%m-%dT%H:%M:%SZ')"
    printf 'source: adb on a connected Android device\n'
    printf 'test_data: synthetic only\n'
    printf 'device: %s %s\n' "$(or_unknown "$manufacturer")" "$(or_unknown "$model")"
    printf 'android: %s (API %s)\n' "$(or_unknown "$release")" "$(or_unknown "$sdk")"
    printf 'fingerprint: %s\n' "$(or_unknown "$fingerprint")"
    printf 'abi: %s\n' "$(or_unknown "$abi")"
    printf 'display: %s density: %s\n' "$(or_unknown "$wm_size")" "$(or_unknown "$wm_density")"
    printf 'locale: %s font_scale: %s\n' "$(or_unknown "$locales")" "$(or_unknown "$font_scale")"
    printf 'hkm_version: %s\n' "$(or_unknown "$(package_version "$HKM_IME")")"
    printf 'gboard_version: %s\n' "$(or_unknown "$(package_version "$STOCK_IME")")"
    printf 'current_ime: %s\n' "$(or_unknown "$(current_ime)")"
  } > "$target"
}

confirm_synthetic_use() {
  cat <<'EOF'

Capture modes show whatever is on the device screen. Use only a dedicated test
device. Before continuing, clear notifications, accounts, clipboard, autofill
and recent-app previews of real content. Show only synthetic text from
docs/device-test.md. Screenshots or recordings are not proof that a test passed;
the regression run still has to be performed and recorded separately.
EOF
  if ! ask_yes_no "I confirm the device shows synthetic test data only."; then
    printf 'Aborted; nothing was captured.\n'
    exit 1
  fi
}

purpose_is_fresh_dir() {
  local dir=$1
  if [[ -e $dir ]]; then
    [[ -d $dir ]] || die_usage "'$dir' exists and is not a directory."
    if [[ -n $(find "$dir" -mindepth 1 -maxdepth 1 -print -quit) ]]; then
      die_usage "Refusing to mix captures: '$dir' is not empty. Choose a new directory."
    fi
  fi
}

png_ok() {
  local file=$1 magic
  [[ -s $file ]] || return 1
  magic=$(od -An -tx1 -N8 "$file" 2>/dev/null | tr -d ' \n' || true)
  [[ $magic == 89504e470d0a1a0a ]]
}

CAPTURE_FILES=()
CAPTURE_SKIPS=()
CAPTURE_COMPLETED=0

capture_step() {
  local file=$1 answer
  shift
  printf '\n[%s]\n' "$file"
  cat
  while :; do
    printf 'Press Enter to capture, s to skip, q to quit: '
    if ! IFS= read -r answer < /dev/tty; then
      printf '\nInput closed.\n'
      write_capture_manifest
      exit 1
    fi
    case "${answer:-}" in
      '')
        mkdir -p "$OUT_DIR"
        if ! run_adb exec-out screencap -p > "$OUT_DIR/$file"; then
          rm -f "$OUT_DIR/$file"
          write_capture_manifest
          die_error "screencap failed for $file."
        fi
        if ! png_ok "$OUT_DIR/$file"; then
          rm -f "$OUT_DIR/$file"
          write_capture_manifest
          die_error "screencap did not produce a valid PNG for $file."
        fi
        CAPTURE_FILES+=("$file")
        printf 'Saved %s\n' "$OUT_DIR/$file"
        return 0
        ;;
      s|S)
        CAPTURE_SKIPS+=("$file")
        return 0
        ;;
      q|Q)
        write_capture_manifest
        printf 'Stopped by the operator; the capture set is incomplete.\n'
        exit 1
        ;;
      *)
        printf 'Press Enter to capture, or s/q.\n'
        ;;
    esac
  done
}

write_capture_manifest() {
  local file="$OUT_DIR/manifest.txt"
  local status
  [[ -d $OUT_DIR ]] || return 0
  write_manifest_header "$file" "screenshots"
  if [[ $CAPTURE_COMPLETED == 1 && ${#CAPTURE_SKIPS[@]} -eq 0 ]]; then
    status=complete
  else
    status='incomplete (aborted, failed or skipped items listed below)'
  fi
  {
    printf 'capture_status: %s\n' "$status"
    printf 'capture_completed: %s\n' "$([[ $CAPTURE_COMPLETED == 1 ]] && printf yes || printf no)"
    printf 'processing: none (raw adb screencap output)\n'
    printf 'screenshots:\n'
    local item
    for item in "${CAPTURE_FILES[@]}"; do
      printf '  captured: %s\n' "$item"
    done
    for item in "${CAPTURE_SKIPS[@]}"; do
      printf '  skipped: %s\n' "$item"
    done
  } >> "$file"
}

run_capture() {
  require_tty
  purpose_is_fresh_dir "$OUT_DIR"
  section "Opt-in release screenshot capture"
  confirm_synthetic_use
  mkdir -p "$OUT_DIR"
  if [[ -n $(find "$OUT_DIR" -mindepth 1 -maxdepth 1 -print -quit) ]]; then
    die_usage "'$OUT_DIR' became non-empty; refusing to write."
  fi

  capture_step 01-settings.png <<'EOF'
Open HKM Settings (from the bar's gear, or the app). Show the model as installed
and the language controls. Do not expose accounts or notifications.
EOF

  capture_step 02-bar-idle.png <<'EOF'
In a notes app, show an empty synthetic field with the bar in its normal,
translation-off state above Gboard's candidate strip.
EOF

  capture_step 03-bar-translated.png <<'EOF'
Type a short synthetic phrase and wait for the live translation. Show both the
original and the translated result, with Gboard candidates still visible.
EOF

  capture_step 04-bar-compact.png <<'EOF'
Enable the compact bar in Settings if this build offers it, reopen the field and
show a synthetic translation. Skip this shot if the build has no compact mode.
EOF

  capture_step 05-bar-applied-undo.png <<'EOF'
Tap a synthetic translation to apply it at the end of the line and show the
applied text with the Undo control visible.
EOF

  capture_step 06-details.png <<'EOF'
Open the details panel for a synthetic phrase and show the full result and
reverse translation if offered. Do not include any saved personal text.
EOF

  capture_step 07-language-menu.png <<'EOF'
Open a bar language menu with a saved pair and the swap/save entries visible.
Leave the synthetic text in the field; do not include real language history.
EOF

  capture_step 08-receive-card.png <<'EOF'
Copy synthetic message A in the fixture, open an empty reply field and show the
receive card with its translation, original and actions. The card must not show
any real conversation or clipboard content.
EOF

  capture_step 09-password-no-bar.png <<'EOF'
Show the fixture's password field with the keyboard open and no HKM bar. The
account/field must be local synthetic test data, never a real login.
EOF

  capture_step 10-landscape.png <<'EOF'
Rotate to landscape in a layout with enough room above the keyboard and show the
bar above the candidate strip with synthetic text. Skip if this device has no
usable landscape layout; record that separately in the test notes.
EOF

  CAPTURE_COMPLETED=1
  write_capture_manifest
  printf '\nCapture written to %s\n' "$OUT_DIR"
  printf 'Review manifest.txt and the images for personal data before sharing.\n'
  if ((${#CAPTURE_SKIPS[@]} > 0)); then
    printf 'The capture set is incomplete because these shots were skipped: %s\n' \
      "${CAPTURE_SKIPS[*]}"
    exit 1
  fi
  exit 0
}

latency_cleanup_remote() {
  run_adb shell rm -f "$LATENCY_REMOTE" >/dev/null 2>&1 || true
}

run_latency() {
  local stamp base local_file remote manifest
  require_tty
  confirm_synthetic_use
  mkdir -p "$OUT_DIR" || die_error "Cannot create $OUT_DIR."
  stamp=$(date -u '+%Y%m%dT%H%M%SZ')
  base="latency-$stamp-$$"
  local_file="$OUT_DIR/$base.mp4"
  remote="/sdcard/$base.mp4"
  manifest="$OUT_DIR/$base.txt"

  section "Opt-in latency recording"
  cat <<EOF

Prepare the device BEFORE starting the recording:
  * fixed phrase, fixed language pair, screen awake, model already used once;
  * the field empty, with the keyboard and bar already showing;
  * a stopwatch or the timestamp overlay ready in the recording;
  * no personal notifications or content on screen.
After you confirm, screenrecord starts immediately for $RECORD_SECONDS seconds.
Perform exactly the run defined in docs/device-test.md: type the
fixed synthetic phrase, stop typing, then wait for the full translation.
The overlay timestamps are for frame-by-frame analysis later. This script does
not measure or report a number by itself.
EOF
  if ! ask_yes_no "Start a $RECORD_SECONDS-second screen recording now?"; then
    printf 'Aborted; nothing was recorded.\n'
    exit 1
  fi

  LATENCY_REMOTE=$remote
  trap latency_cleanup_remote EXIT
  printf 'Recording for %s seconds...\n' "$RECORD_SECONDS"
  if ! run_adb shell screenrecord --bugreport --time-limit "$RECORD_SECONDS" "$remote"; then
    die_error "screenrecord failed. The device may not support screenrecord --bugreport."
  fi
  if ! run_adb pull "$remote" "$local_file" >/dev/null 2>&1; then
    die_error "Could not pull the recording from the device."
  fi
  if [[ ! -s $local_file ]]; then
    die_error "The recording is empty: $local_file"
  fi
  latency_cleanup_remote
  trap - EXIT

  write_manifest_header "$manifest" "latency recording"
  {
    printf 'recording: %s\n' "$(basename "$local_file")"
    printf 'duration_seconds: %s\n' "$RECORD_SECONDS"
    printf 'screenrecord_flags: --bugreport\n'
    printf 'processing: none (raw adb screenrecord output)\n'
    printf 'analysis: not completed by this script; follow docs/device-test.md\n'
  } >> "$manifest"
  printf '\nSaved %s\n' "$local_file"
  printf 'Sidecar metadata: %s\n' "$manifest"
  printf 'The temporary device copy was removed. Review the video for personal data before sharing.\n'
  exit 0
}

# --------------------------------------------------------------------------

select_device
print_device_info

if [[ $MODE != preflight ]]; then
  require_tty
fi

if ! preflight; then
  exit 1
fi

case "$MODE" in
  preflight)
    cat <<'EOF'

Read-only check complete. Manual checks are opt-in and use synthetic data only:
  tests/device.sh --interactive         guided regression (terminal required)
  tests/device.sh --capture DIR         release screenshots
  tests/device.sh --latency DIR         timestamped latency recording
See docs/device-test.md for the regression matrix, latency protocol and
screenshot requirements.
EOF
    ;;
  interactive)
    run_interactive
    ;;
  capture)
    # The guard is checked again after the confirmation prompt.
    run_capture
    ;;
  latency)
    run_latency
    ;;
esac
