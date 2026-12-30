package android.os;

/** Minimal uptime source; the host Handler runs work in insertion order. */
public final class SystemClock {
    private SystemClock() {
    }

    public static long uptimeMillis() {
        return System.nanoTime() / 1_000_000L;
    }
}
