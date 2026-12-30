package org.json;

public class JSONObject {
    public JSONObject() {}

    public boolean optBoolean(String name, boolean fallback) {
        return fallback;
    }

    public JSONArray optJSONArray(String name) {
        return null;
    }

    public String optString(String name, String fallback) {
        return fallback;
    }

    public long optLong(String name, long fallback) {
        return fallback;
    }
}
