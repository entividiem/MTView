package com.ntvdm.iview;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Reads Takeout playlist and music library CSVs locally. */
final class TakeoutImport {
    private static final String LIBRARY = "YouTube Music Library";
    private static final int MAX_ROWS = 100000;
    private static final long MAX_BYTES = 64L * 1024 * 1024;
    private static final String VIDEO_SUFFIX = "-Videos.csv";

    static final class Playlist {
        final String name;
        final List<Track> tracks = new ArrayList<Track>();

        Playlist(String name) {
            this.name = name;
        }
    }

    static List<Playlist> read(InputStream input, String name, File cacheDir) throws IOException {
        BufferedInputStream stream = new BufferedInputStream(input);
        List<Playlist> lists = new ArrayList<Playlist>();
        try {
            stream.mark(4);
            boolean archive = stream.read() == 'P' && stream.read() == 'K';
            stream.reset();
            if (archive) {
                File temp = File.createTempFile("takeout-", ".zip", cacheDir);
                try {
                    FileOutputStream output = new FileOutputStream(temp);
                    try {
                        InputStream bounded = limited(stream);
                        byte[] buffer = new byte[8192];
                        int n;
                        while ((n = bounded.read(buffer)) != -1) output.write(buffer, 0, n);
                    } finally {
                        output.close();
                    }
                    readArchive(temp, lists);
                } finally {
                    temp.delete();
                }
            } else {
                readCsv(limited(stream), fileName(name), lists);
            }
        } finally {
            stream.close();
        }

        Map<String, Track> library = new HashMap<String, Track>();
        for (Playlist playlist : lists) {
            if (LIBRARY.equals(playlist.name)) {
                for (Track track : playlist.tracks) library.put(track.videoId, track);
            }
        }
        for (Playlist playlist : lists) {
            for (Track track : playlist.tracks) {
                Track known = library.get(track.videoId);
                if (known == null) continue;
                if (track.videoId.equals(track.title)) track.title = known.title;
                if (track.author.isEmpty()) track.author = known.author;
            }
        }
        return lists;
    }

    private static void readArchive(File archive, List<Playlist> lists) throws IOException {
        ZipFile zip = new ZipFile(archive);
        try {
            long selectedBytes = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String path = entry.getName();
                String file = fileName(path);
                String parent = path.substring(0, path.length() - file.length()).toLowerCase(Locale.US);
                if (entry.isDirectory() || !file.toLowerCase(Locale.US).endsWith(".csv")
                        || !(parent.endsWith("/playlists/") || parent.endsWith("/music (library and uploads)/")
                        || "playlists/".equals(parent) || "music (library and uploads)/".equals(parent))) continue;
                if (entry.getSize() < 0 || entry.getSize() > MAX_BYTES - selectedBytes) {
                    throw new IOException("Playlist CSVs are too large");
                }
                selectedBytes += entry.getSize();
                InputStream csv = limited(zip.getInputStream(entry));
                try {
                    readCsv(csv, file, lists);
                } finally {
                    csv.close();
                }
            }
        } finally {
            zip.close();
        }
    }

    private static InputStream limited(InputStream input) {
        return new FilterInputStream(input) {
            private long bytes;
            @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Import cancelled");
                int count = in.read(buffer, offset, length);
                if (count > 0 && (bytes += count) > MAX_BYTES) {
                    throw new IOException("Export is too large. Import the playlist CSV files instead.");
                }
                return count;
            }
        };
    }

    private static String fileName(String path) {
        return path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
    }

    private static void readCsv(InputStream input, String filename, List<Playlist> out) throws IOException {
        PushbackReader reader = new PushbackReader(new InputStreamReader(input, "UTF-8"), 1);
        List<String> header = readRow(reader);
        if (header == null) return;
        int id = column(header, "videoid");
        if (id < 0) return;
        int title = column(header, "songtitle");
        if (title < 0) title = column(header, "videotitle");
        int artist = column(header, "artistname1");
        String lowerName = filename.toLowerCase(Locale.US);
        String name = lowerName.endsWith(VIDEO_SUFFIX.toLowerCase(Locale.US))
                ? filename.substring(0, filename.length() - VIDEO_SUFFIX.length())
                : lowerName.endsWith(".csv") ? filename.substring(0, filename.length() - 4) : filename;
        if ("watch later".equalsIgnoreCase(name.trim()) || "später ansehen".equalsIgnoreCase(name.trim())
                || "wl".equalsIgnoreCase(name.trim())) return;
        Playlist list = new Playlist(artist >= 0 ? LIBRARY : name);
        List<String> row;
        int rowCount = 0;
        while ((row = readRow(reader)) != null) {
            if (++rowCount > MAX_ROWS) throw new IOException("Playlist CSV has too many rows");
            if (Thread.currentThread().isInterrupted()) throw new IOException("Import cancelled");
            String video = value(row, id);
            if (!video.matches("[A-Za-z0-9_-]{11}")) continue;
            Track track = new Track();
            track.videoId = video;
            track.title = value(row, title);
            if (track.title.isEmpty()) track.title = video;
            track.author = value(row, artist);
            track.thumbSmall = "https://i.ytimg.com/vi/" + video + "/default.jpg";
            track.thumbLarge = "https://i.ytimg.com/vi/" + video + "/mqdefault.jpg";
            list.tracks.add(track);
        }
        if (!list.tracks.isEmpty()) out.add(list);
    }

    private static String value(List<String> row, int column) {
        return column >= 0 && column < row.size() ? row.get(column).trim() : "";
    }

    private static int column(List<String> header, String name) {
        for (int i = 0; i < header.size(); i++) {
            if (header.get(i).toLowerCase(Locale.US).replaceAll("[^a-z0-9]", "").equals(name)) return i;
        }
        return -1;
    }

    private static List<String> readRow(PushbackReader reader) throws IOException {
        List<String> fields = new ArrayList<String>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        int ch;
        while ((ch = reader.read()) != -1) {
            if (ch == '"' && (quoted || field.length() == 0)) {
                if (quoted) {
                    int next = reader.read();
                    if (next == '"') field.append('"');
                    else {
                        quoted = false;
                        if (next != -1) reader.unread(next);
                    }
                } else quoted = true;
            } else if (!quoted && (ch == ',' || ch == '\r' || ch == '\n')) {
                fields.add(field.toString());
                if (ch != ',') {
                    if (ch == '\r') {
                        int next = reader.read();
                        if (next != -1 && next != '\n') reader.unread(next);
                    }
                    return fields;
                }
                field.setLength(0);
            } else if (ch != '\uFEFF' || !fields.isEmpty() || field.length() != 0) {
                field.append((char) ch);
            }
            if (field.length() > 32768 || fields.size() > 128) throw new IOException("Invalid CSV row");
        }
        if (quoted) throw new IOException("Unterminated quoted CSV field");
        if (fields.isEmpty() && field.length() == 0) return null;
        fields.add(field.toString());
        return fields;
    }
}
