package jp.hkm.translator;

import android.content.Context;

/** Only the two preference reads made by TranslationService. */
public final class HkmPrefs {
    static boolean powerSave;
    static String protectedNames = "";

    private HkmPrefs() {
    }

    static void reset() {
        powerSave = false;
        protectedNames = "";
    }

    public static boolean powerSave(Context context) {
        return powerSave;
    }

    public static String protectedNames(Context context) {
        return protectedNames;
    }
}
