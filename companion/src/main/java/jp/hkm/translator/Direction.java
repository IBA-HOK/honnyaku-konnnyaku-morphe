package jp.hkm.translator;

public final class Direction {
    public static boolean toJapanese(String text) {
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            switch (Character.UnicodeScript.of(cp)) {
                case HAN: case HIRAGANA: case KATAKANA: return false;
                default: i += Character.charCount(cp);
            }
        }
        return true;
    }
}
