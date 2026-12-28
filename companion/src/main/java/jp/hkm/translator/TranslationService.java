package jp.hkm.translator;

import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.*;
import android.provider.Settings;
import java.io.File;

/** One active decode and at most one queued request, even while typing rapidly. */
public final class TranslationService extends Service {
    private static final String GBOARD = "com.google.android.inputmethod.latin";
    private final HandlerThread thread = new HandlerThread("microplamo", android.os.Process.THREAD_PRIORITY_BACKGROUND);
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

    private boolean authorized(int uid) {
        String ime = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        ComponentName current = ime == null ? null : ComponentName.unflattenFromString(ime);
        if (current == null || !GBOARD.equals(current.getPackageName())) return false;
        try { return getPackageManager().getPackageUid(GBOARD, 0) == uid; }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }

    private boolean receive(Message m) {
        if (closed || m.what != 1 || m.replyTo == null || !authorized(m.sendingUid)) return true;
        Messenger client = m.replyTo;
        int id = m.arg1;
        String text = m.getData().getString("text", "");
        if (text == null || text.isEmpty() || text.length() > 96) return true;
        int request = ++generation;
        worker.removeCallbacksAndMessages(null);
        engine.cancel();
        worker.post(() -> {
            File model = Models.installed(this);
            if (!model.isFile()) {
                reply(client, id, false, "翻訳アプリでモデルを取得してください");
                return;
            }
            try {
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
        Message m = Message.obtain(null, success ? 1 : 2, id, 0);
        m.getData().putString("text", text);
        try { client.send(m); } catch (RemoteException ignored) { /* IME already closed */ }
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
