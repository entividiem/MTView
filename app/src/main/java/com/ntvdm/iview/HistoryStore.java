package com.ntvdm.iview;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * The last songs that were played, newest first, at most MAX_ENTRIES (capped so the list stays small:
 * old phones have little memory and the home screen loads a thumbnail for each entry).
 */
final class HistoryStore {
    static final int MAX_ENTRIES = 50;
    private static final int MAX_COUNTED_TRACKS = 500;
    private static final String FILE_NAME = "history.json";

    private static final ArrayList<Track> ENTRIES = new ArrayList<Track>();
    private static final LinkedHashMap<String, PlayCount> COUNTS = new LinkedHashMap<String, PlayCount>();
    private static int revision;
    private static File file;

    private static final class PlayCount {
        final Track track;
        final int count;

        PlayCount(Track track, int count) {
            this.track = track;
            this.count = count;
        }
    }

    private HistoryStore() {
    }

    static synchronized void init(Context context) {
        if (file != null) {
            return;
        }
        file = new File(context.getApplicationContext().getFilesDir(), FILE_NAME);
        load();
    }

    /** A copy of the list, newest first. */
    static synchronized List<Track> recent() {
        return new ArrayList<Track>(ENTRIES);
    }

    static synchronized int revision() {
        return revision;
    }

    static synchronized List<Track> quickPlay(int limit) {
        List<PlayCount> ranking = new ArrayList<PlayCount>(COUNTS.values());
        Collections.reverse(ranking);
        Collections.sort(ranking, new Comparator<PlayCount>() {
            @Override public int compare(PlayCount first, PlayCount second) {
                return second.count - first.count;
            }
        });
        List<Track> tracks = new ArrayList<Track>();
        for (int i = 0; i < Math.min(ranking.size(), limit); i++) tracks.add(ranking.get(i).track);
        return tracks;
    }

    /** Forgets all recently played songs. */
    static synchronized void clear() {
        if (file == null) {
            return;
        }
        ENTRIES.clear();
        COUNTS.clear();
        revision++;
        save();
    }

    /** Takes one song out of the list (for example a video that is not music). */
    static synchronized void remove(String videoId) {
        if (file == null || videoId == null) {
            return;
        }
        boolean changed = COUNTS.remove(videoId) != null;
        for (int i = ENTRIES.size() - 1; i >= 0; i--) {
            if (ENTRIES.get(i).videoId.equals(videoId)) {
                ENTRIES.remove(i);
                changed = true;
            }
        }
        if (changed) {
            revision++;
            save();
        }
    }

    /** Moves the song to the top (or adds it) and keeps only the newest MAX_ENTRIES. */
    static synchronized void record(Track track) {
        if (file == null || track == null) {
            return;
        }
        PlayCount previous = COUNTS.remove(track.videoId);
        int count = previous == null ? 1 : previous.count == Integer.MAX_VALUE ? previous.count : previous.count + 1;
        COUNTS.put(track.videoId, new PlayCount(track, count));
        if (COUNTS.size() > MAX_COUNTED_TRACKS) COUNTS.remove(COUNTS.keySet().iterator().next());
        for (int i = ENTRIES.size() - 1; i >= 0; i--) {
            if (ENTRIES.get(i).videoId.equals(track.videoId)) {
                ENTRIES.remove(i);
            }
        }
        ENTRIES.add(0, track);
        while (ENTRIES.size() > MAX_ENTRIES) {
            ENTRIES.remove(ENTRIES.size() - 1);
        }
        revision++;
        save();
    }

    private static void load() {
        ENTRIES.clear();
        if (!file.exists()) {
            return;
        }
        try {
            FileInputStream in = new FileInputStream(file);
            byte[] data;
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                data = out.toByteArray();
            } finally {
                in.close();
            }
            Object stored = new JSONTokener(new String(data, "UTF-8")).nextValue();
            JSONObject root = stored instanceof JSONObject ? (JSONObject) stored : null;
            JSONArray array = root == null ? (JSONArray) stored : root.optJSONArray("recent");
            if (array == null) array = new JSONArray();
            for (int i = 0; i < array.length() && ENTRIES.size() < MAX_ENTRIES; i++) {
                JSONObject o = array.optJSONObject(i);
                Track t = o == null ? null : Track.fromJson(o);
                if (t != null) {
                    ENTRIES.add(t);
                }
            }
            JSONArray counts = root == null ? null : root.optJSONArray("counts");
            if (counts == null) {
                // Older versions only know recency. Seed one play per retained track.
                for (int i = ENTRIES.size() - 1; i >= 0; i--) {
                    Track t = ENTRIES.get(i);
                    COUNTS.put(t.videoId, new PlayCount(t, 1));
                }
            } else {
                for (int i = Math.max(0, counts.length() - MAX_COUNTED_TRACKS); i < counts.length(); i++) {
                    JSONObject entry = counts.optJSONObject(i);
                    JSONObject item = entry == null ? null : entry.optJSONObject("track");
                    Track t = item == null ? null : Track.fromJson(item);
                    if (t != null) COUNTS.put(t.videoId, new PlayCount(t, Math.max(1, entry.optInt("count", 1))));
                }
            }
        } catch (IOException e) {
            L.w("Could not read the play history", e);
        } catch (JSONException e) {
            L.w("Play history file is damaged", e);
        } catch (ClassCastException e) {
            L.w("Play history file is damaged", e);
        }
    }

    private static void save() {
        try {
            JSONArray array = new JSONArray();
            for (int i = 0; i < ENTRIES.size(); i++) {
                array.put(ENTRIES.get(i).toJson());
            }
            JSONArray counts = new JSONArray();
            for (PlayCount entry : COUNTS.values()) {
                counts.put(new JSONObject().put("track", entry.track.toJson()).put("count", entry.count));
            }
            JSONObject root = new JSONObject().put("recent", array).put("counts", counts);
            File tmp = new File(file.getPath() + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(root.toString().getBytes("UTF-8"));
            } finally {
                out.close();
            }
            if (!tmp.renameTo(file)) {
                file.delete();
                if (!tmp.renameTo(file)) {
                    throw new IOException("rename failed");
                }
            }
        } catch (JSONException e) {
            L.e("Could not save the play history", e);
        } catch (IOException e) {
            L.e("Could not save the play history", e);
        }
    }
}
