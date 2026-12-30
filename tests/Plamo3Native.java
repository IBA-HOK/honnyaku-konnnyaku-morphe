package dev.plamo3nano;

/** JVM test double for the arm64 JNI library, compiled only by tests/run.sh. */
public final class Plamo3Native {
    public interface TokenCallback { boolean onToken(String piece); }
    public static int opens, decodes, openedThreads;
    public static Runnable onOpen, onToken;
    public static boolean truncated;

    public static long nativeOpen(String path, int context, int threads) {
        openedThreads = threads;
        opens++;
        onOpen.run();
        return opens;
    }

    public static void nativeClose(long handle) {}

    public static String nativeTranslate(long handle, String text, String source, String target,
                                         String form, int budget, TokenCallback callback) {
        decodes++;
        if (!callback.onToken(source + ":" + target + ":" + form + ":" + budget)) {
            onToken.run();
            callback.onToken("!");
        }
        return truncated ? "ERROR(TRUNCATED)" : "OK";
    }
}
