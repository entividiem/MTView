package com.ntvdm.iview;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import java.util.ArrayList;

/**
 * Invisible helper for Android 6+: asks for the storage permission (needed to save into the
 * MTViews folder), then starts the pending downloads. If the user says no, the songs are saved
 * inside the app's own folder instead.
 */
public class StoragePermissionActivity extends Activity {
    private static final int REQUEST = 77;
    private static ArrayList<Track> pending;

    /** True if the permission has to be asked for first. */
    static boolean needed(Context context) {
        return Build.VERSION.SDK_INT >= 23
                && context.checkCallingOrSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED;
    }

    static void start(Context context, ArrayList<Track> tracks) {
        pending = tracks;
        context.startActivity(new Intent(context, StoragePermissionActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (pending == null || Build.VERSION.SDK_INT < 23) {
            finish();
            return;
        }
        requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        ArrayList<Track> tracks = pending;
        pending = null;
        if (tracks != null) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted) {
                Toast.makeText(this, R.string.storage_denied, Toast.LENGTH_LONG).show();
            }
            Dialogs.reportQueued(this, DownloadService.enqueue(this, tracks));
        }
        finish();
    }
}
