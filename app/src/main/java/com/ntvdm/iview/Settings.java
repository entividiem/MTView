package com.ntvdm.iview;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.preference.PreferenceManager;
import android.util.TypedValue;

/** App settings (SettingsActivity) and the theme switch. */
final class Settings {
    static String legacyConversion(Context context) {
        return context == null ? "auto" : prefs(context).getString("legacy_conversion", "auto");
    }
    static final String KEY_THEME = "theme";
    private static final String KEY_LIGHT = "light_theme";
    static final String KEY_AUTOPLAY = "autoplay";
    static final String KEY_PREBUFFER = "prebuffer_next";
    static final String KEY_NOTIF_PROGRESS = "notification_progress";
    static final String KEY_WIDGET_STYLE = "widget_style";           // regular widget: dark / light
    static final String KEY_WIDGET_HC_STYLE = "widget_style_hc";     // Honeycomb widget: dark / light
    static final String KEY_VISUALIZER = "visualizer";
    static final String KEY_VIZ_STYLE = "viz_style";
    static final String KEY_VIZ_COLOR = "viz_color";
    static final String KEY_VIZ_BARS = "viz_bars";
    static final String KEY_VIZ_FALL = "viz_fall";
    static final String KEY_VIZ_FPS = "viz_fps";
    static final String KEY_SONGS_ONLY = "songs_only";
    static final String KEY_MAX_MINUTES = "max_minutes";
    static final String KEY_SHUFFLE = "shuffle";
    static final String KEY_REPEAT = "repeat";
    static final int REPEAT_ALL = 0;
    static final int REPEAT_ONE = 1;
    static final int REPEAT_OFF = 2;
    static final String KEY_CLEAR_HISTORY = "clear_history";
    static final String KEY_CLEAR_PLAYLISTS = "clear_playlists";
    private static final String KEY_MATERIAL = "material_theme";   // Android 5.0+ only

    private static boolean light;

    private Settings() {
    }

    static boolean isLight() {
        return light;
    }

    private static String string(Context context, String key, String fallback) {
        try {
            return prefs(context).getString(key, fallback);
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    static String vizStyle(Context context) {
        return string(context, KEY_VIZ_STYLE, "bars");
    }

    static String vizColor(Context context) {
        return string(context, KEY_VIZ_COLOR, "accent");
    }

    static int vizBars(Context context) {
        try {
            int n = Integer.parseInt(string(context, KEY_VIZ_BARS, "28"));
            return Math.max(8, Math.min(64, n));
        } catch (NumberFormatException e) {
            return 28;
        }
    }

    static String vizFall(Context context) {
        return string(context, KEY_VIZ_FALL, "normal");
    }

    static String vizFps(Context context) {
        return string(context, KEY_VIZ_FPS, "smooth");
    }

    /** Tapping the visualiser: the next style. Returns the index of the new style. */
    static int nextVizStyle(Context context) {
        String[] values = context.getResources().getStringArray(R.array.viz_style_values);
        String now = vizStyle(context);
        int next = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(now)) {
                next = (i + 1) % values.length;
            }
        }
        try {
            prefs(context).edit().putString(KEY_VIZ_STYLE, values[next]).commit();
        } catch (RuntimeException ignored) {
            // not saved, still shown for now
        }
        return next;
    }

    /** Hide videos that are probably not songs (Shorts, live streams, very long videos). */
    static boolean allowTrack(Context context, Track t) {
        try {
            SharedPreferences p = prefs(context);
            if (!p.getBoolean(KEY_SONGS_ONLY, true)) {
                return true;
            }
            int max;
            try {
                max = Integer.parseInt(p.getString(KEY_MAX_MINUTES, "15"));
            } catch (NumberFormatException e) {
                max = 15;
            }
            if (t.lengthSeconds < 61) {
                return false;   // Shorts, trailers, live streams (length 0)
            }
            return max <= 0 || t.lengthSeconds <= max * 60;
        } catch (RuntimeException e) {
            return true;
        }
    }

    static java.util.List<Track> filterTracks(Context context, java.util.List<Track> in) {
        boolean known = false;
        for (int i = 0; i < in.size(); i++) {
            known |= in.get(i).lengthSeconds > 0;
        }
        if (!known) {
            return in;   // this source gives no durations: nothing to judge by
        }
        java.util.ArrayList<Track> out = new java.util.ArrayList<Track>();
        for (int i = 0; i < in.size(); i++) {
            if (allowTrack(context, in.get(i))) {
                out.add(in.get(i));
            }
        }
        return out;
    }

    static boolean shuffle(Context context) {
        try {
            return prefs(context).getBoolean(KEY_SHUFFLE, false);
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean toggleShuffle(Context context) {
        boolean now = !shuffle(context);
        try {
            prefs(context).edit().putBoolean(KEY_SHUFFLE, now).commit();
        } catch (RuntimeException ignored) {
            // not saved
        }
        return now;
    }

    static int repeat(Context context) {
        try {
            return prefs(context).getInt(KEY_REPEAT, REPEAT_ALL);
        } catch (RuntimeException e) {
            return REPEAT_ALL;
        }
    }

    /** All -> one -> off -> all. Returns the new mode. */
    static int nextRepeat(Context context) {
        int now = (repeat(context) + 1) % 3;
        try {
            prefs(context).edit().putInt(KEY_REPEAT, now).commit();
        } catch (RuntimeException ignored) {
            // not saved
        }
        return now;
    }

    /** The notification shows a progress bar for the song. */
    static boolean notificationProgress(Context context) {
        try {
            return prefs(context).getBoolean(KEY_NOTIF_PROGRESS, true);
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** Search results continue with related songs (default) instead of the next result. */
    static boolean prebufferNext(Context context) {
        // Older media servers can fail when two HTTP streams are active.
        return prefs(context).getBoolean(KEY_PREBUFFER, Build.VERSION.SDK_INT >= 16);
    }

    static boolean autoplay(Context context) {
        try {
            return prefs(context).getBoolean(KEY_AUTOPLAY, true);
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** The widget is shown in its light version. hc: the Honeycomb style widget, else the regular one. */
    static boolean widgetLight(Context context, boolean hc) {
        try {
            return "light".equals(prefs(context).getString(hc ? KEY_WIDGET_HC_STYLE : KEY_WIDGET_STYLE, "dark"));
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean hasMicPermission(Context context) {
        return context.checkCallingOrSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /** Spectrum instead of the thumbnail: switched on in the settings and allowed by the system. */
    static boolean visualizer(Context context) {
        try {
            return prefs(context).getBoolean(KEY_VISUALIZER, false) && hasMicPermission(context);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static SharedPreferences prefs(Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext());
    }

    enum Theme {
        BLACK(R.string.theme_black, R.style.AppThemeBlack, 1, false),
        WHITE(R.string.theme_white, R.style.AppThemeWhite, 1, true),
        HOLO(R.string.theme_holo, R.style.AppTheme, 11, false),
        HOLO_LIGHT(R.string.theme_holo_light, R.style.AppThemeLight, 11, true),
        MATERIAL(R.string.theme_material, R.style.AppThemeMaterial, 21, false),
        MATERIAL_LIGHT(R.string.theme_material_light, R.style.AppThemeMaterialLight, 21, true),
        DEVICE_DEFAULT(R.string.theme_device, R.style.AppThemeDeviceDefault, 9, false),
        DEVICE_DEFAULT_LIGHT(R.string.theme_device_light, R.style.AppThemeDeviceDefaultLight, 9, true);

        final int label;
        final int style;
        final int minApi;
        final boolean light;

        Theme(int label, int style, int minApi, boolean light) {
            this.label = label;
            this.style = style;
            this.minApi = minApi;
            this.light = light;
        }

        boolean supported() {
            return Build.VERSION.SDK_INT >= minApi;
        }
    }

    static Theme selectedTheme(Context context) {
        try {
            SharedPreferences p = prefs(context);
            String selection = p.getString(KEY_THEME, null);
            for (Theme theme : Theme.values()) {
                if (theme.name().equals(selection) && theme.supported()) return theme;
            }
            boolean oldLight = p.getBoolean(KEY_LIGHT, false);
            if (Theme.MATERIAL.supported() && p.getBoolean(KEY_MATERIAL, false)) {
                return oldLight ? Theme.MATERIAL_LIGHT : Theme.MATERIAL;
            }
            return defaultTheme(oldLight);
        } catch (RuntimeException e) {
            return defaultTheme(false);
        }
    }

    private static Theme defaultTheme(boolean light) {
        if (Theme.HOLO.supported()) return light ? Theme.HOLO_LIGHT : Theme.HOLO;
        return light ? Theme.WHITE : Theme.BLACK;
    }

    /** Apply before the activity inflates its views. */
    static int apply(Activity activity) {
        Theme theme = selectedTheme(activity);
        light = theme.light;
        activity.setTheme(theme.style);
        if (Build.VERSION.SDK_INT < 14 && (theme == Theme.DEVICE_DEFAULT || theme == Theme.DEVICE_DEFAULT_LIGHT)) {
            String suffix = theme.light ? ".Light" : "";
            int platform = activity.getResources().getIdentifier("Theme.DeviceDefault" + suffix, "style", "android");
            if (platform == 0) {
                platform = activity.getResources().getIdentifier("SEMCTheme" + suffix, "style", "android");
            }
            if (platform != 0) activity.getTheme().applyStyle(platform, true);
        }
        return theme.ordinal();
    }

    /** Restarts the screen when the theme was changed in settings. */
    static void restartIfChanged(Activity activity, int appliedTheme) {
        Theme now = selectedTheme(activity);
        if (now.ordinal() == appliedTheme) return;
        light = now.light;
        // Not recreate(): it restores the old window state into the new theme, and Holo's
        // ActionBarView state cannot be restored into Material's Toolbar (crash on Android 5+).
        Intent again = activity.getIntent();
        activity.finish();
        activity.startActivity(again);
        activity.overridePendingTransition(0, 0);
    }

    /** A color of the current theme (R.attr.ivMuted and friends). */
    static int color(Context context, int attr) {
        TypedValue value = new TypedValue();
        context.getTheme().resolveAttribute(attr, value, true);
        return value.data;
    }
}
