package jp.hkm.translator;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Scripted host replacement for the native {@link Engine}. The service creates
 * its own Engine, so each test installs the next response before sending a
 * request. A script can block to let the test cancel or preempt the request,
 * then return a deliberately partial result like a cancelled decode would.
 */
public final class Engine {
    /** One scripted engine call. */
    public interface Script {
        String translate(Call call) throws Exception;
    }

    /** Parameters and cancellation fence of one translate call. */
    public static final class Call {
        public final File model;
        public final String text;
        public final String source;
        public final String target;
        private final BooleanSupplier current;
        private final long startGeneration;

        Call(
            File model, String text, String source, String target,
            BooleanSupplier current, long startGeneration
        ) {
            this.model = model;
            this.text = text;
            this.source = source;
            this.target = target;
            this.current = current;
            this.startGeneration = startGeneration;
        }

        /** True once cancel() ran or the service invalidated this request. */
        public boolean stopped() {
            if (Engine.cancelGeneration != startGeneration) {
                return true;
            }
            if (current == null) {
                return false;
            }
            try {
                return !current.getAsBoolean();
            } catch (Throwable ignored) {
                return true;
            }
        }
    }

    private static final Object SCRIPT_LOCK = new Object();
    private static final Object WAKE = new Object();
    private static final List<Call> CALLS =
        Collections.synchronizedList(new ArrayList<>());
    private static final List<Boolean> POWER_SAVE_CALLS =
        Collections.synchronizedList(new ArrayList<>());
    private static volatile long cancelGeneration;
    private static volatile int cancelCount;
    private static final Deque<Script> SCRIPTS = new ArrayDeque<>();
    private static Script defaultScript = call -> defaultResult(call);

    /** Clears recorded calls and scripted responses between tests. */
    public static void reset() {
        synchronized (SCRIPT_LOCK) {
            SCRIPTS.clear();
            defaultScript = call -> defaultResult(call);
        }
        CALLS.clear();
        POWER_SAVE_CALLS.clear();
        cancelGeneration = 0L;
        cancelCount = 0;
    }

    /** Appends a script for the next translate call; calls use FIFO order. */
    public static void scriptNext(Script script) {
        synchronized (SCRIPT_LOCK) {
            SCRIPTS.addLast(script);
        }
    }

    /** Replaces the response used when no next script is installed. */
    public static void defaultScript(Script script) {
        synchronized (SCRIPT_LOCK) {
            defaultScript = script;
        }
    }

    /** Returns a snapshot of every translate call seen by this mock. */
    public static List<Call> calls() {
        synchronized (CALLS) {
            return new ArrayList<>(CALLS);
        }
    }

    /** Returns every setPowerSave value the service supplied. */
    public static List<Boolean> powerSaveCalls() {
        synchronized (POWER_SAVE_CALLS) {
            return new ArrayList<>(POWER_SAVE_CALLS);
        }
    }

    public static int cancelCount() {
        return cancelCount;
    }

    /**
     * Blocks a scripted decode until the service cancels or invalidates it.
     * The short wait slice also notices a fence that changed without notify.
     */
    public static void awaitStop(Call call, long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        synchronized (WAKE) {
            while (!call.stopped()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    throw new AssertionError("engine call was not stopped: " + call.text);
                }
                long slice = Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(20));
                WAKE.wait(slice / 1_000_000L, (int) (slice % 1_000_000L));
            }
        }
    }

    /** Matches the public Engine overload used by direct callers. */
    public synchronized String translate(
        File model, String text, String source, String target
    ) throws Exception {
        return translate(model, text, source, target, null);
    }

    /** View-only overload used by the service through ProtectedText. */
    public synchronized String translate(
        File model, String text, String source, String target,
        BooleanSupplier isCurrent
    ) throws Exception {
        Call call = new Call(
            model, text, source, target, isCurrent, cancelGeneration
        );
        CALLS.add(call);
        Script script;
        synchronized (SCRIPT_LOCK) {
            script = SCRIPTS.pollFirst();
            if (script == null) {
                script = defaultScript;
            }
        }
        if (script == null) {
            throw new IllegalStateException("no engine script installed");
        }
        return script.translate(call);
    }

    /** Records the requested thread policy; the default model has no threads. */
    public synchronized void setPowerSave(boolean enabled) {
        POWER_SAVE_CALLS.add(enabled);
    }

    /** Deliberately unsynchronized, matching the production cancellation API. */
    public void cancel() {
        cancelGeneration++;
        cancelCount++;
        synchronized (WAKE) {
            WAKE.notifyAll();
        }
    }

    public synchronized void close() {
    }

    private static String defaultResult(Call call) {
        return "  " + call.text + "|" + call.source + ">" + call.target + "  ";
    }
}
