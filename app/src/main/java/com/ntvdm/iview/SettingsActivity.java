package com.ntvdm.iview;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Bundle;
import android.preference.CheckBoxPreference;
import android.preference.Preference;
import android.preference.PreferenceActivity;
import android.preference.ListPreference;

import java.util.ArrayList;
import android.widget.Toast;

/** More settings can simply be added to res/xml/settings.xml. */
public class SettingsActivity extends PreferenceActivity
        implements SharedPreferences.OnSharedPreferenceChangeListener {
    private int appliedTheme;

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        appliedTheme = Settings.apply(this);
        // No saved state on purpose: PreferenceActivity restores it by itself (bypassing
        // onRestoreInstanceState), and state saved under the other theme crashes on Android 5+.
        super.onCreate(null);
        setTitle(R.string.settings_title);
        addPreferencesFromResource(R.xml.settings);
        ((CheckBoxPreference) findPreference(Settings.KEY_PREBUFFER)).setChecked(Settings.prebufferNext(this));
        bindClear(Settings.KEY_CLEAR_HISTORY, R.string.clear_history_confirm, R.string.history_cleared, true);
        bindClear(Settings.KEY_CLEAR_PLAYLISTS, R.string.clear_playlists_confirm, R.string.playlists_cleared, false);
        findPreference("show_instances").setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
            @Override public boolean onPreferenceClick(Preference preference) {
                showInstances();
                return true;
            }
        });
        findPreference("clear_cache").setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
            @Override public boolean onPreferenceClick(Preference preference) {
                clearCache();
                return true;
            }
        });
        configureThemePicker();
    }

    private void configureThemePicker() {
        ListPreference picker = (ListPreference) findPreference(Settings.KEY_THEME);
        ArrayList<CharSequence> labels = new ArrayList<CharSequence>();
        ArrayList<CharSequence> values = new ArrayList<CharSequence>();
        for (Settings.Theme theme : Settings.Theme.values()) {
            if (theme.supported()) {
                labels.add(getText(theme.label));
                values.add(theme.name());
            }
        }
        picker.setEntries(labels.toArray(new CharSequence[labels.size()]));
        picker.setEntryValues(values.toArray(new CharSequence[values.size()]));
        Settings.Theme selected = Settings.selectedTheme(this);
        picker.setValue(selected.name());
        picker.setSummary(selected.label);
    }

    private void showInstances() {
        Http.init(getApplicationContext());
        Tasks.run(new AsyncTask<Void, Void, String>() {
            @Override protected String doInBackground(Void... args) {
                return YtApi.instanceList();
            }

            @Override protected void onPostExecute(String result) {
                if (isFinishing()) return;
                new AlertDialog.Builder(SettingsActivity.this)
                        .setTitle(R.string.show_instances)
                        .setMessage(result.length() == 0 ? getString(R.string.no_instances) : result)
                        .setPositiveButton(android.R.string.ok, null).show();
            }
        });
    }

    private void clearCache() {
        ImageLoader.clearMemoryCache();
        Tasks.run(new AsyncTask<Void, Void, Void>() {
            @Override protected Void doInBackground(Void... args) {
                DownloadService.clearUnusedDownloadFiles(getApplicationContext());
                return null;
            }

            @Override protected void onPostExecute(Void result) {
                if (!isFinishing()) Toast.makeText(SettingsActivity.this, R.string.cache_cleared, Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** Without the permission the visualiser cannot work: switch it off again. */
    @Override
    @SuppressWarnings("deprecation")
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (!Settings.hasMicPermission(this)) {
            ((CheckBoxPreference) findPreference(Settings.KEY_VISUALIZER)).setChecked(false);
            Toast.makeText(this, R.string.visualizer_denied, Toast.LENGTH_SHORT).show();
        }
    }

    /** A preference that asks "are you sure?" and then wipes the history or all playlists. */
    @SuppressWarnings("deprecation")
    private void bindClear(String key, final int confirmRes, final int doneRes, final boolean history) {
        findPreference(key).setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
            @Override
            public boolean onPreferenceClick(Preference preference) {
                new AlertDialog.Builder(SettingsActivity.this)
                        .setMessage(confirmRes)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                if (history) {
                                    HistoryStore.init(SettingsActivity.this);
                                    HistoryStore.clear();
                                } else {
                                    PlaylistStore.init(SettingsActivity.this);
                                    PlaylistStore.clearAll();
                                }
                                Toast.makeText(SettingsActivity.this, doneRes, Toast.LENGTH_SHORT).show();
                            }
                        })
                        .show();
                return true;
            }
        });
    }

    /** The saved window state may come from the other theme (Holo vs Material action bar): ignore it then. */
    @Override
    protected void onRestoreInstanceState(Bundle savedInstanceState) {
        try {
            super.onRestoreInstanceState(savedInstanceState);
        } catch (ClassCastException ignored) {
            // saved under a different theme
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onResume() {
        super.onResume();
        getPreferenceScreen().getSharedPreferences().registerOnSharedPreferenceChangeListener(this);
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onPause() {
        getPreferenceScreen().getSharedPreferences().unregisterOnSharedPreferenceChangeListener(this);
        super.onPause();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        if (Settings.KEY_PREBUFFER.equals(key)) {
            PlaybackService playback = PlaybackService.get();
            if (playback != null) playback.prebufferSettingChanged();
        }
        if (Settings.KEY_VISUALIZER.equals(key) && prefs.getBoolean(key, false)
                && !Settings.hasMicPermission(this) && Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[] {android.Manifest.permission.RECORD_AUDIO}, 1);
        }
        if (Settings.KEY_WIDGET_STYLE.equals(key) || Settings.KEY_WIDGET_HC_STYLE.equals(key)) {
            PlayerWidget.refresh(getApplicationContext());
        }
        if (Settings.KEY_THEME.equals(key)) {
            Settings.restartIfChanged(this, appliedTheme);
        }
    }
}
