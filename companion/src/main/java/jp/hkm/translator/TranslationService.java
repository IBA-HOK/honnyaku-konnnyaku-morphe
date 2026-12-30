package jp.hkm.translator;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import java.io.File;
import java.util.function.BooleanSupplier;

/**
 * Translation runtime hosted inside the patched IME package. The translate bar
 * lives in the same APK and binds with an explicit in-process Intent; the
 * service is not exported.
 *
 * <p><b>Protocol.</b> The client sends {@link Messenger} messages to the binder
 * returned by {@link #onBind}. Only messages from this app's own UID are
 * accepted. A translation result replies with {@code what=1}; failures and
 * rejected payloads reply with {@code what=2} and a human-readable
 * {@code text} error. Every reply copies the request's {@code arg1} into its
 * {@code arg1} and echoes the request's {@code arg2} into its {@code arg2},
 * and carries the translation or error in {@code text}. Legacy callers send
 * {@code arg2=0} and receive {@code arg2=0}.
 *
 * <p>Translation work is split into two lanes. The draft lane handles legacy
 * {@code what=1} requests and {@code mode=reply}; the receive lane handles
 * {@code mode=receive}. Each lane has its own generation counter, so a newer
 * request in one lane supersedes only older work in that same lane. Drafts have
 * priority: submitting a draft cancels an in-progress receive decode and
 * reschedules the still-current receive request after the draft. A cancelled
 * decode may return partial text from the engine; that attempt is no longer
 * current and its result is discarded instead of being delivered. An open
 * receive card can therefore coexist with bar draft requests. All work runs on
 * one worker thread with one native {@link Engine}, so only one decode runs at
 * a time; work in the other lane waits its turn.
 *
 * <ul>
 * <li>{@code what=1} without a {@code mode} extra keeps the legacy contract:
 * {@code text} must be 1..96 UTF-16 units, the language pair is read from
 * {@link LanguageSettings}, and invalid payloads are silently ignored.</li>
 * <li>{@code what=1} with a {@code mode} extra is the extended protocol:
 * {@code mode} must be {@code receive} (receive lane) or {@code reply} (draft
 * lane); {@code source} must be {@code auto} or a concrete {@link Languages}
 * code; {@code target} must be a concrete {@link Languages} code. The language
 * pair is used for that request only and is neither read from nor written to
 * preferences. {@code receive} accepts at most 480 UTF-16 units and
 * {@code reply} at most 96. Text is never truncated: empty, over-limit, or
 * malformed extended payloads receive an error reply.</li>
 * <li>{@code what=3} cancels work and sends no reply. It does not require
 * {@code replyTo} and ignores {@code arg1}. With {@code mode=receive} it
 * cancels only the receive lane; with {@code mode=reply} or {@code mode=draft}
 * it cancels only the draft lane. With no {@code mode} extra, or any other
 * value, it cancels all queued and in-flight translations. Cancelling one lane
 * never cancels the other lane. Callers must still discard out-of-order replies
 * with their own revision/id check; a newer {@code what=1} already supersedes
 * older work in its lane, so cancel is only needed when abandoning work
 * without issuing a replacement.</li>
 * </ul>
 *
 * <p>The submitted text is neither logged nor persisted, and this service
 * performs no network I/O. The model and language preferences live in
 * credential-encrypted storage, so translation is refused until the user has
 * unlocked the device.
 */
public final class TranslationService extends Service {
    /** Maximum UTF-16 units accepted for an extended {@code receive} request. */
    public static final int RECEIVE_LIMIT = 480;
    /** Maximum UTF-16 units accepted for an extended {@code reply} or legacy request. */
    public static final int REPLY_LIMIT = 96;
    public static final int MESSAGE_TRANSLATE = 1;
    public static final int MESSAGE_OK = 1;
    private static final int MESSAGE_ERROR = 2;
    public static final int MESSAGE_CANCEL = 3;
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_SOURCE = "source";
    public static final String EXTRA_TARGET = "target";
    public static final String MODE_RECEIVE = "receive";
    public static final String MODE_REPLY = "reply";
    private static final String MODE_DRAFT = "draft";
    private static final String ERROR_INVALID_REQUEST = "翻訳リクエストが不正です";
    private static final String ERROR_INVALID_LANGUAGE = "言語の指定が不正です";
    private static final String ERROR_EMPTY_TEXT = "翻訳する文章がありません";
    private static final String ERROR_RECEIVE_TOO_LONG =
        "受信文が長すぎます（" + RECEIVE_LIMIT + " UTF-16単位以内）";
    private static final String ERROR_REPLY_TOO_LONG =
        "返信文が長すぎます（" + REPLY_LIMIT + " UTF-16単位以内）";
    private static final int THREAD_PRIORITY = android.os.Process.THREAD_PRIORITY_BACKGROUND;
    private static final int LANE_NONE = TranslationLaneState.LANE_NONE;
    private static final int LANE_DRAFT = TranslationLaneState.LANE_DRAFT;
    private static final int LANE_RECEIVE = TranslationLaneState.LANE_RECEIVE;

    /** Unchecked marker used to abandon a protected-segment walk at once. */
    private static final class TranslationCancelled extends RuntimeException {
        TranslationCancelled() {
            super("translation cancelled");
        }
    }

    /** Carries the engine's checked failure through the Function<String,String>. */
    private static final class TranslationFailed extends RuntimeException {
        TranslationFailed(Throwable cause) {
            super(cause);
        }
    }

    private final HandlerThread thread = new HandlerThread("microplamo", THREAD_PRIORITY);
    private Handler worker;
    private final TranslationLaneState lanes = new TranslationLaneState();
    private volatile boolean closed;
    private final Object draftToken = new Object();
    private final Object receiveToken = new Object();
    private final Engine engine = new Engine();
    private final Messenger inbox = new Messenger(new Handler(Looper.getMainLooper(), this::receive));

    /** Receive payload kept so a preempted receive request can be rescheduled. */
    private static final class ReceiveJob {
        final Messenger client;
        final int id;
        final int arg2;
        final String text;
        final String source;
        final String target;

        ReceiveJob(
            Messenger client, int id, int arg2, String text,
            String source, String target
        ) {
            this.client = client;
            this.id = id;
            this.arg2 = arg2;
            this.text = text;
            this.source = source;
            this.target = target;
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    @Override public IBinder onBind(Intent intent) { return inbox.getBinder(); }

    /**
     * {@link Messenger} stamps the sending UID from the Binder transaction into
     * {@link Message#sendingUid}. The bar is part of this APK, so requests from
     * any other UID are rejected even if a component were ever re-exported.
     * A UID check is sufficient here; there is no need to inspect the default
     * IME or query packages through the package manager.
     */
    private static boolean fromThisApp(Message message) {
        return message.sendingUid == android.os.Process.myUid();
    }

    private boolean receive(Message m) {
        if (closed || !fromThisApp(m)) {
            return true;
        }
        if (m.what == MESSAGE_CANCEL) {
            cancel(m);
            return true;
        }
        if (m.what != MESSAGE_TRANSLATE || m.replyTo == null) {
            return true;
        }
        Messenger client = m.replyTo;
        int id = m.arg1;
        int arg2 = m.arg2;
        Bundle extras = m.getData();
        String text = stringExtra(extras, "text");
        if (text == null) {
            text = "";
        }

        if (!extras.containsKey(EXTRA_MODE)) {
            // Legacy request: keep the original 96-unit limit and silent rejection.
            if (text.isEmpty() || text.length() > REPLY_LIMIT) {
                return true;
            }
            enqueue(client, id, arg2, text, null, null, LANE_DRAFT);
            return true;
        }

        String mode = stringExtra(extras, EXTRA_MODE);
        final int limit;
        final String overLimit;
        final int lane;
        if (MODE_RECEIVE.equals(mode)) {
            limit = RECEIVE_LIMIT;
            overLimit = ERROR_RECEIVE_TOO_LONG;
            lane = LANE_RECEIVE;
        } else if (MODE_REPLY.equals(mode)) {
            limit = REPLY_LIMIT;
            overLimit = ERROR_REPLY_TOO_LONG;
            lane = LANE_DRAFT;
        } else {
            reply(client, id, arg2, false, ERROR_INVALID_REQUEST);
            return true;
        }

        String source = stringExtra(extras, EXTRA_SOURCE);
        String target = stringExtra(extras, EXTRA_TARGET);
        if (!(Languages.AUTO.equals(source) || Languages.isLanguage(source))
                || !Languages.isTarget(target)) {
            reply(client, id, arg2, false, ERROR_INVALID_LANGUAGE);
            return true;
        }
        if (text.isEmpty()) {
            reply(client, id, arg2, false, ERROR_EMPTY_TEXT);
            return true;
        }
        if (text.length() > limit) {
            reply(client, id, arg2, false, overLimit);
            return true;
        }
        enqueue(client, id, arg2, text, source, target, lane);
        return true;
    }

    /**
     * Schedules one translation in {@code lane}. A null language pair means
     * legacy mode and reads the persisted preferences; extended requests pass
     * the explicit pair. A newer draft supersedes older draft work and preempts
     * a receive attempt, posting the still-current receive request after the
     * draft. A newer receive supersedes only older receive work.
     */
    private void enqueue(
        Messenger client, int id, int arg2, String text,
        String explicitSource, String explicitTarget, int lane
    ) {
        if (lane == LANE_RECEIVE) {
            TranslationLaneState.ReceiveTicket ticket = lanes.submitReceive(
                new ReceiveJob(client, id, arg2, text, explicitSource, explicitTarget));
            worker.removeCallbacksAndMessages(receiveToken);
            lanes.cancelIfRunning(LANE_RECEIVE, engine::cancel);
            postReceive(ticket);
            return;
        }

        TranslationLaneState.DraftSubmission draft = lanes.submitDraft();
        worker.removeCallbacksAndMessages(draftToken);
        lanes.cancelIfRunning(LANE_DRAFT, engine::cancel);
        TranslationLaneState.ReceiveTicket receive = draft.rescheduledReceive;
        if (receive != null) {
            worker.removeCallbacksAndMessages(receiveToken);
            lanes.cancelIfRunning(LANE_RECEIVE, engine::cancel);
        }
        // Post the draft before the rescheduled receive. Handler messages with the
        // same timestamp run in insertion order, so the draft always goes first.
        postDraft(client, id, arg2, text, explicitSource, explicitTarget, draft.request);
        if (receive != null) {
            postReceive(receive);
        }
    }

    private void postDraft(
        Messenger client, int id, int arg2, String text,
        String explicitSource, String explicitTarget, int request
    ) {
        worker.postAtTime(() -> runDraft(
            client, id, arg2, text, explicitSource, explicitTarget, request
        ), draftToken, SystemClock.uptimeMillis());
    }

    private void postReceive(TranslationLaneState.ReceiveTicket ticket) {
        worker.postAtTime(() -> runReceive(ticket), receiveToken, SystemClock.uptimeMillis());
    }

    private void runDraft(
        Messenger client, int id, int arg2, String text,
        String explicitSource, String explicitTarget, int request
    ) {
        try {
            if (!isDraftCurrent(request)) return;
            if (!Models.isUserUnlocked(this)) {
                if (isDraftCurrent(request)) {
                    reply(client, id, arg2, false, "端末のロックを解除してから翻訳してください");
                }
                return;
            }
            File model = Models.installed(this);
            if (!model.isFile()) {
                if (isDraftCurrent(request)) {
                    reply(client, id, arg2, false, "翻訳設定からモデルを取得してください");
                }
                return;
            }
            String sourceLang = explicitSource != null
                ? explicitSource : LanguageSettings.source(this);
            String targetLang = explicitTarget != null
                ? explicitTarget : LanguageSettings.target(this);
            if (!lanes.beginDraftAttempt(request)) return;
            try {
                String result = translateProtected(
                    model, text, sourceLang, targetLang,
                    () -> isDraftCurrent(request)
                ).trim();
                if (!isDraftCurrent(request)) return; // cancelled decodes can yield partial text
                reply(
                    client, id, arg2, !result.isEmpty(),
                    result.isEmpty() ? "訳がありません" : result
                );
            } finally {
                lanes.leaveLane(LANE_DRAFT);
            }
        } catch (Throwable e) {
            if (isDraftCurrent(request)) {
                reply(client, id, arg2, false, "翻訳失敗 • モデルと空きメモリを確認してください");
            }
        }
    }

    private void runReceive(TranslationLaneState.ReceiveTicket ticket) {
        ReceiveJob job = null;
        try {
            if (!isReceiveCurrent(ticket)) return;
            job = (ReceiveJob) ticket.job;
            if (!Models.isUserUnlocked(this)) {
                if (finishReceive(ticket)) {
                    reply(job.client, job.id, job.arg2, false,
                        "端末のロックを解除してから翻訳してください");
                }
                return;
            }
            File model = Models.installed(this);
            if (!model.isFile()) {
                if (finishReceive(ticket)) {
                    reply(job.client, job.id, job.arg2, false,
                        "翻訳設定からモデルを取得してください");
                }
                return;
            }
            String sourceLang = job.source != null
                ? job.source : LanguageSettings.source(this);
            String targetLang = job.target != null
                ? job.target : LanguageSettings.target(this);
            if (!lanes.beginReceiveAttempt(ticket)) return;
            try {
                String result = translateProtected(
                    model, job.text, sourceLang, targetLang,
                    () -> isReceiveCurrent(ticket)
                ).trim();
                if (!finishReceive(ticket)) return; // preempted decodes can yield partial text
                reply(
                    job.client, job.id, job.arg2, !result.isEmpty(),
                    result.isEmpty() ? "訳がありません" : result
                );
            } finally {
                lanes.leaveLane(LANE_RECEIVE);
            }
        } catch (Throwable e) {
            if (job != null && finishReceive(ticket)) {
                reply(job.client, job.id, job.arg2, false,
                    "翻訳失敗 • モデルと空きメモリを確認してください");
            }
        }
    }

    /**
     * Translates {@code text} while leaving protected names and URLs untouched.
     * The same language pair, model and cancellation fence are used for every
     * segment the protector asks for. A checked engine failure is carried out as
     * an unchecked failure because {@link java.util.function.Function} cannot
     * throw it; the caller still replies only while this request is current.
     * When the request stops being current the walk is abandoned immediately,
     * and a protector that swallowed that signal is detected before returning,
     * so a partial decode can never be delivered.
     */
    private String translateProtected(
        File model, String text, String sourceLang, String targetLang,
        BooleanSupplier isCurrent
    ) {
        // A change in thread count takes effect at the next inference.
        engine.setPowerSave(HkmPrefs.powerSave(this));
        String translated = ProtectedText.translate(
            text,
            HkmPrefs.protectedNames(this),
            segment -> {
                if (!isCurrent.getAsBoolean()) throw new TranslationCancelled();
                final String result;
                try {
                    result = engine.translate(
                        model, segment, sourceLang, targetLang, isCurrent
                    ).trim();
                } catch (Exception e) {
                    throw new TranslationFailed(e);
                }
                // A decode interrupted by a newer request can return partial
                // text; abandon the walk instead of reassembling any of it.
                if (!isCurrent.getAsBoolean()) throw new TranslationCancelled();
                return result;
            }
        );
        if (!isCurrent.getAsBoolean()) throw new TranslationCancelled();
        return translated == null ? "" : translated;
    }

    /** True while this request is still the newest one in its lane and open. */
    private boolean isDraftCurrent(int request) {
        return !closed && lanes.isDraftCurrent(request);
    }

    /** True while this receive request and attempt are still current and open. */
    private boolean isReceiveCurrent(TranslationLaneState.ReceiveTicket ticket) {
        return !closed && lanes.isReceiveCurrent(ticket);
    }

    /**
     * Atomically completes a receive request. A preempted or cancelled attempt
     * returns false so its partial decode is never delivered and the request
     * stays available for rescheduling.
     */
    private boolean finishReceive(TranslationLaneState.ReceiveTicket ticket) {
        return !closed && lanes.completeReceive(ticket);
    }

    /** Cancels work according to the request's {@code mode} extra. */
    private void cancel(Message message) {
        String mode = stringExtra(message.getData(), EXTRA_MODE);
        if (MODE_RECEIVE.equals(mode)) {
            cancelLane(LANE_RECEIVE);
        } else if (MODE_REPLY.equals(mode) || MODE_DRAFT.equals(mode)) {
            cancelLane(LANE_DRAFT);
        } else {
            cancelAll();
        }
    }

    /** Cancels queued and in-flight work in one lane without sending a reply. */
    private void cancelLane(int lane) {
        lanes.cancelLane(lane);
        if (lane == LANE_RECEIVE) {
            worker.removeCallbacksAndMessages(receiveToken);
        } else {
            worker.removeCallbacksAndMessages(draftToken);
        }
        lanes.cancelIfRunning(lane, engine::cancel);
    }

    /** Cancels all queued and in-flight work without sending a reply. */
    private void cancelAll() {
        lanes.cancelAll();
        worker.removeCallbacksAndMessages(null);
        engine.cancel();
    }

    /** Returns a string extra, or null when it is absent or not a String. */
    private static String stringExtra(Bundle extras, String key) {
        Object value = extras.get(key);
        return value instanceof String ? (String) value : null;
    }

    private static void reply(
        Messenger client, int id, int arg2, boolean success, String text
    ) {
        Message m = Message.obtain(null, success ? MESSAGE_OK : MESSAGE_ERROR, id, arg2);
        m.getData().putString("text", text);
        try {
            client.send(m);
        } catch (RemoteException ignored) {
            // The keyboard was closed while the decode was running.
        }
    }

    @Override public void onDestroy() {
        closed = true;
        cancelAll();
        worker.post(engine::close);
        thread.quitSafely();
        super.onDestroy();
    }
}
