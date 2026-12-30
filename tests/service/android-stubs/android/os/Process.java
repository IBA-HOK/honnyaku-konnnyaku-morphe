package android.os;

/** Minimal Process identity/priority used by TranslationService. */
public final class Process {
    public static final int THREAD_PRIORITY_BACKGROUND = 10;

    private Process() {
    }

    public static int myUid() {
        return 1000;
    }
}
