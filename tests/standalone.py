"""Check the actual APK against stock before signing or installing it."""
import hashlib
import os
import re
import subprocess
import sys
from zipfile import ZIP_STORED, ZipFile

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
    assert hashlib.sha256(apk.read(lib)).hexdigest() == 'c37339b6e445891d0655608e6800aadbed24abc8e5cecdabc313447e1503af46'
    expected = {'jp/hkm/translator/' + name for name in (
        'MainActivity', 'TranslationService', 'ModelDownloadReceiver', 'ModelInstallJobService', 'Engine')}
    expected.update(['dev/plamo3nano/Plamo3Native', 'jp/hkm/bridge/TranslateBar'])
    for name in apk.namelist():
        if re.fullmatch(r'classes\d*\.dex', name):
            dex = apk.read(name)
            expected = {c for c in expected if ('L' + c + ';').encode() not in dex}
    assert not expected, expected
subprocess.run([bt + 'zipalign', '-c', '-P', '16', '4', patched], check=True)
print('Verified isolated providers and permissions, launcher, IME, translation runtime and JNI library')
