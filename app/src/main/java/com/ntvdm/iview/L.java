package com.ntvdm.iview;

import android.util.Log;

/** Logging helper. Filter logcat by tag "iView". */
final class L {
    static final String TAG = "iView";

    private L() {
    }

    static void d(String msg) {
        Log.d(TAG, msg);
    }

    static void i(String msg) {
        Log.i(TAG, msg);
    }

    static void w(String msg) {
        Log.w(TAG, msg);
    }

    static void w(String msg, Throwable t) {
        Log.w(TAG, msg, t);
    }

    static void e(String msg, Throwable t) {
        Log.e(TAG, msg, t);
    }

    /** "SSLHandshakeException: msg <- caused by: IOException: msg" - short, for the screen. */
    static String describe(Throwable t) {
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        while (t != null && depth < 4) {
            if (depth > 0) {
                sb.append(" <- ");
            }
            sb.append(t.getClass().getSimpleName());
            if (t.getMessage() != null) {
                sb.append(": ").append(t.getMessage());
            }
            t = t.getCause();
            depth++;
        }
        return sb.toString();
    }
}
