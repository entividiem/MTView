package com.ntvdm.iview;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.security.Provider;
import java.security.Security;

/**
 * Android 4.x only offers old CBC-SHA1 cipher suites, which itunes.apple.com no longer
 * accepts. Google Play services ships a newer OpenSSL based security provider (TLS 1.2,
 * AES-GCM, ECDHE) that apps can load - this is what ProviderInstaller.installIfNeeded()
 * from the Play services SDK does. Doing it by reflection needs no library.
 *
 * Needs Google Play services on the device; without it this logs a warning and does nothing.
 */
final class SecurityProviders {
    private static final String GMS_PACKAGE = "com.google.android.gms";
    private static final String GMS_INSTALLER_CLASS =
            "com.google.android.gms.common.security.ProviderInstallerImpl";

    private static boolean done;

    private SecurityProviders() {
    }

    /** Safe to call from several threads; the work happens once. */
    static synchronized void ensureInstalled(Context context) {
        if (done || context == null) {
            return;
        }
        done = true;

        if (Build.VERSION.SDK_INT >= 21) {
            L.i("API " + Build.VERSION.SDK_INT + ": platform TLS is good enough, no provider needed");
            return;
        }

        long start = System.currentTimeMillis();
        try {
            Context gms = context.createPackageContext(GMS_PACKAGE,
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            Class<?> installer = gms.getClassLoader().loadClass(GMS_INSTALLER_CLASS);
            installer.getMethod("insertProvider", Context.class).invoke(null, gms);
            L.i("Google Play services security provider installed in "
                    + (System.currentTimeMillis() - start) + " ms");
        } catch (PackageManager.NameNotFoundException e) {
            L.w("Google Play services is not installed - cannot load a newer TLS provider");
        } catch (Throwable t) {
            L.w("Could not install the Google Play services security provider", t);
        }

        StringBuilder sb = new StringBuilder();
        for (Provider p : Security.getProviders()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(p.getName());
        }
        L.i("Security providers: " + sb);
    }
}
