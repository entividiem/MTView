package com.ntvdm.iview;

import android.os.Build;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Playlists as .m3u files (UTF-8, one YouTube link per song) so they can be shared and imported again. */
final class M3uFile {
    private static final Pattern VIDEO_ID = Pattern.compile(
            "(?:[?&]v=|youtu\\.be/|/embed/|/shorts/|/vi/)([A-Za-z0-9_-]{11})");
    private static final Pattern BARE_ID = Pattern.compile("[A-Za-z0-9_-]{11}");

    private M3uFile() {
    }

    static final class Parsed {
        String name;
        final ArrayList<Track> tracks = new ArrayList<Track>();
    }

    static boolean isM3uName(String s) {
        String n = s.trim().toLowerCase(java.util.Locale.US);
        return n.endsWith(".m3u") || n.endsWith(".m3u8");
    }

    /** Writes "<playlist name>.m3u" into the download folder (MTViews). */
    static File export(PlaylistStore.Playlist playlist) throws IOException {
        File dir = DownloadStore.targetDir();
        String base = playlist.name.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_").trim();
        if (base.length() == 0) {
            base = "playlist";
        }
        File file = new File(dir, base + ".m3u");
        Writer out = new OutputStreamWriter(new FileOutputStream(file), "UTF-8");
        try {
            out.write("#EXTM3U\n#PLAYLIST:" + playlist.name + "\n");
            for (int i = 0; i < playlist.tracks.size(); i++) {
                Track t = playlist.tracks.get(i);
                String author = t.author == null ? "" : t.author;
                out.write("#EXTINF:" + (t.lengthSeconds > 0 ? t.lengthSeconds : -1) + ","
                        + (author.length() > 0 ? author + " - " : "") + oneLine(t.title) + "\n");
                out.write("https://www.youtube.com/watch?v=" + t.videoId + "\n");
            }
        } finally {
            out.close();
        }
        DownloadStore.scan(file);
        return file;
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replace('\r', ' ').replace('\n', ' ');
    }

    /** .m3u / .m3u8 files in the download folder, newest first. */
    static List<File> findFiles() {
        File[] all = DownloadStore.targetDir().listFiles();
        ArrayList<File> result = new ArrayList<File>();
        if (all != null) {
            for (int i = 0; i < all.length; i++) {
                if (all[i].isFile() && isM3uName(all[i].getName())) {
                    result.add(all[i]);
                }
            }
        }
        File[] sorted = result.toArray(new File[result.size()]);
        Arrays.sort(sorted, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                long x = a.lastModified();
                long y = b.lastModified();
                return x < y ? 1 : (x > y ? -1 : 0);
            }
        });
        return Arrays.asList(sorted);
    }

    /** Reads the YouTube songs of an m3u file; lines that are not YouTube links or ids are skipped. */
    static Parsed parse(File file) throws IOException {
        Parsed result = new Parsed();
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        result.name = dot > 0 ? name.substring(0, dot) : name;
        BufferedReader in = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), "UTF-8"));
        try {
            String title = null;
            String author = null;
            int seconds = 0;
            boolean first = true;
            String line;
            while ((line = in.readLine()) != null) {
                if (first && line.length() > 0 && line.charAt(0) == (char) 0xFEFF) {
                    line = line.substring(1);
                }
                first = false;
                line = line.trim();
                if (line.length() == 0) {
                    continue;
                }
                if (line.startsWith("#PLAYLIST:")) {
                    String n = line.substring(10).trim();
                    if (n.length() > 0) {
                        result.name = n;
                    }
                } else if (line.startsWith("#EXTINF:")) {
                    int comma = line.indexOf(',');
                    seconds = parseSeconds(line.substring(8, comma < 0 ? line.length() : comma));
                    String text = comma < 0 ? "" : line.substring(comma + 1).trim();
                    int sep = text.indexOf(" - ");
                    author = sep > 0 ? text.substring(0, sep).trim() : null;
                    title = sep > 0 ? text.substring(sep + 3).trim() : text;
                } else if (line.charAt(0) != '#') {
                    String id = videoId(line);
                    if (id != null && !contains(result.tracks, id)) {
                        result.tracks.add(track(id, title, author, seconds));
                    }
                    title = null;
                    author = null;
                    seconds = 0;
                }
            }
        } finally {
            in.close();
        }
        return result;
    }

    private static int parseSeconds(String s) {
        try {
            int v = (int) Double.parseDouble(s.trim().split("\\s")[0]);
            return v > 0 ? v : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String videoId(String line) {
        Matcher m = VIDEO_ID.matcher(line);
        if (m.find()) {
            return m.group(1);
        }
        return BARE_ID.matcher(line).matches() ? line : null;
    }

    private static boolean contains(List<Track> tracks, String id) {
        for (int i = 0; i < tracks.size(); i++) {
            if (tracks.get(i).videoId.equals(id)) {
                return true;
            }
        }
        return false;
    }

    private static Track track(String id, String title, String author, int seconds) {
        Track t = new Track();
        t.videoId = id;
        t.title = title == null || title.length() == 0 ? id : title;
        t.author = author == null ? "" : author;
        t.lengthSeconds = seconds;
        String scheme = Build.VERSION.SDK_INT >= 19 ? "https" : "http";
        t.thumbSmall = scheme + "://i.ytimg.com/vi/" + id + "/default.jpg";
        t.thumbLarge = scheme + "://i.ytimg.com/vi/" + id + "/mqdefault.jpg";
        t.source = Track.SOURCE_INVIDIOUS;
        t.instance = null;
        return t;
    }
}
