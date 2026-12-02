package com.ntvdm.iview;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.os.Environment;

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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * Songs saved for offline playback. The audio files go to the folder MTViews in the root of the
 * phone's storage ("sdcard") so other players can find them; if that folder is not writable
 * (no storage permission, no card) the app's own folder is used instead. The list of songs
 * (with their file names) is kept in downloads.json. A song counts as downloaded only if its file exists.
 */
final class DownloadStore {
    static final String PUBLIC_FOLDER = "MTViews";
    private static final String LIST_FILE = "downloads.json";

    private static final ArrayList<Track> ENTRIES = new ArrayList<Track>();
    private static final HashMap<String, String> FILES = new HashMap<String, String>();   // videoId -> file name
    private static Context appContext;
    private static File listFile;
    private static File privateDir;

    private DownloadStore() {
    }

    static synchronized void init(Context context) {
        if (listFile != null) {
            return;
        }
        appContext = context.getApplicationContext();
        listFile = new File(appContext.getFilesDir(), LIST_FILE);
        privateDir = new File(appContext.getFilesDir(), "music");
        if (!privateDir.exists() && !privateDir.mkdirs()) {
            L.w("Could not create " + privateDir);
        }
        load();
    }

    private static File publicDir() {
        return new File(Environment.getExternalStorageDirectory(), PUBLIC_FOLDER);
    }

    private static File externalPrivateDir() {
        try {
            File base = appContext.getExternalFilesDir(null);
            return base == null ? null : new File(base, "music");
        } catch (RuntimeException e) {
            L.w("External app folder not usable", e);
            return null;
        }
    }

    private static boolean writableDirectory(File directory) {
        return directory != null && (directory.isDirectory() || directory.mkdirs()) && directory.canWrite();
    }

    /** Folder for new downloads: MTViews on the storage root if possible. */
    static synchronized File targetDir() {
        try {
            if (Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
                File publicFolder = publicDir();
                if (writableDirectory(publicFolder)) return publicFolder;
                File external = externalPrivateDir();
                if (writableDirectory(external)) return external;
            }
        } catch (RuntimeException e) {
            L.w("Public folder not usable", e);
        }
        return privateDir;
    }

    /** Where a download is written until it is complete (hidden file in the target folder). */
    static synchronized File partFile(String videoId) {
        return new File(targetDir(), "." + videoId + ".part");
    }

    /** A free file name "Author - Title.ext" in the target folder for this song. */
    static synchronized File newFile(Track t, String extension, File dir) {
        String base = clean(t.author) + (t.author.length() > 0 && t.title.length() > 0 ? " - " : "")
                + clean(t.title);
        base = base.trim();
        if (base.length() == 0) {
            base = t.videoId;
        }
        if (base.length() > 100) {
            base = base.substring(0, 100).trim();
        }
        File f = new File(dir, base + extension);
        if (f.exists()) {
            f = new File(dir, base + " [" + t.videoId + "]" + extension);
        }
        return f;
    }

    private static String clean(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean bad = c < 32 || "\\/:*?\"<>|".indexOf(c) >= 0;
            b.append(bad ? ' ' : c);
        }
        String r = b.toString().replaceAll("\\s+", " ").trim();
        while (r.startsWith(".")) {
            r = r.substring(1).trim();
        }
        return r;
    }

    /**
     * File extension for a content type. The combined (video + audio) mp4 stream that old phones
     * get is saved as .m4a too: the extension decides whether music players list the file, and
     * they simply play its audio track.
     */
    static String extensionFor(String contentType) {
        String t = contentType == null ? "" : contentType.toLowerCase(Locale.US);
        if (t.startsWith("video/3gpp")) {
            return ".3gp";
        }
        return ".m4a";
    }

    /** The downloaded file of this song, or null. */
    static synchronized File find(String videoId) {
        if (listFile == null || videoId == null) {
            return null;
        }
        String name = FILES.get(videoId);
        if (name == null) {
            return null;
        }
        File f = new File(publicDir(), name);
        if (f.length() > 0) {
            return f;
        }
        File external = externalPrivateDir();
        if (external != null) {
            f = new File(external, name);
            if (f.length() > 0) return f;
        }
        f = new File(privateDir, name);
        return f.length() > 0 ? f : null;
    }

    static synchronized void clearStaleParts() {
        long cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000;
        for (File directory : new File[] {publicDir(), externalPrivateDir(), privateDir}) {
            File[] files = directory == null ? null : directory.listFiles();
            if (files == null) continue;
            for (File file : files) {
                if (file.isFile() && file.getName().matches("\\.[A-Za-z0-9_-]{11}\\.part")
                        && file.lastModified() < cutoff) {
                    file.delete();
                }
            }
        }
    }

    static synchronized boolean has(String videoId) {
        return find(videoId) != null;
    }

    /** Copy of the list, newest download first. Songs whose file went missing are left out. */
    static synchronized List<Track> all() {
        ArrayList<Track> result = new ArrayList<Track>();
        for (int i = 0; i < ENTRIES.size(); i++) {
            Track t = ENTRIES.get(i);
            if (find(t.videoId) != null) {
                result.add(t);
            }
        }
        return result;
    }

    static synchronized long totalBytes() {
        long total = 0;
        for (int i = 0; i < ENTRIES.size(); i++) {
            File f = find(ENTRIES.get(i).videoId);
            if (f != null) {
                total += f.length();
            }
        }
        return total;
    }

    /** Call after the finished file is in place. */
    static synchronized void add(Track track, File file) {
        if (listFile == null) {
            return;
        }
        for (int i = ENTRIES.size() - 1; i >= 0; i--) {
            if (ENTRIES.get(i).videoId.equals(track.videoId)) {
                ENTRIES.remove(i);
            }
        }
        ENTRIES.add(0, track);
        FILES.put(track.videoId, file.getName());
        save();
        scan(file);
    }

    static synchronized void remove(String videoId) {
        if (listFile == null) {
            return;
        }
        File f = find(videoId);
        if (f != null) {
            f.delete();
            scan(f);
        }
        for (int i = ENTRIES.size() - 1; i >= 0; i--) {
            if (ENTRIES.get(i).videoId.equals(videoId)) {
                ENTRIES.remove(i);
            }
        }
        FILES.remove(videoId);
        save();
    }

    static synchronized void removeAll() {
        if (listFile == null) {
            return;
        }
        ArrayList<Track> copy = new ArrayList<Track>(ENTRIES);
        for (int i = 0; i < copy.size(); i++) {
            remove(copy.get(i).videoId);
        }
    }

    /** Tells the system media library about a new or deleted file so other players see it. */
    static void scan(File file) {
        try {
            MediaScannerConnection.scanFile(appContext, new String[]{file.getAbsolutePath()}, null, null);
        } catch (RuntimeException e) {
            L.w("Media scan failed", e);
        }
    }

    private static void load() {
        ENTRIES.clear();
        FILES.clear();
        if (!listFile.exists()) {
            return;
        }
        try {
            FileInputStream in = new FileInputStream(listFile);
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
            JSONArray array = (JSONArray) new JSONTokener(new String(data, "UTF-8")).nextValue();
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.optJSONObject(i);
                Track t = o == null ? null : Track.fromJson(o);
                String name = o == null ? "" : o.optString("file", "");
                if (t != null) {
                    if (name.length() == 0) {
                        name = t.videoId + ".audio";   // very first version
                    }
                    ENTRIES.add(t);
                    FILES.put(t.videoId, name);
                }
            }
        } catch (IOException e) {
            L.w("Could not read the download list", e);
        } catch (JSONException e) {
            L.w("Download list is damaged", e);
        } catch (ClassCastException e) {
            L.w("Download list is damaged", e);
        }
    }

    private static void save() {
        try {
            JSONArray array = new JSONArray();
            for (int i = 0; i < ENTRIES.size(); i++) {
                Track t = ENTRIES.get(i);
                JSONObject o = t.toJson();
                o.put("file", FILES.get(t.videoId));
                array.put(o);
            }
            File tmp = new File(listFile.getPath() + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(array.toString().getBytes("UTF-8"));
            } finally {
                out.close();
            }
            if (!tmp.renameTo(listFile)) {
                listFile.delete();
                if (!tmp.renameTo(listFile)) {
                    throw new IOException("rename failed");
                }
            }
        } catch (JSONException e) {
            L.e("Could not save the download list", e);
        } catch (IOException e) {
            L.e("Could not save the download list", e);
        }
    }
}
