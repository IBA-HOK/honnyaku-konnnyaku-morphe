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
 * <p>Only the app's own UID is accepted. Requests are limited to the 96 UTF-16
 * unit line previewed by the bar. The submitted text is neither logged nor
 * persisted, and this service performs no network I/O. The model and language
 * preferences live in credential-encrypted storage, so translation is refused
 * until the user has unlocked the device.
 */
public final class TranslationService extends Service {
    private static final int MESSAGE_TRANSLATE = 1;
    private static final int MESSAGE_OK = 1;
    private static final int MESSAGE_ERROR = 2;
    private static final int MAX_CHARS = 96;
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
        if (closed || m.what != MESSAGE_TRANSLATE || m.replyTo == null || !fromThisApp(m)) {
            return true;
        }
        Messenger client = m.replyTo;
        int id = m.arg1;
        String text = m.getData().getString("text", "");
        if (text == null || text.isEmpty() || text.length() > MAX_CHARS) {
            return true;
        }
        int request = ++generation;
        worker.removeCallbacksAndMessages(null);
        engine.cancel();
        worker.post(() -> {
            try {
                if (!Models.isUserUnlocked(this)) {
                    reply(client, id, false, "端末のロックを解除してから翻訳してください");
                    return;
                }
                File model = Models.installed(this);
                if (!model.isFile()) {
                    reply(client, id, false, "翻訳設定からモデルを取得してください");
                    return;
                }
                String sourceLang = LanguageSettings.source(this);
                String targetLang = LanguageSettings.target(this);
                if (generation != request) return;
                String result = engine.translate(model, text, sourceLang, targetLang).trim();
                if (generation != request) return; // cancelled native decodes can yield partial text
                reply(client, id, !result.isEmpty(), result.isEmpty() ? "訳がありません" : result);
            } catch (Exception | LinkageError e) {
                reply(client, id, false, "翻訳失敗 • モデルと空きメモリを確認してください");
            }
        });
        return true;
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
        generation++;
        worker.removeCallbacksAndMessages(null);
        engine.cancel();
        worker.post(engine::close);
        thread.quitSafely();
        super.onDestroy();
    }
}
