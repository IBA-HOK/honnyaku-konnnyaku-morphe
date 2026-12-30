package jp.hkm.translator;

import android.content.Context;

/**
 * Legacy requests read this pair. Extended requests must use the explicit
 * pair and never touch these methods.
 */
public final class LanguageSettings {
    static int sourceReads;
    static int targetReads;

    private LanguageSettings() {
    }

    static void reset() {
        sourceReads = 0;
        targetReads = 0;
    }

    public static String source(Context context) {
        sourceReads++;
        return "ja";
    }

    public static String target(Context context) {
        targetReads++;
        return "en";
    }
}
