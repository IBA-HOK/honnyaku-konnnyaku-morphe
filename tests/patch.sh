#!/usr/bin/env bash
# Exercise Morphe against an artificial IME; no Gboard code or device required.
set -euo pipefail
cli=$(realpath "${1:?pass Morphe Desktop all.jar}")
mpp=$(realpath "${2:?pass compiled .mpp}")
bt=${ANDROID_HOME:?}/build-tools/${BUILD_TOOLS:-36.0.0}
android=$ANDROID_HOME/platforms/android-35/android.jar
work=$(mktemp -d)
cd "$work"
mkdir classes dex -p res/values
printf '%s\n' '<resources><string name="app_name">Synthetic IME</string></resources>' > res/values/strings.xml
cat > AndroidManifest.xml <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.google.android.inputmethod.latin" android:versionCode="1" android:versionName="1.0">
    <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="35"/>
    <permission android:name="com.google.android.inputmethod.latin.TEST" android:protectionLevel="signature"/>
    <uses-permission android:name="com.google.android.inputmethod.latin.TEST"/>
    <queries><provider android:authorities="example.external.provider"/></queries>
    <application android:label="@string/app_name">
        <provider android:name="example.Provider" android:exported="false" android:readPermission="com.google.android.inputmethod.latin.TEST" android:authorities="com.google.android.inputmethod.latin;com.google.android.inputmethod.latin.fileprovider"/>
        <service android:name="com.android.inputmethod.latin.LatinIME" android:exported="true" android:permission="android.permission.BIND_INPUT_METHOD">
            <intent-filter><action android:name="android.view.InputMethod"/></intent-filter>
        </service>
    </application>
</manifest>
XML
cat > LatinIME.java <<'JAVA'
package com.android.inputmethod.latin;
import android.inputmethodservice.InputMethodService;
import android.view.inputmethod.EditorInfo;
class Base extends InputMethodService {
    public void onStartInputView(EditorInfo info, boolean restarting) { super.onStartInputView(info, restarting); }
    public void onWindowShown() { super.onWindowShown(); }
    public void onWindowHidden() { super.onWindowHidden(); }
    public void onFinishInputView(boolean finishing) { super.onFinishInputView(finishing); }
    public void onFinishInput() { super.onFinishInput(); }
    public void onUpdateSelection(int a, int b, int c, int d, int e, int f) { super.onUpdateSelection(a, b, c, d, e, f); }
    public void onComputeInsets(android.inputmethodservice.InputMethodService.Insets outInsets) {
        super.onComputeInsets(outInsets);
        if (outInsets == null) return;
        outInsets.contentTopInsets = 100;
    }
}
public class LatinIME extends Base {}
JAVA
cat > LatinAppStub.java <<'JAVA'
public class LatinAppStub {
    public void checkSelf() {
        if (!java.util.Arrays.equals("a".getBytes(), "b".getBytes())) {
            throw new IllegalStateException("APK is signed by unrecognized certificates: test");
        }
    }
}
JAVA
javac --release 8 -Xlint:-options -cp "$android" -d classes LatinIME.java LatinAppStub.java
jar cf ime.jar -C classes .
"$bt/d8" --min-api 28 --lib "$android" --output dex ime.jar
"$bt/aapt2" compile --dir res -o resources.zip
"$bt/aapt2" link -I "$android" --manifest AndroidManifest.xml -o ime.apk resources.zip
jar uf ime.apk -C dex classes.dex
java -jar "$cli" patch -p "$mpp" --unsigned -o patched.apk ime.apk
unzip -q patched.apk 'classes*.dex'
"$bt/dexdump" -d classes*.dex > disassembly.txt
"$bt/aapt2" dump xmltree patched.apk --file AndroidManifest.xml > manifest.txt
python3 - <<'PY'
from pathlib import Path
lines = Path('disassembly.txt').read_text().splitlines()
for method in ['show', 'hide', 'onStartInput', 'onInsets']:
    assert any('invoke-static' in l and 'TranslateBar' in l and method in l for l in lines), method
import re
insets_invokes = [l for l in lines if 'TranslateBar;.onInsets' in l and 'invoke-static' in l]
assert insets_invokes
for l in insets_invokes:
    parts = l.split()
    assert parts[1][:2] == '77' and int(parts[1][2:4], 16) == 2, l
# The minimal input DEX has neither package literal. Seeing one here means the
# injected code still tries to contact the companion or trusts the stock IME.
for old_id in ['jp.hkm.translator', 'com.google.android.inputmethod.latin']:
    assert not any('const-string' in l and f'"{old_id}"' in l for l in lines), old_id
assert any('const-class' in l and 'Ljp/hkm/translator/TranslationService;' in l for l in lines)
# Regression guard: bridge classes never reparent into framework inputArea or shift keyboard topMargin.
bridge_code = []
in_bridge = False
for line in lines:
    if 'Class descriptor' in line:
        in_bridge = 'Ljp/hkm/bridge/' in line
    if in_bridge:
        bridge_code.append(line)
assert bridge_code and not any('inputArea' in l or 'topMargin' in l for l in bridge_code)
manifest = Path('manifest.txt').read_text()
assert 'package="jp.hkm.gboard"' in manifest
assert '"jp.hkm.gboard;jp.hkm.gboard.fileprovider"' in manifest
assert '"example.external.provider"' in manifest
assert sum('"jp.hkm.gboard.TEST"' in line for line in manifest.splitlines()) == 3
assert 'com.google.android.inputmethod.latin.TEST' not in manifest
assert 'jp.hkm.translator.MainActivity' in manifest
print('Verified injected calls, independent identity and private permissions')
PY
