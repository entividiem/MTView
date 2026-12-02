package com.ntvdm.iview;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;

import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Tiny image loader: background download, in-memory LRU cache, safe for recycled list rows. */
public final class ImageLoader {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService POOL = Executors.newFixedThreadPool(4);

    private static final int MAX_CACHE_BYTES =
            (int) Math.min(Runtime.getRuntime().maxMemory() / 8, 8 * 1024 * 1024);
    private static final LinkedHashMap<String, Bitmap> CACHE =
            new LinkedHashMap<String, Bitmap>(32, 0.75f, true);
    private static int cacheBytes;

    private ImageLoader() {
    }

    static synchronized void clearMemoryCache() {
        CACHE.clear();
        cacheBytes = 0;
    }

    public static void load(String url, ImageView view) {
        load(url, view, true);
    }

    /**
     * @param clearWhileLoading false keeps whatever the view currently shows until the
     *                          new image arrives (used to upgrade a thumbnail to a big cover)
     */
    public static void load(final String url, final ImageView view, boolean clearWhileLoading) {
        view.setTag(url);
        if (url == null) {
            view.setImageDrawable(null);
            return;
        }
        Bitmap cached = getCached(url);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        if (clearWhileLoading) {
            view.setImageDrawable(null);
        }
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                // The row may have been recycled for another URL while we were queued.
                if (!url.equals(view.getTag())) {
                    return;
                }
                final Bitmap result = fetch(url);
                if (result == null) {
                    return;
                }
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (url.equals(view.getTag())) {
                            view.setImageBitmap(result);
                        }
                    }
                });
            }
        });
    }

    /** Downloads an image into the cache without showing it (notification art, next song). */
    public static void prefetch(final String url) {
        if (url == null || getCached(url) != null) {
            return;
        }
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                if (getCached(url) == null) {
                    fetch(url);
                }
            }
        });
    }

    private static final java.util.regex.Pattern VI =
            java.util.regex.Pattern.compile("/vi/([A-Za-z0-9_-]{11})/(\\w+\\.jpg)");
    private static final long DEAD_MS = 5 * 60 * 1000L;
    /** Hosts that did not accept a connection lately: skipped so they cannot stall the list. */
    private static final java.util.HashMap<String, Long> DEAD = new java.util.HashMap<String, Long>();

    private static synchronized boolean isDead(String url) {
        String host = hostOf(url);
        Long until = DEAD.get(host);
        if (until == null) {
            return false;
        }
        if (until < System.currentTimeMillis()) {
            DEAD.remove(host);
            return false;
        }
        return true;
    }

    private static synchronized void markDead(String url) {
        DEAD.put(hostOf(url), System.currentTimeMillis() + DEAD_MS);
    }

    private static String hostOf(String url) {
        int s = url.indexOf("://");
        int e = url.indexOf('/', s + 3);
        return e < 0 ? url.substring(s + 3) : url.substring(s + 3, e);
    }

    /**
     * Download + decode + cache; null if it failed. Runs on a pool thread. Saved thumbnail URLs
     * point at whichever Invidious instance was used back then, and that one may be gone, so if
     * it fails we fall back to YouTube's own image servers (same /vi/ID/name.jpg path).
     */
    private static Bitmap fetch(String url) {
        java.util.ArrayList<String> candidates = new java.util.ArrayList<String>();
        if (!isDead(url)) {
            candidates.add(url);
        }
        java.util.regex.Matcher m = VI.matcher(url);
        if (m.find()) {
            String path = "/vi/" + m.group(1) + "/" + m.group(2);
            candidates.add("https://i.ytimg.com" + path);
            candidates.add("http://i.ytimg.com" + path);
        } else if (candidates.isEmpty()) {
            candidates.add(url);
        }
        for (String candidate : candidates) {
            Bitmap bmp = fetchOne(candidate);
            if (bmp != null) {
                put(url, bmp);   // cached under the original URL so the views find it
                return bmp;
            }
        }
        return null;
    }

    private static Bitmap fetchOne(String url) {
        Bitmap bmp = null;
        try {
            byte[] data = Http.getBytes(url, 6000, 12000);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565; // half the memory of ARGB_8888
            bmp = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        } catch (java.net.SocketTimeoutException e) {
            markDead(url);
            L.w("Image host not reachable, skipping it for a while: " + hostOf(url));
        } catch (java.net.ConnectException e) {
            markDead(url);
            L.w("Image host refused the connection: " + hostOf(url));
        } catch (IOException e) {
            L.w("Image failed: " + url + " -> " + L.describe(e));
        } catch (OutOfMemoryError e) {
            L.w("Image out of memory: " + url);
        }
        if (bmp == null) {
            L.w("Image could not be decoded: " + url);
        }
        return bmp;
    }

    public static synchronized Bitmap getCached(String url) {
        return url == null ? null : CACHE.get(url);
    }

    private static synchronized void put(String url, Bitmap bmp) {
        Bitmap old = CACHE.put(url, bmp);
        if (old != null) {
            cacheBytes -= sizeOf(old);
        }
        cacheBytes += sizeOf(bmp);
        Iterator<Map.Entry<String, Bitmap>> it = CACHE.entrySet().iterator();
        while (cacheBytes > MAX_CACHE_BYTES && it.hasNext()) {
            Map.Entry<String, Bitmap> e = it.next();
            if (e.getValue() == bmp) {
                continue;
            }
            cacheBytes -= sizeOf(e.getValue());
            it.remove();
        }
    }

    private static int sizeOf(Bitmap b) {
        return b.getRowBytes() * b.getHeight();
    }
}
