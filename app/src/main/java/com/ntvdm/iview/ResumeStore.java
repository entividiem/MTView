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
import java.util.List;

/** The queue, current song and position of the last session, so "Continue" can pick it up again. */
final class ResumeStore {
    private static final String FILE_NAME = "resume.json";
    private static final int MAX_TRACKS = 150;

    static final class State {
        final ArrayList<Track> tracks = new ArrayList<Track>();
        int index;
        int positionMs;
        String queueName;
        boolean autoplay;
    }

    private ResumeStore() {
    }

    static synchronized void save(Context context, List<Track> queue, int index, int positionMs,
                                  String queueName, boolean autoplay) {
        if (queue == null || queue.isEmpty() || index < 0 || index >= queue.size()) {
            return;
        }
        try {
            int from = 0;
            if (queue.size() > MAX_TRACKS) {
                from = Math.max(0, Math.min(index - 10, queue.size() - MAX_TRACKS));
            }
            int to = Math.min(queue.size(), from + MAX_TRACKS);
            JSONArray array = new JSONArray();
            for (int i = from; i < to; i++) {
                array.put(queue.get(i).toJson());
            }
            JSONObject o = new JSONObject();
            o.put("tracks", array);
            o.put("index", index - from);
            o.put("pos", positionMs);
            o.put("name", queueName == null ? "" : queueName);
            o.put("autoplay", autoplay);
            File file = new File(context.getApplicationContext().getFilesDir(), FILE_NAME);
            File tmp = new File(file.getPath() + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(o.toString().getBytes("UTF-8"));
            } finally {
                out.close();
            }
            if (!tmp.renameTo(file)) {
                file.delete();
                tmp.renameTo(file);
            }
        } catch (JSONException e) {
            L.w("Could not save the resume state", e);
        } catch (IOException e) {
            L.w("Could not save the resume state", e);
        }
    }

    /** The saved session, or null if there is none. */
    static synchronized State load(Context context) {
        File file = new File(context.getApplicationContext().getFilesDir(), FILE_NAME);
        if (!file.exists()) {
            return null;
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
            JSONObject o = (JSONObject) new JSONTokener(new String(data, "UTF-8")).nextValue();
            State s = new State();
            JSONArray array = o.getJSONArray("tracks");
            for (int i = 0; i < array.length(); i++) {
                JSONObject t = array.optJSONObject(i);
                Track track = t == null ? null : Track.fromJson(t);
                if (track != null) {
                    s.tracks.add(track);
                }
            }
            s.index = o.optInt("index", 0);
            s.positionMs = o.optInt("pos", 0);
            s.queueName = o.optString("name", "");
            s.autoplay = o.optBoolean("autoplay", false);
            if (s.tracks.isEmpty() || s.index < 0 || s.index >= s.tracks.size()) {
                return null;
            }
            return s;
        } catch (IOException e) {
            L.w("Could not read the resume state", e);
        } catch (JSONException e) {
            L.w("Resume state is damaged", e);
        } catch (ClassCastException e) {
            L.w("Resume state is damaged", e);
        }
        return null;
    }
}
