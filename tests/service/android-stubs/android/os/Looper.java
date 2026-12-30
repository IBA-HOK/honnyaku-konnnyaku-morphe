package android.os;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Minimal Looper. The main looper is only used to receive Messenger calls
 * directly; a HandlerThread looper has one daemon worker that runs posted work
 * in insertion order and supports token-based removal like Android's Handler.
 */
public final class Looper {
    private static final Looper MAIN = new Looper(true);

    private final boolean main;
    private final Deque<Task> tasks = new ArrayDeque<>();
    private final Object lock = new Object();
    private Thread worker;
    private boolean quit;

    private Looper(boolean main) {
        this.main = main;
    }

    Looper() {
        this(false);
    }

    public static Looper getMainLooper() {
        return MAIN;
    }

    boolean isMain() {
        return main;
    }

    void start() {
        synchronized (lock) {
            if (worker != null) {
                return;
            }
            worker = new Thread(this::loop, "svc-harness-worker");
            worker.setDaemon(true);
            worker.start();
        }
    }

    boolean post(Runnable runnable, Object token) {
        if (main) {
            runnable.run();
            return true;
        }
        synchronized (lock) {
            if (quit) {
                return false;
            }
            tasks.addLast(new Task(runnable, token));
            lock.notifyAll();
            return true;
        }
    }

    void removeCallbacksAndMessages(Object token) {
        if (main) {
            return;
        }
        synchronized (lock) {
            if (token == null) {
                tasks.clear();
            } else {
                tasks.removeIf(task -> task.token == token);
            }
            lock.notifyAll();
        }
    }

    void quitSafely() {
        if (main) {
            return;
        }
        synchronized (lock) {
            quit = true;
            lock.notifyAll();
        }
    }

    private void loop() {
        while (true) {
            Task task;
            synchronized (lock) {
                while (!quit && tasks.isEmpty()) {
                    try {
                        lock.wait();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (quit && tasks.isEmpty()) {
                    return;
                }
                task = tasks.removeFirst();
            }
            try {
                task.runnable.run();
            } catch (Throwable failure) {
                // Keep the test process alive so its own assertions can report
                // the failure, but do not hide why a posted task failed.
                failure.printStackTrace();
            }
        }
    }

    private static final class Task {
        final Runnable runnable;
        final Object token;

        Task(Runnable runnable, Object token) {
            this.runnable = runnable;
            this.token = token;
        }
    }
}
