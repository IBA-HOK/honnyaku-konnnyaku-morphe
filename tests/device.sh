#!/usr/bin/env bash
# Read-only coexistence check after installing and enabling both keyboards.
# Choose a device with ANDROID_SERIAL if more than one device is connected.
set -euo pipefail
adb get-state
packages=$(adb shell pm list packages -U | tr -d '\r')
methods=$(adb shell ime list -s | tr -d '\r')
uid() {
  awk -v name="package:$1" '$1 == name { print $2 }' <<< "$packages"
}
stock=com.google.android.inputmethod.latin
hkm=jp.hkm.gboard
for id in "$stock" "$hkm"; do
  [[ -n $(uid "$id") ]] || { echo "Not installed: $id" >&2; exit 1; }
  grep -Fq "$id/" <<< "$methods" || { echo "Not enabled: $id" >&2; exit 1; }
done
[[ $(uid "$stock") != "$(uid "$hkm")" ]] || { echo 'Unexpected shared UID' >&2; exit 1; }
echo 'Gboard and HKM Keyboard are installed with distinct UIDs and enabled as separate IMEs.'
