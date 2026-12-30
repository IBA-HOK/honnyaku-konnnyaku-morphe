package android.os;

/** Minimal HandlerThread backed by the host Looper stub. */
public class HandlerThread {
    private final Looper looper = new Looper();

    public HandlerThread(String name) {
    }

    public HandlerThread(String name, int priority) {
    }

    public void start() {
        looper.start();
    }

    public Looper getLooper() {
        return looper;
    }

    public void quitSafely() {
        looper.quitSafely();
    }
}
