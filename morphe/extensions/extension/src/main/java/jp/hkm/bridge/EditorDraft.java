package jp.hkm.bridge;

import java.util.ArrayDeque;

/**
 * Remembers committed translation text for one live draft, without touching Android.
 *
 * <p>After a translation is applied, the field contains the committed line. Further
 * typing is kept as a suffix so only that suffix is translated and appended, and the
 * last commits can be undone without re-typing. A commit may only be undone while the
 * current line still starts with the exact committed text; any edit to the committed
 * prefix invalidates the history rather than risking a write over unknown text.
 *
 * <p>This object deliberately holds no static or persisted state. TranslateBar clears
 * it when translation mode stops, the field changes or the service disconnects.
 */
final class EditorDraft {
    /** Bound on the committed prefix kept in memory and read back for verification. */
    static final int MAX_ANCHOR = 4096;
    /** Bound on undo levels; older commits remain part of the anchor but cannot be undone. */
    static final int MAX_UNDO = 8;

    private static final class Step {
        final String before;
        final int prefixLength;

        Step(String before, int prefixLength) {
            this.before = before;
            this.prefixLength = prefixLength;
        }
    }

    private String anchor;
    private final ArrayDeque<Step> history = new ArrayDeque<>();

    /** Committed text at the start of the current line, or null when nothing is tracked. */
    String anchor() {
        return anchor;
    }

    boolean hasAnchor() {
        return anchor != null && !anchor.isEmpty();
    }

    boolean canUndo() {
        return !history.isEmpty();
    }

    int undoDepth() {
        return history.size();
    }

    /**
     * Returns the text after the committed anchor, or null when the line no longer
     * starts with it.
     */
    String suffix(String line) {
        if (line == null || anchor == null || !line.startsWith(anchor)) return null;
        return line.substring(anchor.length());
    }

    /** Records a commit that replaced the whole current line. */
    void commitWhole(String before, String after) {
        clear();
        if (before == null || before.isEmpty() || after == null || after.isEmpty()) return;
        if (after.length() > MAX_ANCHOR) return;
        push(new Step(before, 0));
        anchor = after;
    }

    /**
     * Records a commit that replaced only the suffix after the existing anchor.
     * The before text is the uncommitted suffix, not the whole line.
     */
    void commitSuffix(String beforeSuffix, String afterSuffix) {
        if (anchor == null || beforeSuffix == null || beforeSuffix.isEmpty()
                || afterSuffix == null || afterSuffix.isEmpty()) {
            clear();
            return;
        }
        if (anchor.length() + afterSuffix.length() > MAX_ANCHOR) {
            clear();
            return;
        }
        push(new Step(beforeSuffix, anchor.length()));
        anchor = anchor + afterSuffix;
    }

    /**
     * Returns the line after undoing the newest commit while keeping any text typed
     * after the anchor, or null when the line no longer matches the committed anchor
     * (or there is nothing to undo). The history is changed only by {@link #completeUndo()}.
     */
    String undoLine(String line) {
        if (line == null || anchor == null || history.isEmpty() || !line.startsWith(anchor)) return null;
        Step step = history.peek();
        String tail = line.substring(anchor.length());
        return anchor.substring(0, step.prefixLength) + step.before + tail;
    }

    /** Pops the newest commit after {@link #undoLine(String)} has been written safely. */
    boolean completeUndo() {
        if (anchor == null || history.isEmpty()) return false;
        Step step = history.pop();
        String prefix = anchor.substring(0, step.prefixLength);
        anchor = prefix.isEmpty() ? null : prefix;
        return true;
    }

    void clear() {
        anchor = null;
        history.clear();
    }

    private void push(Step step) {
        history.push(step);
        while (history.size() > MAX_UNDO) history.removeLast();
    }
}
