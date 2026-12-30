"""Check the actual APK against stock before signing or installing it."""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from zipfile import ZIP_STORED, ZipFile
sys.dont_write_bytecode = True
from ime_hooks import check_hooks

stock, patched = sys.argv[1:]
bt = os.environ['ANDROID_HOME'] + '/build-tools/36.0.0/'


def manifest(apk):
    return subprocess.check_output([bt + 'aapt2', 'dump', 'xmltree', apk, '--file',
                                    'AndroidManifest.xml'], text=True)


def identities(xml):
    providers = re.findall(r':authorities\(\w+\)="([^"]+)"', xml)
    permissions = re.findall(r'E: permission .*?\n[^\n]*:name\(\w+\)="([^"]+)"', xml)
    return {a for p in providers for a in p.split(';')}, set(permissions)


original, standalone = manifest(stock), manifest(patched)
assert 'package="jp.hkm.gboard"' in standalone
version_codes = [int(v) for m in (original, standalone)
                 for v in re.findall(r':versionCode\(\w+\)=(\d+)', m)[:1]]
assert len(version_codes) == 2 and version_codes[1] > version_codes[0]
assert 'E: original-package ' not in standalone
assert 'coreApp=true' not in standalone
assert int(re.search(r':minSdkVersion\(\w+\)=(\d+)', standalone)[1]) >= 28
assert standalone.count('="HKM Keyboard"') >= 2
assert 'android.permission.BIND_INPUT_METHOD' in standalone
assert 'android.permission.BIND_JOB_SERVICE' in standalone
assert 'android.intent.action.DOWNLOAD_COMPLETE' in standalone
assert standalone.count('="android.intent.category.LAUNCHER"') == 1
assert '="jp.hkm.translator"' not in standalone  # no external companion query
assert re.search(r'"jp.hkm.translator.TranslationService"[^\n]*\n[^\n]*:exported\(\w+\)=false', standalone)
for old, new in zip(identities(original), identities(standalone)):
    assert old and len(old) == len(new) and old.isdisjoint(new), (old, new)
    assert all(i == 'jp.hkm.gboard' or i.startswith('jp.hkm.gboard.') for i in new)

with ZipFile(patched) as apk:
    lib = apk.getinfo('lib/arm64-v8a/libplamo3_nano.so')
    assert lib.compress_type == ZIP_STORED  # Gboard uses extractNativeLibs=false
    built = Path(__file__).resolve().parents[1] / 'companion/src/main/jniLibs/arm64-v8a/libplamo3_nano.so'
    assert hashlib.sha256(apk.read(lib)).digest() == hashlib.sha256(built.read_bytes()).digest(), (
        'Packaged ARM64 engine differs from the library built from pinned source')
    expected = {'jp/hkm/translator/' + name for name in (
        'MainActivity', 'TranslationService', 'TranslationLaneState', 'ProtectedText', 'HkmPrefs', 'HkmPalette',
        'ModelDownloadReceiver', 'ModelInstallJobService', 'Engine')}
    expected.add('dev/plamo3nano/Plamo3Native')
    expected.update('jp/hkm/bridge/' + name for name in (
        'TranslateBar', 'EditorDraft', 'BarView', 'DraftPanel', 'ReceiveCard'))
    for name in apk.namelist():
        if re.fullmatch(r'classes\d*\.dex', name):
            dex = apk.read(name)
            expected = {c for c in expected if ('L' + c + ';').encode() not in dex}
    assert not expected, expected
subprocess.run([bt + 'zipalign', '-c', '-P', '16', '4', patched], check=True)

# Verify lifecycle and onComputeInsets hooks actually landed in the patched DEX.
with tempfile.TemporaryDirectory() as tmp:
    with ZipFile(patched) as apk:
        names = [n for n in apk.namelist() if re.fullmatch(r'classes\d*\.dex', n)]
        apk.extractall(tmp, members=names)
    on_insets_calls = 0
    checked_ime = False
    for name in names:
        raw = open(os.path.join(tmp, name), 'rb').read()
        if b'Lmoa;' not in raw and b'Ljp/hkm/bridge/TranslateBar;' not in raw:
            continue
        lines = subprocess.check_output([bt + 'dexdump', '-d', os.path.join(tmp, name)],
                                        text=True, errors='replace').splitlines()
        if any("Class descriptor" in line and "'Lmoa;'" in line for line in lines):
            check_hooks(lines, 'Lmoa;')
            checked_ime = True
        in_insets = False
        for i, line in enumerate(lines):
            if "name          : 'onComputeInsets'" in line:
                in_insets = True
            elif in_insets and line.strip().startswith('#') and ' : (' in line:
                in_insets = False
            if in_insets and 'return-void' in line:
                context = '\n'.join(lines[max(0, i - 3):i])
                assert 'TranslateBar;.onInsets' in context, context
                invs = [l for l in context.splitlines() if 'invoke-static/range' in l and 'onInsets' in l]
                assert len(invs) == 1, context
                parts = invs[0].split()
                aa = int(parts[1][2:4], 16)
                assert parts[1][:2] == '77' and aa == 2, invs[0]
                on_insets_calls += 1
    assert checked_ime and on_insets_calls > 0
print(f'Verified standalone identity, runtime, JNI, and {on_insets_calls} insets exit hooks')
