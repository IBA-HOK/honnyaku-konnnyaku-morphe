package jp.hkm.bridge;

final class Source {
    static final int LIMIT = 96;

    // Reject truncated lines rather than offering to replace part of a word.
    static String line(CharSequence before) {
        if (before == null) return "";
        String s = before.toString();
        s = s.substring(1 + Math.max(s.lastIndexOf('\n'), s.lastIndexOf('\r')));
        if (s.length() > LIMIT || s.trim().isEmpty() || Character.isLowSurrogate(s.charAt(0))) return "";
        return s;
    }

    static String replace(String line, String result) {
        String text = line.trim();
        int start = line.indexOf(text);
        return line.substring(0, start) + result.trim() + line.substring(start + text.length());
    }

    // Allow text fields (including Chrome URL/search bars with TYPE_TEXT_VARIATION_URI and
    // app filter boxes), excluding passwords, non-text fields and privacy-flagged fields.
    static boolean isSupportedInputType(int inputType, int imeOptions) {
        if ((imeOptions & 0x1000000) != 0) return false; // IME_FLAG_NO_PERSONALIZED_LEARNING
        if ((inputType & 0x0f) != 1) return false; // TYPE_CLASS_TEXT (TYPE_MASK_CLASS = 0x0f)
        int variation = inputType & 0x00000ff0;
        return variation != 0x80 && variation != 0x90 && variation != 0xe0; // password variants
    }
}
