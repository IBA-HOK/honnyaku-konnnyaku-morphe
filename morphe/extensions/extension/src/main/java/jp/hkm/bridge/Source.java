package jp.hkm.bridge;

final class Source {
    static final int LIMIT = 96;

    // Reject truncated lines rather than offering to replace part of a word.
    static String line(CharSequence before) {
        String s = lineWithin(before, LIMIT);
        return s == null ? "" : s;
    }

    /**
     * Returns the complete current line before the cursor when it fits within
     * {@code limit} UTF-16 units, or null when the read was truncated, too long,
     * blank or cut through a surrogate pair. Callers must request at most
     * {@code limit + 1} UTF-16 units; the extra unit distinguishes a complete line
     * of exactly {@code limit} units from one that continues beyond the read.
     */
    static String lineWithin(CharSequence before, int limit) {
        if (before == null || limit < 0) return null;
        String s = before.toString();
        int boundary = Math.max(s.lastIndexOf('\n'), s.lastIndexOf('\r'));
        boolean complete = boundary >= 0 || s.length() <= limit;
        s = s.substring(boundary + 1);
        if (!complete || s.length() > limit || s.trim().isEmpty()) return null;
        if (Character.isLowSurrogate(s.charAt(0))) return null;
        return s;
    }

    // Empty means the line was cleared. Null pauses a draft without forgetting
    // its undo history when a long suffix or an incomplete read hides the prefix.
    static String draftLine(CharSequence before, String anchor) {
        if (before == null) return null;
        String text = before.toString();
        String line = text.substring(1 + Math.max(text.lastIndexOf('\n'), text.lastIndexOf('\r')));
        int prefix = anchor != null && line.startsWith(anchor) ? anchor.length() : 0;
        if (line.length() > LIMIT + prefix) return null;
        if (line.trim().isEmpty()) return "";
        return Character.isLowSurrogate(line.charAt(0)) ? null : line;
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
