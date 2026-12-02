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
import java.util.HashSet;
import java.util.List;

/**
 * User playlists, kept in one small JSON file (files/playlists.json). Used from the UI thread
 * only; every change is written to disk right away (write to .tmp, then rename).
 */
final class PlaylistStore {
    private static final String FILE_NAME = "playlists.json";

    static final class Playlist {
        String name;
        String ytId;   // YouTube playlist id if imported from YouTube (enables "update"), else null
        final ArrayList<Track> tracks = new ArrayList<Track>();

        Playlist(String name) {
            this.name = name;
        }
    }

    private static final ArrayList<Playlist> LISTS = new ArrayList<Playlist>();
    private static File file;

    private PlaylistStore() {
    }

    /** Call from every activity that uses playlists; loads the file only once. */
    static synchronized void init(Context context) {
        if (file != null) {
            return;
        }
        file = new File(context.getApplicationContext().getFilesDir(), FILE_NAME);
        load();
    }

    // ----------------------------------------------------------------- queries

    static synchronized List<Playlist> all() {
        return new ArrayList<Playlist>(LISTS);
    }

    static synchronized boolean applyTrackMetadata(Track resolved) {
        boolean updated = false;
        for (Playlist playlist : LISTS) {
            for (Track track : playlist.tracks) {
                if (!track.videoId.equals(resolved.videoId) || !track.videoId.equals(track.title)) continue;
                track.title = resolved.title;
                if (track.author.isEmpty()) track.author = resolved.author;
                if (track.lengthSeconds <= 0) track.lengthSeconds = resolved.lengthSeconds;
                updated = true;
            }
        }
        return updated;
    }

    static synchronized void saveMetadata() {
        save();
    }

    /** Case-insensitive lookup; null if there is no such playlist. */
    static synchronized Playlist find(String name) {
        if (name == null) {
            return null;
        }
        String wanted = name.trim();
        for (int i = 0; i < LISTS.size(); i++) {
            if (LISTS.get(i).name.equalsIgnoreCase(wanted)) {
                return LISTS.get(i);
            }
        }
        return null;
    }

    // ----------------------------------------------------------------- changes

    /** Creates the playlist, or returns the existing one with that name. Null for a blank name. */
    static synchronized Playlist create(String name) {
        String clean = name == null ? "" : name.trim();
        if (clean.length() == 0) {
            return null;
        }
        Playlist existing = find(clean);
        if (existing != null) {
            return existing;
        }
        Playlist p = new Playlist(clean);
        LISTS.add(p);
        save();
        return p;
    }

    /** New playlist from a YouTube playlist; the name is made unique ("Mix (2)") if needed. */
    static synchronized Playlist importPlaylist(String title, String ytId, List<Track> tracks) {
        String base = title == null || title.trim().length() == 0 ? "YouTube playlist" : title.trim();
        String name = base;
        for (int n = 2; find(name) != null; n++) {
            name = base + " (" + n + ")";
        }
        Playlist p = new Playlist(name);
        p.ytId = ytId;
        HashSet<String> ids = new HashSet<String>();
        for (Track track : tracks) {
            if (ids.add(track.videoId)) p.tracks.add(track);
        }
        LISTS.add(p);
        save();
        return p;
    }

    /** Appends the songs that are not in the playlist yet; returns how many were added. */
    static synchronized int mergeNew(Playlist p, List<Track> tracks) {
        int added = 0;
        for (int i = 0; i < tracks.size(); i++) {
            if (addQuietly(p, tracks.get(i))) {
                added++;
            }
        }
        if (added > 0) {
            save();
        }
        return added;
    }

    private static boolean addQuietly(Playlist p, Track t) {
        for (int i = 0; i < p.tracks.size(); i++) {
            if (p.tracks.get(i).videoId.equals(t.videoId)) {
                return false;
            }
        }
        p.tracks.add(t);
        return true;
    }

    /** False if the name is blank or used by another playlist. */
    static synchronized boolean rename(Playlist p, String newName) {
        String clean = newName == null ? "" : newName.trim();
        if (clean.length() == 0) {
            return false;
        }
        Playlist other = find(clean);
        if (other != null && other != p) {
            return false;
        }
        p.name = clean;
        save();
        return true;
    }

    /** Deletes every playlist (the downloaded songs stay). */
    static synchronized void clearAll() {
        if (file == null) {
            return;
        }
        LISTS.clear();
        save();
    }

    static synchronized void delete(Playlist p) {
        if (LISTS.remove(p)) {
            save();
        }
    }

    /** False if the song is already in the playlist. */
    static synchronized boolean add(Playlist p, Track t) {
        for (int i = 0; i < p.tracks.size(); i++) {
            if (p.tracks.get(i).videoId.equals(t.videoId)) {
                return false;
            }
        }
        p.tracks.add(t);
        save();
        return true;
    }

    static synchronized void remove(Playlist p, int index) {
        if (index >= 0 && index < p.tracks.size()) {
            p.tracks.remove(index);
            save();
        }
    }

    static synchronized void move(Playlist p, int from, int to) {
        int n = p.tracks.size();
        if (from < 0 || to < 0 || from >= n || to >= n || from == to) {
            return;
        }
        Collections.swap(p.tracks, from, to);
        save();
    }

    // ----------------------------------------------------------------- storage

    private static void load() {
        LISTS.clear();
        if (!file.exists()) {
            return;
        }
        try {
            FileInputStream in = new FileInputStream(file);
            byte[] data;
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                data = out.toByteArray();
            } finally {
                in.close();
            }
            JSONObject root = (JSONObject) new JSONTokener(new String(data, "UTF-8")).nextValue();
            JSONArray lists = root.optJSONArray("playlists");
            for (int i = 0; lists != null && i < lists.length(); i++) {
                JSONObject o = lists.optJSONObject(i);
                if (o == null || o.optString("name", "").length() == 0) {
                    continue;
                }
                Playlist p = new Playlist(o.optString("name"));
                p.ytId = o.optString("ytId", null);
                JSONArray tracks = o.optJSONArray("tracks");
                for (int j = 0; tracks != null && j < tracks.length(); j++) {
                    JSONObject to = tracks.optJSONObject(j);
                    Track t = to == null ? null : Track.fromJson(to);
                    if (t != null) {
                        p.tracks.add(t);
                    }
                }
                LISTS.add(p);
            }
            L.i("Loaded " + LISTS.size() + " playlists");
        } catch (IOException e) {
            L.w("Could not read playlists", e);
        } catch (JSONException e) {
            L.w("Playlist file is damaged", e);
        } catch (ClassCastException e) {
            L.w("Playlist file is damaged", e);
        }
    }

    private static void save() {
        try {
            JSONArray lists = new JSONArray();
            for (int i = 0; i < LISTS.size(); i++) {
                Playlist p = LISTS.get(i);
                JSONArray tracks = new JSONArray();
                for (int j = 0; j < p.tracks.size(); j++) {
                    tracks.put(p.tracks.get(j).toJson());
                }
                JSONObject o = new JSONObject();
                o.put("name", p.name);
                if (p.ytId != null) {
                    o.put("ytId", p.ytId);
                }
                o.put("tracks", tracks);
                lists.put(o);
            }
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("playlists", lists);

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
            L.e("Could not save playlists", e);
        } catch (IOException e) {
            L.e("Could not save playlists", e);
        }
    }
}
