package android.app;

import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

/** Minimal Service lifecycle for the host-side TranslationService tests. */
public class Service extends Context {
    public void onCreate() {
    }

    public IBinder onBind(Intent intent) {
        return null;
    }

    public void onDestroy() {
    }
}
