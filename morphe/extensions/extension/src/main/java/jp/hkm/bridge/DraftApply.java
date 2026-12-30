package jp.hkm.bridge;

/**
 * Pure (Android-free) decisions for safely applying panel text to an editor.
 *
 * <p>Both operations only succeed when the live text still equals the original
 * the user saw translated. The panel is responsible for checking that the
 * current connection and field are the same as when it opened and, for a
 * selection, that the selection offsets are unchanged. The helpers here apply
 * the same whitespace-preserving replacement rules as the bar's commit path.
 */
final class DraftApply {
    private DraftApply() {}

    /**
     * Replacement for a verified selection, or null when the selection no
     * longer matches or there is nothing to apply.
     */
    static String selectionReplacement(
        String liveSelection, String original, String translation
    ) {
        if (liveSelection == null || original == null || translation == null) return null;
        if (original.isEmpty() || translation.trim().isEmpty()) return null;
        if (!original.equals(liveSelection)) return null;
        return Source.replace(original, translation);
    }

    /**
     * True when the live selection still occupies exactly the offsets captured
     * when the panel opened. Checking only the selected text would let the same
     * words at another position be replaced; this keeps the apply pinned to the
     * original range.
     */
    static boolean sameSelectionOffsets(
        int openStart, int openEnd, int liveStart, int liveEnd
    ) {
        return openStart >= 0 && openEnd > openStart
            && liveStart == openStart && liveEnd == openEnd;
    }

    /**
     * Replacement for the verified text immediately before the cursor, or null
     * when the editor is not in an apply-ready state. {@code liveTail} must be
     * exactly {@code original}. The same helper serves a whole line and a
     * suffix of a committed line: only the verified tail is replaced, so a
     * committed prefix the panel was not shown is never touched.
     */
    static String lineReplacement(
        String liveTail, boolean atLineEnd, boolean hasSelection,
        String original, String translation
    ) {
        if (liveTail == null || original == null || translation == null) return null;
        if (original.isEmpty() || translation.trim().isEmpty()) return null;
        if (!atLineEnd || hasSelection) return null;
        if (!original.equals(liveTail)) return null;
        return Source.replace(original, translation);
    }
}
