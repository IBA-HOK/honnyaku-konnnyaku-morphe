# R8 rules shared by all extensions (applied in settings.gradle.kts).

-dontobfuscate
-dontoptimize
-keepattributes *

# Entry points called from smali injected into Gboard. R8 cannot see those callers, so keep
# both methods public and unminified even if other rules are modified.
-keep class jp.hkm.bridge.TranslateBar {
    public static void show(android.inputmethodservice.InputMethodService);
    public static void hide(android.inputmethodservice.InputMethodService);
    public static void onFinishInput(android.inputmethodservice.InputMethodService);
    public static void onStartInput(android.inputmethodservice.InputMethodService, android.view.inputmethod.EditorInfo, boolean);
    public static void onInsets(android.inputmethodservice.InputMethodService, android.inputmethodservice.InputMethodService$Insets);
}

# Extension classes are only called by bytecode that patches add, so R8 sees no uses of them.
# Keep everything except the Kotlin standard library, which R8 then trims to what extension code
# uses. Listing only your extension packages here would also shrink other libraries, but a package
# missing from that list is removed without any build error.
-keep class !kotlin.**,!kotlinx.**,** {
    *;
}
