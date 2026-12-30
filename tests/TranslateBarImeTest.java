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
        checkPinnedReceive();
        checkPinSessionBoundary();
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
        assert !TranslateBar.sameReceiveField(-1, "chat", -1, "chat", false);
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

    private static void checkPinnedReceive() {
        Object ime = new Object(), editor = new Object();
        TranslateBar.PinnedReceive pin = new TranslateBar.PinnedReceive(ime, editor, 7,
            "chat", "Hello", "en", "ja", "こんにちは");
        assert pin.matches(ime, new Object(), 7, "chat");
        assert !pin.matches(ime, editor, 8, "chat");
        assert !pin.matches(ime, editor, 7, "other");
        assert !pin.matches(new Object(), editor, 7, "chat");
        assert pin.translation.equals("こんにちは") && pin.text.equals("Hello");
        TranslateBar.PinnedReceive anonymous = new TranslateBar.PinnedReceive(ime, editor, 0,
            "chat", "Hello", "en", "ja", null);
        assert anonymous.matches(ime, editor, 0, "chat");
        assert !anonymous.matches(ime, new Object(), 0, "chat");
        anonymous.connection.clear();
        assert !anonymous.matches(ime, null, 0, "chat");
    }

    private static void checkPinSessionBoundary() throws Exception {
        Field pending = TranslateBar.class.getDeclaredField("pendingPin");
        pending.setAccessible(true);
        Field autoOpen = TranslateBar.class.getDeclaredField("autoOpenReceive");
        autoOpen.setAccessible(true);
        assert !autoOpen.getBoolean(null);
        TranslateBar.setReceivePinned(true);
        assert autoOpen.getBoolean(null) && pending.get(null) == null; // empty card
        TranslateBar.PinnedReceive saved = new TranslateBar.PinnedReceive(new Object(), new Object(), 7,
            "chat", "Hello", "en", "ja", "こんにちは");
        pending.set(null, saved);
        TranslateBar.hide(null);
        assert autoOpen.getBoolean(null) && pending.get(null) == saved;
        TranslateBar.onFinishInput(null);
        assert autoOpen.getBoolean(null) && pending.get(null) == null; // new session, fresh card
        pending.set(null, saved);
        TranslateBar.setReceivePinned(false);
        assert !autoOpen.getBoolean(null) && pending.get(null) == null;
        TranslateBar.onFinishInput(null);
        assert !autoOpen.getBoolean(null);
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
        Method finish = TranslateBar.class.getDeclaredMethod("onFinishInput", InputMethodService.class);
        int finishModifiers = finish.getModifiers();
        assert Modifier.isPublic(finishModifiers) && Modifier.isStatic(finishModifiers);
        assert finish.getReturnType() == void.class;
    }
}
