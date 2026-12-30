# Honnyaku Konnyaku Morphe patches

This patch creates a standalone **HKM Keyboard** APK with embedded translation.

## What the patch does

There is one patch, **Translate bar**, in the `jp.hkm.patches.gboard` package.

1. **Lifecycle hooks.**
   Gboard's input method is obfuscated, so the patch does not use a fixed class name.
   It walks the superclass chain of every concrete class until it reaches
   `android.inputmethodservice.InputMethodService`, then injects at the start of the nearest
   declaring method:
   - `onStartInputView(EditorInfo, boolean)` (falling back to `onWindowShown()`) calls
     `jp.hkm.bridge.TranslateBar.show(InputMethodService)`.
   - `onWindowHidden()` and `onFinishInputView(boolean)` call
     `jp.hkm.bridge.TranslateBar.hide(InputMethodService)`.
   - `onFinishInput()` calls `jp.hkm.bridge.TranslateBar.onFinishInput(InputMethodService)`
     to discard a saved receive card when the input session ends.

   The patch fails with an explicit error if no concrete `InputMethodService` subclass or no
   usable show/hide lifecycle method is found.

2. **Separate app identity.** The input is `com.google.android.inputmethod.latin`.
   The output is `jp.hkm.gboard`, with its own provider authorities, custom permissions,
   launcher and IME label. The original component class names are preserved. The launcher
   opens model and language settings; the translation service is not exported.

3. **Extension.**
   `extendWith("extensions/extension.mpe")` merges the compiled extension into the patched APK.
   The `companion/` directory provides Java sources for this extension, not a second APK.
   Gradle verifies and bundles the ARM64 engine in the MPP. The patch adds it to the
   target APK's `lib/arm64-v8a/` directory. The extension entry points are:

   ```text
   extensions/extension/src/main/java/jp/hkm/bridge/TranslateBar.java
   ```

   `TranslateBar.show(InputMethodService)` and `TranslateBar.hide(InputMethodService)` are kept
   from R8 shrinking/renaming by `extensions/proguard-rules.pro`.

## Build

Requirements:

- JDK 21 (the wrapper uses Gradle 9.9.4 and the Morphe Gradle plugin uses AGP 9.5.3).
- Android SDK with platform `android-35` and build-tools `36.0.0`. The extension module pins
  `compileSdk = 35` and `buildToolsVersion = "36.0.0"` because AGP 9.5.3 requires build-tools
  36.0.0 or newer.
- Network access on the first build for Gradle, Maven and microPLaMo; Bash, curl, unzip, sha256sum.

```bash
export JAVA_HOME=/path/to/jdk-21
export ANDROID_HOME=/path/to/android-sdk
export GRADLE_USER_HOME=/path/to/gradle-home

cd morphe
./gradlew buildAndroid
```

`buildAndroid` builds the extension DEX, compiles the Kotlin patches, bundles the extension
into the patches file, and runs the Android API check. The output is:

```text
patches/build/libs/patches-1.0.0.mpp
```

Other useful tasks:

- `./gradlew :extensions:extension:syncExtension` — build only the extension DEX at
  `extensions/extension/build/morphe/extensions/extension.mpe`.
- `./gradlew checkAndroidApi` — run the Android API level check for the patches module.

To keep Gradle from downloading missing SDK components, add
`-Pandroid.builder.sdkDownload=false`.

## Applying

Load `patches/build/libs/patches-1.0.0.mpp` in Morphe Desktop or Morphe Manager, select the
ARM64 Gboard APK (`com.google.android.inputmethod.latin`), and enable **Translate bar**.
Install only the resulting HKM Keyboard APK. See the [root README](../README.md).

## Limits and notes

- The Gboard target is declared as `version = null, isExperimental = true`. The IME class is
  found structurally rather than by obfuscated name, but no specific Gboard version has been
  verified on a device with this patch yet.
- The hooks are inserted at method entry, not at method exit. If a future Gboard version
  creates or replaces its input view after `onStartInputView` returns, `show` may run too early.
- Translation is available after unlocking the device and installing the model.
- The Morphe Gradle plugin 2.3.1 depends on AGP 9.5.3, which requires Android SDK
  build-tools **36.0.0 or newer** even though the extension compiles against platform 35.
  With only build-tools 35.0.0 installed, the build fails before compilation.

## License and notices

This project is licensed under the GNU General Public License v3.0; see [LICENSE](LICENSE).
The Morphe project notices and name restrictions are in [NOTICE](NOTICE).
