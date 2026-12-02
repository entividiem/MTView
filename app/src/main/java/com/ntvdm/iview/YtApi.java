package com.ntvdm.iview;

import android.content.Context;
import android.os.Build;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * YouTube search and audio stream lookup through notPipe's kind of backends:
 * Invidious (search + audio-only AAC) and YtAPILegacy (search + combined stream).
 *
 * All instances form one shuffled pool. The instance that worked last is tried first;
 * on failure the next one is used (at most MAX_ATTEMPTS per request).
 */
final class YtApi {
    private static final int MAX_ATTEMPTS = 6;
    private static final int CONVERSION_TIMEOUT_MS = 90000;
    private static final long LIST_CACHE_MS = 12L * 60 * 60 * 1000;   // reuse the instance list for 12 h

    private static final List<Instance> POOL = new ArrayList<Instance>();
    private static boolean initialized;
    private static int sticky;

    private YtApi() {
    }

    /** An audio stream URL together with the instance it came from. */
    static final class Resolved {
        final String url;
        final String base;
        /** The URL exactly as the instance returned it, if url was changed by rebase(); else null. */
        final String altUrl;

        /** True if url is a downloaded file on this device. */
        final boolean local;

        Resolved(String url, String base, String altUrl) {
            this(url, base, altUrl, false);
        }

        Resolved(String url, String base, String altUrl, boolean local) {
            this.url = url;
            this.base = base;
            this.altUrl = altUrl;
            this.local = local;
        }
    }

    private static final class Instance {
        final int source;
        final String base;

        Instance(int source, String base) {
            this.source = source;
            this.base = base;
        }
    }

    // ------------------------------------------------------------------ pool

    private static synchronized void ensureInit() {
        if (initialized) {
            return;
        }
        initialized = true;
        for (int i = 0; i < Config.INVIDIOUS_INSTANCES.length; i++) {
            POOL.add(new Instance(Track.SOURCE_INVIDIOUS, clean(Config.INVIDIOUS_INSTANCES[i])));
        }
        for (int i = 0; i < Config.YTAPILEGACY_INSTANCES.length; i++) {
            POOL.add(new Instance(Track.SOURCE_LEGACY, clean(Config.YTAPILEGACY_INSTANCES[i])));
        }
        loadRemoteList();
        Collections.shuffle(POOL);
        L.i("Instance pool: " + POOL.size() + " entries");
        if (POOL.isEmpty()) {
            initialized = false;   // nothing loaded (offline?): try again on the next request
        }
    }

    // ------------------------------------------------------- remote instance list

    /**
     * Loads notPipe's instance list. The JSON layout is not documented, so the parser is
     * tolerant: it looks for keys / "type" values containing "invidious" or "legacy" and
     * takes the URL-like strings under them. If nothing is recognised, the start of the
     * file is written to logcat.
     */
    private static void loadRemoteList() {
        if (Config.INSTANCE_LIST_URL.length() == 0) {
            return;
        }
        File cache = cacheFile();
        String body = null;
        boolean fromNetwork = false;
        if (cache != null && cache.exists()
                && System.currentTimeMillis() - cache.lastModified() < LIST_CACHE_MS) {
            body = readFile(cache);
            if (body != null) {
                L.i("Using the saved instance list");
            }
        }
        if (body == null) {
            try {
                body = Http.getString(Config.INSTANCE_LIST_URL, 6000, 8000);
                fromNetwork = true;
            } catch (IOException e) {
                L.w("Could not load the instance list " + Config.INSTANCE_LIST_URL + ": " + L.describe(e));
                body = cache == null ? null : readFile(cache);   // an old copy beats nothing
                if (body != null) {
                    L.i("Using the old saved instance list");
                }
            }
        }
        if (body == null) {
            return;
        }
        int before = POOL.size();
        try {
            collect(new JSONTokener(body).nextValue(), -1);
        } catch (JSONException e) {
            L.w("Instance list is not valid JSON", e);
        }
        L.i("Instance list: " + (POOL.size() - before) + " usable entries");
        if (POOL.size() == before) {
            L.w("Instance list not understood, it starts with: "
                    + body.substring(0, Math.min(600, body.length())));
            if (cache != null) {
                cache.delete();
            }
        } else if (fromNetwork && cache != null) {
            writeFile(cache, body);
        }
    }

    private static File cacheFile() {
        Context context = Http.context();
        return context == null ? null : new File(context.getCacheDir(), "instances.json");
    }

    private static String readFile(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                return new String(out.toByteArray(), "UTF-8");
            } finally {
                in.close();
            }
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeFile(File f, String text) {
        try {
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(text.getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (IOException e) {
            L.w("Could not save the instance list", e);
        }
    }

    private static final String[] TYPE_KEYS = {"type", "api", "backend", "kind", "name"};
    private static final String[] URL_KEYS = {"url", "host", "base", "baseurl", "base_url",
            "instance", "address", "api", "domain"};

    private static void collect(Object node, int type) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            int own = type;
            for (int i = 0; i < TYPE_KEYS.length; i++) {
                int t = typeOf(o.optString(TYPE_KEYS[i], ""));
                if (t >= 0) {
                    own = t;
                }
            }
            Iterator<?> keys = o.keys();
            while (keys.hasNext()) {
                String key = (String) keys.next();
                Object value = o.opt(key);
                int keyType = typeOf(key);
                int t = keyType >= 0 ? keyType : own;
                if (value instanceof String) {
                    if (t >= 0 && (keyType >= 0 || isUrlKey(key))) {
                        addInstance(t, (String) value);
                    }
                } else {
                    collect(value, t);
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                Object value = a.opt(i);
                if (value instanceof String) {
                    if (type >= 0) {
                        addInstance(type, (String) value);
                    }
                } else {
                    collect(value, type);
                }
            }
        }
    }

    /** -1 for backends this app cannot use (yt2009, Piped) or unknown text. */
    private static int typeOf(String s) {
        String l = s.toLowerCase(Locale.US);
        if (l.indexOf("typetype") >= 0) {
            return Track.SOURCE_TYPETYPE;
        }
        if (l.indexOf("yt2009") >= 0) {
            return Track.SOURCE_YT2009;
        }
        if (l.indexOf("legacy") >= 0) {
            return Track.SOURCE_LEGACY;
        }
        if (l.indexOf("invidious") >= 0) {
            return Track.SOURCE_INVIDIOUS;
        }
        return -1;
    }

    private static boolean isUrlKey(String key) {
        String l = key.toLowerCase(Locale.US);
        for (int i = 0; i < URL_KEYS.length; i++) {
            if (URL_KEYS[i].equals(l)) {
                return true;
            }
        }
        return false;
    }

    private static void addInstance(int type, String raw) {
        String s = raw.trim();
        int comma = s.indexOf(',');          // Piped style "base,proxy": keep the base
        if (comma > 0) {
            s = s.substring(0, comma).trim();
        }
        boolean hasScheme = s.indexOf("://") >= 0;
        if (s.length() == 0 || s.indexOf(' ') >= 0
                || (!hasScheme && !s.matches("[A-Za-z0-9.-]+\\.[A-Za-z0-9.-]+(:\\d+)?(/.*)?"))) {
            return;
        }
        if (!hasScheme) {
            s = "http://" + s;
        }
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            return;
        }
        s = clean(s);
        for (int i = 0; i < POOL.size(); i++) {
            if (POOL.get(i).source == type && POOL.get(i).base.equals(s)) {
                return;
            }
        }
        POOL.add(new Instance(type, s));
    }

    private static String clean(String base) {
        String b = base.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        return b;
    }

    /** Pool in attempt order, starting with the sticky instance, at most MAX_ATTEMPTS long. */
    private static synchronized List<Instance> attemptOrder(Instance first, String avoidBase,
                                                               int... sources) {
        ensureInit();
        List<Instance> order = new ArrayList<Instance>();
        if (first != null && !first.base.equals(avoidBase) && supports(first, sources)) {
            order.add(first);
        }
        int n = POOL.size();
        for (int i = 0; i < n && order.size() < MAX_ATTEMPTS; i++) {
            Instance in = POOL.get((sticky + i) % n);
            if (!supports(in, sources) || in.base.equals(avoidBase) || containsBase(order, in.base)) {
                continue;
            }
            order.add(in);
        }
        return order;
    }

    private static boolean supports(Instance instance, int[] sources) {
        for (int source : sources) {
            if (instance.source == source) return true;
        }
        return false;
    }

    static synchronized String instanceList() {
        ensureInit();
        StringBuilder list = new StringBuilder();
        for (Instance entry : POOL) {
            if (list.length() > 0) list.append('\n');
            list.append(entry.base);
        }
        return list.toString();
    }

    private static boolean containsBase(List<Instance> list, String base) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).base.equals(base)) {
                return true;
            }
        }
        return false;
    }

    private static synchronized void markGood(Instance in) {
        int idx = POOL.indexOf(in);
        if (idx >= 0) {
            sticky = idx;
        }
    }

    private static IOException noInstances() {
        return new IOException("No instances available - the instance list could not be loaded "
                + "and none are set in Config.java");
    }

    // ---------------------------------------------------------------- search

    static List<Track> search(String query) throws IOException {
        List<Instance> order = attemptOrder(null, null, Track.SOURCE_INVIDIOUS, Track.SOURCE_LEGACY);
        order.addAll(attemptOrder(null, null, Track.SOURCE_TYPETYPE));
        IOException last = null;
        for (int i = 0; i < order.size(); i++) {
            Instance in = order.get(i);
            try {
                List<Track> result;
                if (in.source == Track.SOURCE_TYPETYPE) {
                    JSONObject response = new JSONObject(Http.getString(in.base + "/api/search?q="
                            + enc(query) + "&service=0"));
                    result = typeTypeTracks(in.base, response.getJSONArray("items"));
                } else if (in.source == Track.SOURCE_INVIDIOUS) {
                    result = searchInvidious(in.base, query);
                } else {
                    result = searchLegacy(in.base, query);
                }
                markGood(in);
                L.i("Search \"" + query + "\": " + result.size() + " results from " + in.base);
                return result;
            } catch (IOException e) {
                last = e;
                L.w("Search failed on " + in.base + ": " + L.describe(e));
            } catch (JSONException e) {
                last = new IOException(in.base + ": bad response (" + e.getMessage() + ")");
                L.w("Search parse failed on " + in.base, e);
            }
        }
        throw last != null ? last : noInstances();
    }

    /**
     * Search suggestions for what is typed so far (Invidious instances only). Short timeouts and
     * at most two instances, because this runs while the user is still typing.
     */
    static List<String> suggestions(String prefix) {
        List<String> result = new ArrayList<String>();
        List<Instance> order = attemptOrder(null, null, Track.SOURCE_INVIDIOUS, Track.SOURCE_TYPETYPE);
        int tried = 0;
        for (int i = 0; i < order.size() && tried < 2; i++) {
            Instance in = order.get(i);
            tried++;
            try {
                boolean typeType = in.source == Track.SOURCE_TYPETYPE;
                String path = typeType ? "/api/suggestions?service=0&query=" : "/api/v1/search/suggestions?q=";
                String body = Http.getString(in.base + path + enc(prefix), 4000, 4000).trim();
                JSONArray arr = typeType ? new JSONArray(body) : new JSONObject(body).optJSONArray("suggestions");
                if (arr == null) {
                    continue;
                }
                for (int k = 0; k < arr.length() && result.size() < 8; k++) {
                    String s = arr.optString(k, "").trim();
                    if (s.length() > 0) {
                        result.add(s);
                    }
                }
                return result;
            } catch (IOException e) {
                L.w("Suggestions failed on " + in.base + ": " + L.describe(e));
            } catch (JSONException e) {
                L.w("Suggestions parse failed on " + in.base, e);
            }
        }
        return result;
    }

    private static List<Track> typeTypeTracks(String base, JSONArray entries) throws IOException {
        List<Track> tracks = new ArrayList<Track>();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject item = entries.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("id", "");
            if (!id.matches("[A-Za-z0-9_-]{11}")) id = videoIdFromLink(id);
            int duration = item.optInt("duration", 0);
            if (id == null || duration <= 0) continue;
            Track track = new Track();
            track.videoId = id;
            track.title = item.optString("title", id);
            track.author = item.optString("uploaderName", "");
            track.lengthSeconds = duration;
            track.thumbSmall = base + "/api/proxy?url=" + enc("https://i.ytimg.com/vi/" + id + "/default.jpg");
            track.thumbLarge = base + "/api/proxy?url=" + enc("https://i.ytimg.com/vi/" + id + "/mqdefault.jpg");
            track.source = Track.SOURCE_TYPETYPE;
            track.instance = base;
            tracks.add(track);
        }
        return tracks;
    }

    private static List<Track> searchInvidious(String base, String query)
            throws IOException, JSONException {
        String body = Http.getString(base + "/api/v1/search?q=" + enc(query) + "&type=video").trim();
        if (!body.startsWith("[")) {
            throw new IOException(base + ": " + errorOf(body));
        }
        JSONArray arr = new JSONArray(body);
        List<Track> tracks = new ArrayList<Track>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null || !"video".equals(o.optString("type", "video"))) {
                continue;
            }
            String id = o.optString("videoId", "");
            int length = o.optInt("lengthSeconds", 0);
            if (id.length() == 0 || length <= 0) {   // skips live streams too
                continue;
            }
            Track t = new Track();
            t.videoId = id;
            t.title = o.optString("title", "");
            t.author = o.optString("author", "");
            t.lengthSeconds = length;
            t.thumbSmall = base + "/vi/" + id + "/default.jpg";
            t.thumbLarge = base + "/vi/" + id + "/mqdefault.jpg";
            t.source = Track.SOURCE_INVIDIOUS;
            t.instance = base;
            tracks.add(t);
        }
        return tracks;
    }

    private static List<Track> searchLegacy(String base, String query)
            throws IOException, JSONException {
        String body = Http.getString(base + "/get_search_videos.php?query=" + enc(query)).trim();
        if (!body.startsWith("[")) {
            throw new IOException(base + ": " + errorOf(body));
        }
        JSONArray arr = new JSONArray(body);
        List<Track> tracks = new ArrayList<Track>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            String id = o.optString("video_id", "");
            if (id.length() == 0) {
                continue;
            }
            Track t = new Track();
            t.videoId = id;
            t.title = o.optString("title", "");
            t.author = o.optString("author", "");
            t.lengthSeconds = parseDuration(o.optString("duration", ""));
            String thumb = o.optString("thumbnail", "");
            t.thumbSmall = thumb.length() > 0 ? absolute(base, thumb) : base + "/thumbnail/" + id;
            t.thumbLarge = t.thumbSmall;
            t.source = Track.SOURCE_LEGACY;
            t.instance = base;
            tracks.add(t);
        }
        return tracks;
    }

    // ------------------------------------------------------------ YouTube playlists
    // Only Invidious instances serve playlists (YtAPILegacy has no such call).

    private static final int MAX_PLAYLIST_TRACKS = 200;
    private static final int MAX_PLAYLIST_PAGES = 5;

    /** A playlist found by searching YouTube. */
    static final class PlaylistInfo {
        String id;
        String title;
        String author;
        int count;
    }

    /** A YouTube playlist with its (available) songs. */
    static final class RemotePlaylist {
        String id;
        String title;
        final ArrayList<Track> tracks = new ArrayList<Track>();
    }

    /** The playlist id from a YouTube link or a bare id; null if the text is neither (-> a search term). */
    static String parsePlaylistId(String input) {
        String s = input.trim();
        int i = s.indexOf("list=");
        if (i >= 0) {
            int end = i + 5;
            while (end < s.length() && isIdChar(s.charAt(end))) {
                end++;
            }
            return end - (i + 5) >= 10 ? s.substring(i + 5, end) : null;
        }
        return s.matches("(PL|OL|UU|FL|RD)[A-Za-z0-9_-]{10,}") ? s : null;
    }

    private static boolean isIdChar(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                || c == '_' || c == '-';
    }

    /** Looks for playlists by name (up to 10 hits). */
    static List<PlaylistInfo> searchPlaylists(String query) throws IOException {
        List<Instance> order = attemptOrder(null, null, Track.SOURCE_INVIDIOUS);
        IOException last = null;
        boolean tried = false;
        for (int i = 0; i < order.size(); i++) {
            Instance in = order.get(i);
            if (in.source != Track.SOURCE_INVIDIOUS) {
                continue;
            }
            tried = true;
            try {
                String body = Http.getString(in.base + "/api/v1/search?q=" + enc(query)
                        + "&type=playlist").trim();
                if (!body.startsWith("[")) {
                    throw new IOException(in.base + ": " + errorOf(body));
                }
                JSONArray arr = new JSONArray(body);
                List<PlaylistInfo> result = new ArrayList<PlaylistInfo>();
                for (int j = 0; j < arr.length() && result.size() < 10; j++) {
                    JSONObject o = arr.optJSONObject(j);
                    if (o == null || !"playlist".equals(o.optString("type", ""))) {
                        continue;
                    }
                    PlaylistInfo p = new PlaylistInfo();
                    p.id = o.optString("playlistId", "");
                    p.title = o.optString("title", "");
                    p.author = o.optString("author", "");
                    p.count = o.optInt("videoCount", 0);
                    if (p.id.length() > 0) {
                        result.add(p);
                    }
                }
                markGood(in);
                L.i("Playlist search \"" + query + "\": " + result.size() + " results from " + in.base);
                return result;
            } catch (IOException e) {
                last = e;
                L.w("Playlist search failed on " + in.base + ": " + L.describe(e));
            } catch (JSONException e) {
                last = new IOException(in.base + ": bad response (" + e.getMessage() + ")");
                L.w("Playlist search parse failed on " + in.base, e);
            }
        }
        throw last != null ? last : (tried ? new IOException("No answer") : noInvidious());
    }

    /** Loads the songs of a YouTube playlist (at most MAX_PLAYLIST_TRACKS). */
    static RemotePlaylist fetchPlaylist(String id) throws IOException {
        List<Instance> order = attemptOrder(null, null, Track.SOURCE_INVIDIOUS);
        IOException last = null;
        boolean tried = false;
        for (int i = 0; i < order.size(); i++) {
            Instance in = order.get(i);
            if (in.source != Track.SOURCE_INVIDIOUS) {
                continue;
            }
            tried = true;
            try {
                RemotePlaylist p = playlistInvidious(in.base, id);
                markGood(in);
                L.i("Playlist " + id + ": " + p.tracks.size() + " songs from " + in.base);
                return p;
            } catch (IOException e) {
                last = e;
                L.w("Playlist failed on " + in.base + ": " + L.describe(e));
            } catch (JSONException e) {
                last = new IOException(in.base + ": bad response (" + e.getMessage() + ")");
                L.w("Playlist parse failed on " + in.base, e);
            }
        }
        throw last != null ? last : (tried ? new IOException("No answer") : noInvidious());
    }

    /** Songs YouTube recommends next to this one (Invidious "recommendedVideos"); empty if none. */
    static List<Track> related(Track seed) throws IOException {
        List<Instance> order = attemptOrder(null, null, Track.SOURCE_INVIDIOUS);
        order.addAll(attemptOrder(null, null, Track.SOURCE_TYPETYPE));
        IOException last = null;
        for (int i = 0; i < order.size(); i++) {
            Instance in = order.get(i);
            try {
                if (in.source == Track.SOURCE_TYPETYPE) {
                    JSONObject response = typeTypeVideo(in.base, seed.videoId);
                    JSONArray streams = response.optJSONArray("relatedStreams");
                    if (streams != null) return typeTypeTracks(in.base, streams);
                    continue;
                }
                String body = Http.getString(in.base + "/api/v1/videos/" + enc(seed.videoId)
                        + "?fields=recommendedVideos").trim();
                if (!body.startsWith("{")) {
                    throw new IOException(in.base + ": " + errorOf(body));
                }
                JSONObject o = new JSONObject(body);
                String error = o.optString("error", "");
                if (error.length() > 0) {
                    throw new IOException(in.base + ": " + error);
                }
                JSONArray arr = o.optJSONArray("recommendedVideos");
                List<Track> tracks = new ArrayList<Track>();
                for (int k = 0; arr != null && k < arr.length(); k++) {
                    JSONObject v = arr.optJSONObject(k);
                    if (v == null) {
                        continue;
                    }
                    String id = v.optString("videoId", "");
                    int length = v.optInt("lengthSeconds", 0);
                    if (id.length() == 0 || length <= 0 || length > 30 * 60) {   // no live streams, no long videos
                        continue;
                    }
                    Track t = new Track();
                    t.videoId = id;
                    t.title = v.optString("title", "");
                    t.author = v.optString("author", "");
                    t.lengthSeconds = length;
                    t.thumbSmall = in.base + "/vi/" + id + "/default.jpg";
                    t.thumbLarge = in.base + "/vi/" + id + "/mqdefault.jpg";
                    t.source = Track.SOURCE_INVIDIOUS;
                    t.instance = in.base;
                    tracks.add(t);
                }
                markGood(in);
                L.i("Related to " + seed.videoId + ": " + tracks.size() + " songs from " + in.base);
                return tracks;
            } catch (IOException e) {
                last = e;
                L.w("Related failed on " + in.base + ": " + L.describe(e));
            } catch (JSONException e) {
                last = new IOException(in.base + ": bad response (" + e.getMessage() + ")");
            }
        }
        throw last != null ? last : noInvidious();
    }

    private static IOException noInvidious() {
        return new IOException("No Invidious instance available - playlists need one");
    }

    private static RemotePlaylist playlistInvidious(String base, String id)
            throws IOException, JSONException {
        RemotePlaylist result = new RemotePlaylist();
        result.id = id;
        result.title = id;
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        for (int page = 1; page <= MAX_PLAYLIST_PAGES
                && result.tracks.size() < MAX_PLAYLIST_TRACKS; page++) {
            String body = Http.getString(base + "/api/v1/playlists/" + enc(id) + "?page=" + page).trim();
            if (!body.startsWith("{")) {
                throw new IOException(base + ": " + errorOf(body));
            }
            JSONObject o = new JSONObject(body);
            String error = o.optString("error", "");
            if (error.length() > 0) {
                if (page == 1) {
                    throw new IOException(base + ": " + error);
                }
                break;
            }
            if (page == 1) {
                result.title = o.optString("title", id);
            }
            JSONArray videos = o.optJSONArray("videos");
            if (videos == null || videos.length() == 0) {
                break;
            }
            int added = 0;
            for (int i = 0; i < videos.length() && result.tracks.size() < MAX_PLAYLIST_TRACKS; i++) {
                JSONObject v = videos.optJSONObject(i);
                if (v == null) {
                    continue;
                }
                String videoId = v.optString("videoId", "");
                int length = v.optInt("lengthSeconds", 0);
                if (videoId.length() == 0 || length <= 0 || !seen.add(videoId)) {
                    continue;   // deleted / private / live entries and duplicates
                }
                Track t = new Track();
                t.videoId = videoId;
                t.title = v.optString("title", "");
                t.author = v.optString("author", "");
                t.lengthSeconds = length;
                t.thumbSmall = base + "/vi/" + videoId + "/default.jpg";
                t.thumbLarge = base + "/vi/" + videoId + "/mqdefault.jpg";
                t.source = Track.SOURCE_INVIDIOUS;
                t.instance = base;
                result.tracks.add(t);
                added++;
            }
            if (added == 0) {
                break;   // this instance ignores the page parameter, or the list is over
            }
        }
        if (result.tracks.isEmpty()) {
            throw new IOException(base + ": the playlist is empty or not public");
        }
        return result;
    }

    // ----------------------------------------------------------------- audio

    static String videoIdFromLink(String value) {
        Uri uri = Uri.parse(value);
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (host == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            return null;
        }
        host = host.toLowerCase(Locale.US);
        List<String> parts = uri.getPathSegments();
        String id = null;
        if ("youtu.be".equals(host) && !parts.isEmpty()) {
            id = parts.get(0);
        } else if (("youtube.com".equals(host) || host.endsWith(".youtube.com")) && !parts.isEmpty()) {
            String path = parts.get(0);
            if ("watch".equals(path)) {
                id = uri.getQueryParameter("v");
            } else if (parts.size() > 1 && ("shorts".equals(path) || "embed".equals(path) || "live".equals(path))) {
                id = parts.get(1);
            }
        }
        return id != null && id.matches("[A-Za-z0-9_-]{11}") ? id : null;
    }

    private static JSONObject typeTypeVideo(String base, String id) throws IOException, JSONException {
        return new JSONObject(Http.getString(base + "/api/streams/youtube/sabr?url="
                + enc("https://www.youtube.com/watch?v=" + id), 4000, 6500));
    }

    static Track trackForLink(String id) {
        Track track = new Track();
        track.videoId = id;
        track.title = id;
        track.thumbSmall = "https://i.ytimg.com/vi/" + id + "/default.jpg";
        track.thumbLarge = "https://i.ytimg.com/vi/" + id + "/mqdefault.jpg";
        List<Instance> invidious = attemptOrder(null, null, Track.SOURCE_INVIDIOUS);
        List<Instance> names = new ArrayList<Instance>(invidious.subList(0, Math.min(2, invidious.size())));
        List<Instance> typeTypeServers = attemptOrder(null, null, Track.SOURCE_TYPETYPE);
        if (!typeTypeServers.isEmpty()) names.add(typeTypeServers.get(0));
        for (Instance in : names) {
            if (Thread.currentThread().isInterrupted()) break;
            try {
                boolean typeType = in.source == Track.SOURCE_TYPETYPE;
                JSONObject item = typeType ? typeTypeVideo(in.base, id)
                        : new JSONObject(Http.getString(in.base + "/api/v1/videos/" + id
                                + "?fields=title,author,lengthSeconds", 4000, 6500));
                String title = item.optString("title", "");
                if (title.length() == 0) continue;
                track.title = title;
                track.author = item.optString(typeType ? "uploaderName" : "author", "");
                track.lengthSeconds = item.optInt(typeType ? "duration" : "lengthSeconds", 0);
                track.source = in.source;
                track.instance = in.base;
                markGood(in);
                if (!typeType) {
                    track.thumbSmall = in.base + "/vi/" + id + "/default.jpg";
                    track.thumbLarge = in.base + "/vi/" + id + "/mqdefault.jpg";
                }
                break;
            } catch (IOException e) {
                L.w("Could not load linked track metadata: " + L.describe(e));
            } catch (JSONException e) {
                L.w("Bad linked track metadata: " + L.describe(e));
            }
        }
        return track;
    }

    /**
     * Finds an audio stream URL for the track. The instance that returned the track is
     * tried first, except avoidBase (the one whose stream just failed to play).
     */
    static Resolved resolveAudioUrl(Track track, String avoidBase) throws IOException {
        Instance own = track.instance == null ? null : new Instance(track.source, track.instance);
        List<Instance> order = attemptOrder(own, avoidBase, Track.SOURCE_INVIDIOUS, Track.SOURCE_LEGACY);
        List<Instance> yt2009 = attemptOrder(own, avoidBase, Track.SOURCE_YT2009);
        String profile = Settings.legacyConversion(Http.context());
        if ("auto".equals(profile) && Build.VERSION.SDK_INT < 11 && "armeabi".equals(Build.CPU_ABI)) {
            profile = "mpeg4";
        }
        if ("mpeg4".equals(profile) || "h263".equals(profile)) {
            List<Instance> conversions = attemptOrder(own, avoidBase,
                    Track.SOURCE_YT2009, Track.SOURCE_LEGACY);
            if (!conversions.isEmpty()) {
                Instance in = conversions.get(0);
                String path = in.source == Track.SOURCE_YT2009
                        ? ("h263".equals(profile) ? "/http_3gp_288?v=" : "/http_mpeg4?v=")
                        : "/direct_url?codec=" + profile + "&video_id=";
                try {
                    String url = Http.streamAddress(in.base + path + enc(track.videoId), CONVERSION_TIMEOUT_MS);
                    L.i("Using legacy conversion: " + profile);
                    return new Resolved(legacyMediaUrl(url), in.base, null);
                } catch (IOException e) {
                    L.w("Legacy conversion unavailable: " + L.describe(e));
                }
            }
        }
        order.addAll(yt2009);
        order.addAll(attemptOrder(own, avoidBase, Track.SOURCE_TYPETYPE));
        IOException last = null;
        for (int i = 0; i < order.size(); i++) {
            Instance in = order.get(i);
            try {
                String url;
                if (in.source == Track.SOURCE_INVIDIOUS) {
                    url = audioInvidious(in.base, track.videoId);
                } else if (in.source == Track.SOURCE_YT2009) {
                    url = Http.streamAddress(in.base + "/channel_fh264_getvideo?v=" + enc(track.videoId), 8000);
                } else if (in.source == Track.SOURCE_TYPETYPE) {
                    url = TypeTypeStream.resolve(in.base, track.videoId);
                } else {
                    url = in.base + "/direct_url?video_id=" + track.videoId
                            + "&quality=" + Config.LEGACY_QUALITY;
                }
                String fixed = legacyMediaUrl(rebase(in.base, url));
                url = legacyMediaUrl(url);

                boolean changed = !fixed.equals(url);
                L.i("Audio for " + track.videoId + " from " + in.base
                        + (changed ? " (stream URL moved onto the instance's own address)" : ""));
                return new Resolved(fixed, in.base, changed ? url : null);
            } catch (IOException e) {
                last = e;
                L.w("Audio lookup failed on " + in.base + ": " + L.describe(e));
            } catch (JSONException e) {
                last = new IOException(in.base + ": bad response (" + e.getMessage() + ")");
                L.w("Audio parse failed on " + in.base, e);
            }
        }
        throw last != null ? last : noInstances();
    }

    private static String legacyMediaUrl(String url) {
        return Build.VERSION.SDK_INT < 19 && url.startsWith("https://") ? "http://" + url.substring(8) : url;
    }

    /** Picks the AAC (audio/mp4) format closest to the target bitrate; old MediaPlayers cannot do opus/webm. */
    private static String audioInvidious(String base, String videoId) throws IOException, JSONException {
        String body = Http.getString(base + "/api/v1/videos/" + videoId + "?local=true").trim();
        if (!body.startsWith("{")) {
            throw new IOException(base + ": unexpected response");
        }
        JSONObject o = new JSONObject(body);
        String error = o.optString("error", "");
        if (error.length() > 0) {
            throw new IOException(base + ": " + error);
        }

        // Android < 4.4: the old MediaPlayer breaks on the AAC adaptive streams (it reports
        // "playback completed" at once), so it gets the first combined stream, as in the first version.
        // Android 4.4+: AAC audio-only first, the combined stream as fallback.
        String best = null;
        if (android.os.Build.VERSION.SDK_INT >= 19) {
            best = bestAac(o);
        }
        if (best == null) {
            JSONArray combined = o.optJSONArray("formatStreams");
            if (combined != null && combined.length() > 0) {
                best = combined.getJSONObject(0).optString("url", "");
                L.i("Using the combined stream on " + base);
            }
        }
        if ((best == null || best.length() == 0) && android.os.Build.VERSION.SDK_INT < 19) {
            best = bestAac(o);   // last resort for old devices: nothing else is offered
        }
        if (best == null || best.length() == 0) {
            throw new IOException(base + ": no playable stream");
        }
        return absolute(base, best);
    }

    /** AAC (audio/mp4) adaptive format closest to the target bitrate, or null. */
    private static String bestAac(JSONObject o) {
        JSONArray formats = o.optJSONArray("adaptiveFormats");
        String best = null;
        long bestDiff = Long.MAX_VALUE;
        for (int i = 0; formats != null && i < formats.length(); i++) {
            JSONObject f = formats.optJSONObject(i);
            if (f == null || !f.optString("type", "").startsWith("audio/mp4")) {
                continue;
            }
            String url = f.optString("url", "");
            if (url.length() == 0) {
                continue;
            }
            long diff = Math.abs(f.optLong("bitrate", 0) - Config.AUDIO_TARGET_BITRATE);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = url;
            }
        }
        return best;
    }

    // --------------------------------------------------------------- helpers

    /** Resolves relative and protocol-relative URLs against the instance. */
    static String absolute(String base, String url) {
        if (url.startsWith("//")) {
            return (base.startsWith("https://") ? "https:" : "http:") + url;
        }
        if (url.startsWith("/")) {
            return base + url;
        }
        if (url.startsWith("http://") || url.startsWith("https://")) {
            return url;
        }
        return base + "/" + url;
    }

    /**
     * Invidious builds media links with its internal port (e.g. http://host:3000/videoplayback)
     * although it is only reachable through the address the API was called on (host:80 or a
     * reverse proxy). For links that point at the instance's own host, use the instance's
     * scheme and port instead. Other hosts are left alone.
     */
    static String rebase(String base, String url) {
        try {
            URL instance = new URL(base);
            URL stream = new URL(url);
            if (!instance.getHost().equalsIgnoreCase(stream.getHost())) return url;
            String path = stream.getPath();
            return instance.getProtocol() + "://" + instance.getAuthority()
                    + (path.length() == 0 ? "/" : path)
                    + (stream.getQuery() == null ? "" : "?" + stream.getQuery())
                    + (stream.getRef() == null ? "" : "#" + stream.getRef());
        } catch (MalformedURLException e) {
            return url;
        }
    }

    private static String enc(String s) throws IOException {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static String errorOf(String body) {
        try {
            String e = new JSONObject(body).optString("error", "");
            if (e.length() > 0) {
                return e;
            }
        } catch (JSONException ignored) {
            // not JSON at all
        }
        return "unexpected response";
    }

    /** "3:45", "1:02:03" or plain seconds. Returns 0 if unknown. */
    private static int parseDuration(String s) {
        if (s == null || s.length() == 0) {
            return 0;
        }
        try {
            String[] parts = s.trim().split(":");
            int total = 0;
            for (int i = 0; i < parts.length; i++) {
                total = total * 60 + Integer.parseInt(parts[i].trim());
            }
            return total;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
