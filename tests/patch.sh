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
    <application android:label="@string/app_name">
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
}
public class LatinIME extends Base {}
JAVA
javac --release 8 -Xlint:-options -cp "$android" -d classes LatinIME.java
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
for method in ['show', 'hide']:
    assert any('invoke-static' in l and 'TranslateBar' in l and method in l for l in lines), method
assert 'jp.hkm.translator' in Path('manifest.txt').read_text()
print('Verified injected calls and companion package visibility')
PY
