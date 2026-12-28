package jp.hkm.translator;

/** Pure UI language decision: English by default, Japanese when device locale language is Japanese. */
public final class UiText {
    public static boolean isJa(String language) {
        return language != null && "ja".equalsIgnoreCase(language);
    }

    private UiText() {}
}
