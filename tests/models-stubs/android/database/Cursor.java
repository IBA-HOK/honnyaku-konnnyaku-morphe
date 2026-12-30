package android.database;

public interface Cursor {
    boolean moveToFirst();

    int getInt(int columnIndex);

    long getLong(int columnIndex);

    int getColumnIndexOrThrow(String columnName);

    void close();
}
