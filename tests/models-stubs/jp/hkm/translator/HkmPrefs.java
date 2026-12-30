package jp.hkm.translator;

import android.content.Context;

/**
 * Test stub for the subset of HkmPrefs that Models reads. The real class lives
 * in companion/src/main/java/jp/hkm/translator and is exercised by the extension
 * build; model tests only need the Wi-Fi-only default (off).
 */
public final class HkmPrefs {
    public static boolean wifiOnly(Context context) {
        return false;
    }

    private HkmPrefs() {}
}
