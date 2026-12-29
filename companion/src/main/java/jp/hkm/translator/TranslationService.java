package jp.hkm.translator;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import java.io.File;

/**
 * Translation runtime hosted inside the patched IME package. The translate bar
 * lives in the same APK and binds with an explicit in-process Intent; the
 * service is not exported.
 *
 * <p><b>Protocol.</b> The client sends {@link Messenger} messages to the binder
 * returned by {@link #onBind}. Only messages from this app's own UID are
 * accepted. A translation result replies with {@code what=1}; failures and
 * rejected payloads reply with {@code what=2} and a human-readable
 * {@code text} error. Both copy the request's {@code arg1} into the reply's
 * {@code arg1} and carry the translation or error in {@code text}.
 *
 * <ul>
 * <li>{@code what=1} without a {@code mode} extra keeps the legacy contract:
 * {@code text} must be 1..96 UTF-16 units, the language pair is read from
 * {@link LanguageSettings}, and invalid payloads are silently ignored.</li>
 * <li>{@code what=1} with a {@code mode} extra is the extended protocol:
 * {@code mode} must be {@code receive} or {@code reply}; {@code source} must be
 * {@code auto} or a concrete {@link Languages} code; {@code target} must be a
 * concrete {@link Languages} code. The language pair is used for that request
 * only and is neither read from nor written to preferences. {@code receive}
 * accepts at most 480 UTF-16 units and {@code reply} at most 96. Text is never
 * truncated: empty, over-limit, or malformed extended payloads receive an
 * error reply.</li>
 * <li>{@code what=3} cancels all queued and in-flight translations and sends no
 * reply. It does not require {@code replyTo} and ignores {@code arg1}. Callers
 * must still discard out-of-order replies with their own revision/id check;
 * a newer {@code what=1} already supersedes older work, so cancel is only
 * needed when abandoning work without issuing a replacement.</li>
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
    private static final String ERROR_INVALID_REQUEST = "翻訳リクエストが不正です";
    private static final String ERROR_INVALID_LANGUAGE = "言語の指定が不正です";
    private static final String ERROR_EMPTY_TEXT = "翻訳する文章がありません";
    private static final String ERROR_RECEIVE_TOO_LONG =
        "受信文が長すぎます（" + RECEIVE_LIMIT + " UTF-16単位以内）";
    private static final String ERROR_REPLY_TOO_LONG =
        "返信文が長すぎます（" + REPLY_LIMIT + " UTF-16単位以内）";
    private static final int THREAD_PRIORITY = android.os.Process.THREAD_PRIORITY_BACKGROUND;

    private final HandlerThread thread = new HandlerThread("microplamo", THREAD_PRIORITY);
    private Handler worker;
    private volatile int generation;
    private boolean closed;
    private final Engine engine = new Engine();
    private final Messenger inbox = new Messenger(new Handler(Looper.getMainLooper(), this::receive));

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
            cancelWork();
            return true;
        }
        if (m.what != MESSAGE_TRANSLATE || m.replyTo == null) {
            return true;
        }
        Messenger client = m.replyTo;
        int id = m.arg1;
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
            enqueue(client, id, text, null, null);
            return true;
        }

        String mode = stringExtra(extras, EXTRA_MODE);
        final int limit;
        final String overLimit;
        if (MODE_RECEIVE.equals(mode)) {
            limit = RECEIVE_LIMIT;
            overLimit = ERROR_RECEIVE_TOO_LONG;
        } else if (MODE_REPLY.equals(mode)) {
            limit = REPLY_LIMIT;
            overLimit = ERROR_REPLY_TOO_LONG;
        } else {
            reply(client, id, false, ERROR_INVALID_REQUEST);
            return true;
        }

        String source = stringExtra(extras, EXTRA_SOURCE);
        String target = stringExtra(extras, EXTRA_TARGET);
        if (!(Languages.AUTO.equals(source) || Languages.isLanguage(source))
                || !Languages.isTarget(target)) {
            reply(client, id, false, ERROR_INVALID_LANGUAGE);
            return true;
        }
        if (text.isEmpty()) {
            reply(client, id, false, ERROR_EMPTY_TEXT);
            return true;
        }
        if (text.length() > limit) {
            reply(client, id, false, overLimit);
            return true;
        }
        enqueue(client, id, text, source, target);
        return true;
    }

    /**
     * Schedules one translation. A null language pair means legacy mode and reads
     * the persisted preferences; extended requests pass the explicit pair.
     */
    private void enqueue(
        Messenger client, int id, String text, String explicitSource, String explicitTarget
    ) {
        int request = ++generation;
        worker.removeCallbacksAndMessages(null);
        engine.cancel();
        worker.post(() -> {
            try {
                if (generation != request) return;
                if (!Models.isUserUnlocked(this)) {
                    if (generation == request) {
                        reply(client, id, false, "端末のロックを解除してから翻訳してください");
                    }
                    return;
                }
                File model = Models.installed(this);
                if (!model.isFile()) {
                    if (generation == request) {
                        reply(client, id, false, "翻訳設定からモデルを取得してください");
                    }
                    return;
                }
                String sourceLang = explicitSource != null
                    ? explicitSource : LanguageSettings.source(this);
                String targetLang = explicitTarget != null
                    ? explicitTarget : LanguageSettings.target(this);
                if (generation != request) return;
                String result = engine.translate(model, text, sourceLang, targetLang).trim();
                if (generation != request) return; // cancelled native decodes can yield partial text
                reply(client, id, !result.isEmpty(), result.isEmpty() ? "訳がありません" : result);
            } catch (Throwable e) {
                if (generation == request) {
                    reply(client, id, false, "翻訳失敗 • モデルと空きメモリを確認してください");
                }
            }
        });
    }

    /** Cancels queued and in-flight work without sending a reply. */
    private void cancelWork() {
        generation++;
        worker.removeCallbacksAndMessages(null);
        engine.cancel();
    }

    /** Returns a string extra, or null when it is absent or not a String. */
    private static String stringExtra(Bundle extras, String key) {
        Object value = extras.get(key);
        return value instanceof String ? (String) value : null;
    }

    private static void reply(Messenger client, int id, boolean success, String text) {
        Message m = Message.obtain(null, success ? MESSAGE_OK : MESSAGE_ERROR, id, 0);
        m.getData().putString("text", text);
        try {
            client.send(m);
        } catch (RemoteException ignored) {
            // The keyboard was closed while the decode was running.
        }
    }

    @Override public void onDestroy() {
        closed = true;
        cancelWork();
        worker.post(engine::close);
        thread.quitSafely();
        super.onDestroy();
    }
}
