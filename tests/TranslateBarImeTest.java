package jp.hkm.bridge;

import android.inputmethodservice.InputMethodService;
import android.view.inputmethod.EditorInfo;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Host-side regression checks for the TranslateBar IME state machine helpers.
 *
 * The UI/service lifecycle itself needs an Android runtime, but the read-staleness and
 * same-editor restart decisions are pure Java and are exercised here directly.
 *
 * Run from the repository root after compiling the extension sources against android.jar:
 *   javac -cp "$ANDROID_HOME/platforms/android-35/android.jar" -d /tmp/hkm-tests \
 *       tests/TranslateBarImeTest.java $(find companion/src/main/java \
 *       morphe/extensions/extension/src/main/java -name '*.java')
 *   java -ea -cp "/tmp/hkm-tests:$ANDROID_HOME/platforms/android-35/android.jar" \
 *       jp.hkm.bridge.TranslateBarImeTest
 */
public class TranslateBarImeTest {
    public static void main(String[] args) throws Exception {
        checkReadStaleness();
        checkRestartPreservation();
        checkPublicHookContract();
        assert BarView.heightDp(false, false) == BarView.heightDp(false, true);
        assert BarView.heightDp(false, false) < BarView.heightDp(true, true);
        assert BarView.heightDp(true, true) < BarView.heightDp(true, false);
        assert BarView.previewHeightDp(true, false) == 48;
        assert BarView.previewHeightDp(true, true) == 24;
        for (boolean compact : new boolean[]{true, false}) {
            assert BarView.heightDp(true, compact) == 32 + BarView.previewHeightDp(true, compact);
            assert BarView.heightDp(false, compact) == 32;
        }
        assert BarView.widthScale(340) == 1f;
        assert BarView.widthScale(240) * 320 <= 241;
        assert TranslateBar.includeOverlay(150, 24) == 24;
        assert TranslateBar.includeOverlay(150, -1) == 150;
        assert TranslateBar.includeOverlay(150, 160) == 150;
        assert TranslateBar.sameReceiveField(7, "com.example.app", 7, "com.example.app", false);
        assert !TranslateBar.sameReceiveField(0, "com.example.app", 0, "com.example.app", false);
        assert TranslateBar.sameReceiveField(0, "com.example.app", 0, "com.example.app", true);
        assert !TranslateBar.sameReceiveField(7, "com.example.app", 8, "com.example.app", true);
        assert !TranslateBar.sameReceiveField(7, "com.example.app", 7, "other.app", true);
        System.out.println("TranslateBar IME regression tests passed");
    }

    private static void checkReadStaleness() {
        assert TranslateBar.readIsCurrent(7, 11, 7, 11);
        assert !TranslateBar.readIsCurrent(6, 11, 7, 11); // stop/restart/commit advanced epoch
        assert !TranslateBar.readIsCurrent(7, 10, 7, 11); // a newer draft revision superseded it
        assert !TranslateBar.readIsCurrent(6, 10, 7, 11); // both stale
    }

    private static void checkRestartPreservation() {
        assert TranslateBar.preserveOnRestart(true, true);
        assert !TranslateBar.preserveOnRestart(true, false); // no bar, or another IME
        assert !TranslateBar.preserveOnRestart(false, true); // a new field clears dismissal/card
        assert !TranslateBar.preserveOnRestart(false, false);
    }

    private static void checkPublicHookContract() throws Exception {
        Method hook = TranslateBar.class.getDeclaredMethod(
            "onStartInput", InputMethodService.class, EditorInfo.class, boolean.class);
        int modifiers = hook.getModifiers();
        assert Modifier.isPublic(modifiers) && Modifier.isStatic(modifiers);
        assert hook.getReturnType() == void.class;

        Field revision = TranslateBar.class.getDeclaredField("revision");
        assert Modifier.isVolatile(revision.getModifiers());
        assert revision.getType() == int.class;
        assert TranslateBar.class.getDeclaredField("readPending").getType() == AtomicBoolean.class;
        assert TranslateBar.class.getDeclaredField("readEpoch").getType() == AtomicInteger.class;
    }
}
