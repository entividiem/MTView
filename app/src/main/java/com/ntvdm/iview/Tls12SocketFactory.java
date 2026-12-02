package com.ntvdm.iview;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.security.NoSuchAlgorithmException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Android 4.1 - 4.4 (API 16-20) support TLS 1.1/1.2 but leave them disabled on client
 * sockets. itunes.apple.com refuses anything older, so the handshake fails. This factory
 * switches the protocols on for every socket it creates.
 */
final class Tls12SocketFactory extends SSLSocketFactory {
    private static final String[] PREFERRED = {"TLSv1.2", "TLSv1.1", "TLSv1"};

    /** Accepts any certificate chain; only used when Config.TRUST_ALL_CERTS is set. */
    private static final TrustManager[] TRUST_ALL = new TrustManager[]{
            new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }
    };

    private final SSLSocketFactory delegate;

    private Tls12SocketFactory(SSLSocketFactory delegate) {
        this.delegate = delegate;
    }

    /** Returns null (and logs why) if the platform cannot provide it. */
    static SSLSocketFactory create() {
        try {
            SSLContext ctx;
            try {
                ctx = SSLContext.getInstance("TLSv1.2");
            } catch (NoSuchAlgorithmException e) {
                L.w("SSLContext TLSv1.2 not available, falling back to TLS");
                ctx = SSLContext.getInstance("TLS");
            }
            ctx.init(null, Config.TRUST_ALL_CERTS ? TRUST_ALL : null, null);
            return new Tls12SocketFactory(ctx.getSocketFactory());
        } catch (Exception e) {
            L.w("Could not create TLS 1.2 socket factory", e);
            return null;
        }
    }

    private Socket patch(Socket socket) {
        if (socket instanceof SSLSocket) {
            SSLSocket ssl = (SSLSocket) socket;
            List<String> supported = Arrays.asList(ssl.getSupportedProtocols());
            List<String> enable = new ArrayList<String>();
            for (String p : PREFERRED) {
                if (supported.contains(p)) {
                    enable.add(p);
                }
            }
            if (!enable.isEmpty()) {
                ssl.setEnabledProtocols(enable.toArray(new String[enable.size()]));
            }
            // The widened list is only for old platform crypto. A modern provider (Play
            // services) already has good defaults, including AES-GCM.
            String[] suites = ssl.getSupportedCipherSuites();
            if (!Arrays.asList(suites).contains("TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256")) {
                ssl.setEnabledCipherSuites(broadCiphers(suites));
            }
        }
        return socket;
    }

    /**
     * Everything the platform supports except the clearly broken suites (NULL, anonymous,
     * export, single DES). Old Android hides some usable suites from the default list.
     */
    static String[] broadCiphers(String[] supported) {
        List<String> out = new ArrayList<String>();
        for (String c : supported) {
            String u = c.toUpperCase(Locale.US);
            if (u.contains("_NULL_") || u.contains("_ANON_") || u.contains("EXPORT")
                    || u.contains("_WITH_DES_CBC_")) {
                continue;
            }
            out.add(c);
        }
        return out.toArray(new String[out.size()]);
    }

    @Override
    public String[] getDefaultCipherSuites() {
        return delegate.getDefaultCipherSuites();
    }

    @Override
    public String[] getSupportedCipherSuites() {
        return delegate.getSupportedCipherSuites();
    }

    @Override
    public Socket createSocket() throws IOException {
        return patch(delegate.createSocket());
    }

    @Override
    public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
        return patch(delegate.createSocket(s, host, port, autoClose));
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        return patch(delegate.createSocket(host, port));
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
        return patch(delegate.createSocket(host, port, localHost, localPort));
    }

    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
        return patch(delegate.createSocket(host, port));
    }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
            throws IOException {
        return patch(delegate.createSocket(address, port, localAddress, localPort));
    }
}
