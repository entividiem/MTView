package com.ntvdm.iview;

import android.content.Context;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.List;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** Minimal HttpURLConnection helpers (API 9 compatible, no dependencies). */
final class Http {
    /**
     * Enable TLS 1.1/1.2 on API 16-20, where it is off by default (see Tls12SocketFactory).
     * Set to false if your device/ROM already has this fixed.
     */
    static final boolean TLS_COMPAT = true;

    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final String USER_AGENT = "iView/1.0 (Android)";

    private static final HostnameVerifier ALLOW_ALL_HOSTS = new HostnameVerifier() {
        @Override
        public boolean verify(String hostname, SSLSession session) {
            return true;
        }
    };

    /** Hosts that did not accept a connection recently; skipped so retries move on quickly. */
    private static final java.util.HashMap<String, Long> DEAD = new java.util.HashMap<String, Long>();
    private static final long DEAD_MS = 3 * 60 * 1000L;
    private static final long NETWORK_OK_MS = 5 * 60 * 1000L;
    private static long lastSuccess;

    private static String hostOf(String url) {
        int s = url.indexOf("://");
        int e = url.indexOf('/', s + 3);
        return e < 0 ? url.substring(s + 3) : url.substring(s + 3, e);
    }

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

    private static synchronized void succeeded() {
        lastSuccess = System.currentTimeMillis();
    }

    /** Only blame the host if the network itself worked lately (otherwise we are just offline). */
    private static synchronized void noteConnectFailure(String url) {
        long now = System.currentTimeMillis();
        if (now - lastSuccess < NETWORK_OK_MS) {
            DEAD.put(hostOf(url), now + DEAD_MS);
            L.w("Skipping " + hostOf(url) + " for a few minutes, it does not accept connections");
        }
    }

    private static SSLSocketFactory compatFactory;
    private static boolean compatFactoryTried;
    private static Context appContext;

    private Http() {
    }

    /**
     * Call once from the first activity. Loads the newer TLS provider and logs diagnostics
     * in the background; the first request waits for it if it is still running.
     */
    static synchronized void init(Context context) {
        if (appContext != null) {
            return;   // already done (the service calls this too, e.g. after a start from the widget)
        }
        appContext = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                SecurityProviders.ensureInstalled(appContext);
                logEnvironment();
            }
        }, "iView-tls-init").start();
    }

    /** Application context set by init(); null before the first screen or the service started. */
    static Context context() {
        return appContext;
    }

    /** One-time diagnostics for logcat (tag "iView"). */
    static void logEnvironment() {
        L.i("Device: " + Build.MANUFACTURER + " " + Build.MODEL
                + ", Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        L.i("TLS_COMPAT=" + TLS_COMPAT + ", applies to API 16-20");
        try {
            SSLContext ctx = SSLContext.getInstance("TLSv1.2");
            ctx.init(null, null, null);
            SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket();
            List<String> ciphers = Arrays.asList(s.getSupportedCipherSuites());
            L.i("TLSv1.2 provider: " + ctx.getProvider().getName() + " " + ctx.getProvider().getVersion());
            L.i("SSL supported protocols: " + Arrays.toString(s.getSupportedProtocols()));
            L.i("SSL enabled by default:  " + Arrays.toString(s.getEnabledProtocols()));
            L.i("AES-GCM suites available: " + ciphers.contains("TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"));
            s.close();
        } catch (Exception e) {
            L.w("Could not inspect SSL protocols", e);
        }
    }

    private static synchronized SSLSocketFactory getCompatFactory() {
        if (!compatFactoryTried) {
            compatFactoryTried = true;
            SecurityProviders.ensureInstalled(appContext);   // no-op if init() already did it
            compatFactory = Tls12SocketFactory.create();
            L.i("TLS compat socket factory: " + (compatFactory != null ? "created" : "FAILED"));
        }
        return compatFactory;
    }

    static HttpURLConnection open(String address, int connectMs, int readMs) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
        if (conn instanceof HttpsURLConnection) {
            HttpsURLConnection https = (HttpsURLConnection) conn;
            boolean oldTls = TLS_COMPAT && Build.VERSION.SDK_INT >= 16 && Build.VERSION.SDK_INT < 21;
            if (oldTls || Config.TRUST_ALL_CERTS) {
                SSLSocketFactory factory = getCompatFactory();
                if (factory != null) {
                    https.setSSLSocketFactory(factory);
                }
            }
            if (Config.TRUST_ALL_CERTS) {
                https.setHostnameVerifier(ALLOW_ALL_HOSTS);
            }
        }
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        return conn;
    }

    private static void checkOk(HttpURLConnection conn, String address) throws IOException {
        int code = conn.getResponseCode();
        L.d("HTTP " + code + " " + conn.getResponseMessage() + " <- " + address);
        if (code != HttpURLConnection.HTTP_OK) {
            throw new IOException("HTTP " + code + " " + conn.getResponseMessage());
        }
    }

    private static long copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
            total += n;
        }
        return total;
    }

    static byte[] getBytes(String address) throws IOException {
        return getBytes(address, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
    }

    static byte[] getBytes(String address, int connectMs, int readMs) throws IOException {
        long start = System.currentTimeMillis();
        if (isDead(address)) {
            throw new IOException("Host skipped, it did not accept connections a moment ago: "
                    + hostOf(address));
        }
        L.d("GET " + address);
        HttpURLConnection conn = null;
        try {
            conn = open(address, connectMs, readMs);
            checkOk(conn, address);
            InputStream in = conn.getInputStream();
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                copy(in, out);
                byte[] data = out.toByteArray();
                succeeded();
                L.d("GET ok: " + data.length + " bytes in "
                        + (System.currentTimeMillis() - start) + " ms");
                return data;
            } finally {
                in.close();
            }
        } catch (java.net.SocketTimeoutException e) {
            // read timeouts also land here; only a failure to connect marks the host dead
            if (String.valueOf(e.getMessage()).startsWith("failed to connect")) {
                noteConnectFailure(address);
            }
            L.w("GET failed after " + (System.currentTimeMillis() - start) + " ms: " + address, e);
            throw e;
        } catch (java.net.ConnectException e) {
            noteConnectFailure(address);
            L.w("GET failed after " + (System.currentTimeMillis() - start) + " ms: " + address, e);
            throw e;
        } catch (IOException e) {
            L.w("GET failed after " + (System.currentTimeMillis() - start) + " ms: " + address, e);
            throw e;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    static String getString(String address) throws IOException {
        return new String(getBytes(address), "UTF-8");
    }

    /** Same as getString() with custom timeouts (used for the instance list, which must not stall a search). */
    static String getString(String address, int connectMs, int readMs) throws IOException {
        return new String(getBytes(address, connectMs, readMs), "UTF-8");
    }

    /** Receives download progress; return false to abort. total is -1 if the server did not say. */
    /** Resolves a conversion endpoint without buffering its media body. */
    static String streamAddress(String address, int readTimeout) throws IOException {
        HttpURLConnection connection = open(address, CONNECT_TIMEOUT_MS, readTimeout);
        try {
            connection.setInstanceFollowRedirects(false);
            int status = connection.getResponseCode();
            String location = connection.getHeaderField("Location");
            if (status >= 300 && status < 400 && location != null) {
                URL target = new URL(connection.getURL(), location);
                String scheme = target.getProtocol();
                if ("http".equals(scheme) || "https".equals(scheme)) return target.toString();
                throw new IOException("Unsupported stream redirect");
            }
            if (status == HttpURLConnection.HTTP_OK) {
                String type = connection.getContentType();
                if (type == null || type.startsWith("audio/") || type.startsWith("video/")
                        || type.startsWith("application/octet-stream")) {
                    return address;
                }
            }
            throw new IOException("No media at stream endpoint (HTTP " + status + ")");
        } finally {
            connection.disconnect();
        }
    }

    interface Progress {
        boolean onProgress(long done, long total);
    }

    /** Saves the response body to dest (overwritten) and returns its content type (may be null). Long read timeout, no compression. */
    static String download(String address, java.io.File dest, Progress progress) throws IOException {
        long start = System.currentTimeMillis();
        L.d("DOWNLOAD " + address);
        HttpURLConnection conn = null;
        try {
            conn = open(address, CONNECT_TIMEOUT_MS, 30000);
            conn.setRequestProperty("Accept-Encoding", "identity");
            checkOk(conn, address);
            long total = conn.getContentLength();
            String type = conn.getContentType();
            if (type != null && type.indexOf(';') > 0) {
                type = type.substring(0, type.indexOf(';'));
            }
            InputStream in = conn.getInputStream();
            java.io.FileOutputStream out = new java.io.FileOutputStream(dest);
            try {
                byte[] buf = new byte[16384];
                long done = 0;
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    done += n;
                    if (progress != null && !progress.onProgress(done, total)) {
                        throw new IOException("cancelled");
                    }
                }
                if (total > 0 && done < total) {
                    throw new IOException("connection closed early (" + done + " of " + total + " bytes)");
                }
                L.d("DOWNLOAD ok: " + done + " bytes in " + (System.currentTimeMillis() - start) + " ms");
                return type;
            } finally {
                try {
                    out.close();
                } finally {
                    in.close();
                }
            }
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
