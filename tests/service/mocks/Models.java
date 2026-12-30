package jp.hkm.translator;

import android.content.Context;

import java.io.File;
import java.io.IOException;

/** The service only needs an unlocked device and an existing model file. */
public final class Models {
    private Models() {
    }

    public static boolean isUserUnlocked(Context context) {
        return true;
    }

    public static File installed(Context context) {
        try {
            File model = File.createTempFile("hkm-service-model", ".p3q");
            model.deleteOnExit();
            return model;
        } catch (IOException e) {
            throw new IllegalStateException("cannot create the fake model", e);
        }
    }
}
