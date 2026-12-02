package com.ntvdm.iview;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.Serializable;
import java.util.Locale;

/** One search result or playlist entry: a YouTube video that is played as audio. */
public class Track implements Serializable {
    private static final long serialVersionUID = 2L;

    public static final int SOURCE_INVIDIOUS = 0;
    public static final int SOURCE_LEGACY = 1;
    public static final int SOURCE_TYPETYPE = 2;
    public static final int SOURCE_YT2009 = 3;

    public String videoId;
    public String title;
    public String author;
    public int lengthSeconds;
    public String thumbSmall;   // list thumbnail
    public String thumbLarge;   // player thumbnail

    /** Backend type and base URL of the instance that returned this result. */
    public int source;
    public String instance;

    public String getDurationText() {
        if (lengthSeconds <= 0) {
            return "";
        }
        return formatTime(lengthSeconds * 1000);
    }

    public static String formatTime(int millis) {
        int total = millis / 1000;
        return String.format(Locale.US, "%d:%02d", total / 60, total % 60);
    }

    // ------------------------------------------------------- playlist storage

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", videoId);
        o.put("title", title);
        o.put("author", author);
        o.put("length", lengthSeconds);
        o.put("thumbSmall", thumbSmall);
        o.put("thumbLarge", thumbLarge);
        o.put("source", source);
        o.put("instance", instance);
        return o;
    }

    /** Returns null for entries without a video id. */
    static Track fromJson(JSONObject o) {
        String id = o.optString("id", "");
        if (id.length() == 0) {
            return null;
        }
        Track t = new Track();
        t.videoId = id;
        t.title = o.optString("title", "");
        t.author = o.optString("author", "");
        t.lengthSeconds = o.optInt("length", 0);
        t.thumbSmall = o.optString("thumbSmall", null);
        t.thumbLarge = o.optString("thumbLarge", null);
        t.source = o.optInt("source", SOURCE_INVIDIOUS);
        t.instance = o.optString("instance", null);
        return t;
    }
}
