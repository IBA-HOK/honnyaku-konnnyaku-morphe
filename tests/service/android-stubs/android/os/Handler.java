package android.os;

/**
 * Minimal Handler. Callback dispatch runs on the caller's thread (the host
 * Messenger stub invokes it directly); posted work runs on the looper's worker.
 */
public class Handler {
    public interface Callback {
        boolean handleMessage(Message message);
    }

    private final Looper looper;
    private final Callback callback;

    public Handler() {
        this(Looper.getMainLooper());
    }

    public Handler(Callback callback) {
        this(Looper.getMainLooper(), callback);
    }

    public Handler(Looper looper) {
        this(looper, null);
    }

    public Handler(Looper looper, Callback callback) {
        this.looper = looper;
        this.callback = callback;
    }

    public boolean post(Runnable runnable) {
        return looper.post(runnable, null);
    }

    public boolean postAtTime(Runnable runnable, Object token, long uptimeMillis) {
        return looper.post(runnable, token);
    }

    public void removeCallbacksAndMessages(Object token) {
        looper.removeCallbacksAndMessages(token);
    }

    public void dispatchMessage(Message message) {
        if (callback != null) {
            callback.handleMessage(message);
        }
    }
}
