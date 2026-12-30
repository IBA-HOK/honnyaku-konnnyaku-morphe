package android.content;

import java.io.File;

public abstract class Context {
    public static final String DOWNLOAD_SERVICE = "download";
    public static final int MODE_PRIVATE = 0;

    public abstract Context getApplicationContext();

    public abstract SharedPreferences getSharedPreferences(String name, int mode);

    public abstract File getFilesDir();

    public abstract File getExternalFilesDir(String type);

    public abstract Object getSystemService(String name);

    public abstract <T> T getSystemService(Class<T> serviceClass);
}
