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
}
