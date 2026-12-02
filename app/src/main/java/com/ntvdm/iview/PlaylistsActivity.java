package com.ntvdm.iview;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.content.pm.PackageManager;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Bundle;
import android.net.Uri;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * List of the user's playlists. Tap opens one, long-press renames, deletes or (for playlists
 * imported from YouTube) updates it. "Import from YouTube" takes a link / playlist id or searches.
 */
public class PlaylistsActivity extends Activity {
    private int appliedTheme;

    private PlaylistAdapter adapter;
    private MiniPlayer miniPlayer;
    private ProgressDialog busyDialog;
    private AsyncTask<?, ?, ?> runningTask;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        appliedTheme = Settings.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_playlists);
        setTitle(R.string.playlists_title);
        PlaylistStore.init(this);
        miniPlayer = new MiniPlayer(this);

        ListView listView = (ListView) findViewById(R.id.playlist_list);
        listView.setEmptyView(findViewById(R.id.playlists_empty));
        adapter = new PlaylistAdapter();
        listView.setAdapter(adapter);

        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Intent intent = new Intent(PlaylistsActivity.this, PlaylistActivity.class);
                if (adapter.isDownloadsRow(position)) {
                    intent.putExtra(PlaylistActivity.EXTRA_DOWNLOADS, true);
                } else {
                    intent.putExtra(PlaylistActivity.EXTRA_NAME, adapter.getItem(position).name);
                }
                startActivity(intent);
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                if (adapter.isDownloadsRow(position)) {
                    confirmRemoveDownloads();
                } else {
                    showManageDialog(adapter.getItem(position));
                }
                return true;
            }
        });

        findViewById(R.id.new_playlist_button).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Dialogs.promptName(PlaylistsActivity.this, R.string.new_playlist, "",
                        new Dialogs.NameCallback() {
                            @Override
                            public void onName(String name) {
                                if (PlaylistStore.find(name) != null) {
                                    toastNameTaken();
                                    return;
                                }
                                PlaylistStore.create(name);
                                adapter.reload();
                            }
                        });
            }
        });

        findViewById(R.id.settings_button).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(PlaylistsActivity.this, SettingsActivity.class));
            }
        });

        findViewById(R.id.import_button).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showImportChoice();
            }
        });
    }

    private void promptImportText() {
        Dialogs.promptText(this, R.string.import_title, R.string.import_hint, "",
                new Dialogs.NameCallback() {
                    @Override
                    public void onName(String text) {
                        onImportText(text);
                    }
                });
    }

    /** Offers the .m3u files in the MTViews folder next to the YouTube import; without any it goes straight to the text box. */
    private void showImportChoice() {
        final List<File> files = M3uFile.findFiles();
        String[] items = new String[files.size() + 2];
        items[0] = getString(R.string.import_title);
        items[1] = getString(R.string.import_takeout);
        for (int i = 0; i < files.size(); i++) {
            items[i + 2] = files.get(i).getName();
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.import_choose)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            promptImportText();
                        } else if (which == 1) {
                            chooseTakeout();
                        } else {
                            importM3u(files.get(which - 2));
                        }
                    }
                })
                .show();
    }

    private static final int REQUEST_TAKEOUT = 8;

    private void chooseTakeout() {
        new AlertDialog.Builder(this).setTitle(R.string.import_takeout)
                .setItems(new String[] {getString(R.string.takeout_select_file), getString(R.string.takeout_enter_path)},
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface dialog, int which) {
                                if (which == 0) {
                                    try {
                                        startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT)
                                                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQUEST_TAKEOUT);
                                        return;
                                    } catch (ActivityNotFoundException ignored) {
                                        // Some Gingerbread installs do not have a document picker.
                                    }
                                }
                                promptTakeoutPath();
                            }
                        }).show();
    }

    private void promptTakeoutPath() {
        DownloadStore.init(this);
        Dialogs.promptText(this, R.string.import_takeout, R.string.takeout_path_hint, "",
                new Dialogs.NameCallback() {
                    @Override public void onName(String text) {
                        File path = new File(text);
                        if (!path.isAbsolute()) path = new File(DownloadStore.targetDir(), text);
                        importTakeout(null, path);
                    }
                });
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_TAKEOUT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importTakeout(data.getData(), null);
        }
    }

    private String takeoutDisplayName(Uri uri) {
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst() && cursor.getColumnCount() > 0) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (RuntimeException ignored) {
            // Some older pickers do not provide metadata.
        } finally {
            if (cursor != null) cursor.close();
        }
        String segment = uri.getLastPathSegment();
        return segment == null || segment.isEmpty() ? "YouTube playlist.csv" : segment;
    }

    private void importTakeout(final Uri uri, final File path) {
        AsyncTask<Void, Void, List<TakeoutImport.Playlist>> task =
                new AsyncTask<Void, Void, List<TakeoutImport.Playlist>>() {
                    private String error;

                    @Override protected List<TakeoutImport.Playlist> doInBackground(Void... args) {
                        try {
                            String name = path != null ? path.getName() : takeoutDisplayName(uri);
                            InputStream input = path != null ? new FileInputStream(path)
                                    : getContentResolver().openInputStream(uri);
                            if (input == null) throw new IOException(getString(R.string.takeout_unreadable));
                            return TakeoutImport.read(input, name, getCacheDir());
                        } catch (IOException | RuntimeException e) {
                            error = L.describe(e);
                            return null;
                        }
                    }

                    @Override protected void onPostExecute(List<TakeoutImport.Playlist> playlists) {
                        dismissBusy();
                        if (isFinishing()) return;
                        if (playlists == null) {
                            showError(error);
                        } else if (playlists.isEmpty()) {
                            Toast.makeText(PlaylistsActivity.this, R.string.takeout_empty, Toast.LENGTH_LONG).show();
                        } else {
                            int count = 0;
                            for (TakeoutImport.Playlist list : playlists) {
                                if ("Liked Music".equalsIgnoreCase(list.name.trim())) {
                                    count += Favourites.merge(PlaylistsActivity.this, list.tracks);
                                } else {
                                    count += PlaylistStore.importPlaylist(list.name, null, list.tracks).tracks.size();
                                }
                            }
                            adapter.reload();
                            Toast.makeText(PlaylistsActivity.this,
                                    getString(R.string.takeout_imported, playlists.size(), count),
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                };
        showBusy(R.string.import_loading, task);
        Tasks.run(task);
    }

    private void importM3u(File file) {
        try {
            M3uFile.Parsed parsed = M3uFile.parse(file);
            if (parsed.tracks.isEmpty()) {
                Toast.makeText(this, getString(R.string.import_m3u_none, file.getName()),
                        Toast.LENGTH_LONG).show();
                return;
            }
            PlaylistStore.Playlist p = PlaylistStore.importPlaylist(parsed.name, null, parsed.tracks);
            adapter.reload();
            Toast.makeText(this, getString(R.string.import_done, p.name, p.tracks.size()),
                    Toast.LENGTH_LONG).show();
        } catch (IOException e) {
            Toast.makeText(this, getString(R.string.import_failed, String.valueOf(e.getMessage())),
                    Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------ M3U export

    private static final int REQUEST_EXPORT = 7;
    private PlaylistStore.Playlist pendingExport;

    private void exportM3u(PlaylistStore.Playlist playlist) {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingExport = playlist;
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    REQUEST_EXPORT);
            return;
        }
        doExport(playlist);
    }

    private void doExport(PlaylistStore.Playlist playlist) {
        try {
            File f = M3uFile.export(playlist);
            Toast.makeText(this, getString(R.string.export_done, f.getAbsolutePath()),
                    Toast.LENGTH_LONG).show();
        } catch (IOException e) {
            Toast.makeText(this, getString(R.string.export_failed, String.valueOf(e.getMessage())),
                    Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode == REQUEST_EXPORT && pendingExport != null) {
            PlaylistStore.Playlist p = pendingExport;
            pendingExport = null;
            doExport(p);   // falls back to the app folder if the permission was denied
        }
    }

    @Override
    protected void onDestroy() {
        if (runningTask != null) {
            runningTask.cancel(true);
        }
        dismissBusy();
        super.onDestroy();
    }

    @Override
    protected void onStart() {
        super.onStart();
        miniPlayer.start();
    }

    @Override
    protected void onStop() {
        miniPlayer.stop();
        super.onStop();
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
    protected void onResume() {
        super.onResume();
        Settings.restartIfChanged(this, appliedTheme);
        adapter.reload();   // track counts change while a playlist is open
    }

    private void toastNameTaken() {
        Toast.makeText(this, R.string.name_taken, Toast.LENGTH_SHORT).show();
    }

    private void showManageDialog(final PlaylistStore.Playlist playlist) {
        final boolean fromYouTube = playlist.ytId != null;
        final int[] actions = fromYouTube ? new int[]{0, 1, 2, 3, 4} : new int[]{0, 1, 3, 4};
        String[] items = new String[actions.length];
        for (int i = 0; i < actions.length; i++) {
            switch (actions[i]) {
                case 0:
                    items[i] = getString(R.string.rename);
                    break;
                case 1:
                    items[i] = getString(R.string.delete);
                    break;
                case 2:
                    items[i] = getString(R.string.update_from_youtube);
                    break;
                case 3:
                    items[i] = getString(R.string.download_all);
                    break;
                default:
                    items[i] = getString(R.string.export_m3u);
                    break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(playlist.name)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        switch (actions[which]) {
                            case 0:
                                rename(playlist);
                                break;
                            case 1:
                                confirmDelete(playlist);
                                break;
                            case 2:
                                startImport(playlist.ytId);   // adds the songs that are new on YouTube
                                break;
                            case 3:
                                Dialogs.download(PlaylistsActivity.this,
                                        new ArrayList<Track>(playlist.tracks));
                                break;
                            default:
                                exportM3u(playlist);
                                break;
                        }
                    }
                })
                .show();
    }

    private void confirmRemoveDownloads() {
        new AlertDialog.Builder(this)
                .setMessage(R.string.remove_all_downloads)
                .setPositiveButton(R.string.delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        DownloadStore.removeAll();
                        adapter.reload();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void rename(final PlaylistStore.Playlist playlist) {
        Dialogs.promptName(this, R.string.rename, playlist.name, new Dialogs.NameCallback() {
            @Override
            public void onName(String name) {
                if (!PlaylistStore.rename(playlist, name)) {
                    toastNameTaken();
                }
                adapter.reload();
            }
        });
    }

    private void confirmDelete(final PlaylistStore.Playlist playlist) {
        new AlertDialog.Builder(this)
                .setMessage(getString(R.string.delete_confirm, playlist.name))
                .setPositiveButton(R.string.delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        PlaylistStore.delete(playlist);
                        adapter.reload();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ------------------------------------------------------------ YouTube import

    private void onImportText(String text) {
        if (M3uFile.isM3uName(text)) {
            File f = new File(text.trim());
            if (!f.isAbsolute()) {
                f = new File(DownloadStore.targetDir(), text.trim());
            }
            if (f.isFile()) {
                importM3u(f);
            } else {
                Toast.makeText(this, getString(R.string.import_file_missing, text.trim()),
                        Toast.LENGTH_LONG).show();
            }
            return;
        }
        String id = YtApi.parsePlaylistId(text);
        if (id != null) {
            startImport(id);
        } else if (text.indexOf("://") >= 0 || text.toLowerCase(Locale.US).indexOf("youtu") >= 0) {
            Toast.makeText(this, R.string.import_no_list, Toast.LENGTH_LONG).show();
        } else {
            PlaylistSearchTask task = new PlaylistSearchTask(text);
            showBusy(R.string.import_searching, task);
            Tasks.run(task);
        }
    }

    private void startImport(String youTubeId) {
        ImportTask task = new ImportTask(youTubeId);
        showBusy(R.string.import_loading, task);
        Tasks.run(task);
    }

    private void showBusy(int messageRes, final AsyncTask<?, ?, ?> task) {
        dismissBusy();
        runningTask = task;
        busyDialog = ProgressDialog.show(this, null, getString(messageRes), true, true,
                new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface dialog) {
                        task.cancel(true);
                    }
                });
    }

    private void dismissBusy() {
        runningTask = null;
        if (busyDialog != null) {
            try {
                busyDialog.dismiss();
            } catch (IllegalArgumentException ignored) {
                // window already gone
            }
            busyDialog = null;
        }
    }

    private void showError(String detail) {
        new AlertDialog.Builder(this)
                .setMessage(getString(R.string.import_failed, detail))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private PlaylistStore.Playlist findByYouTubeId(String id) {
        List<PlaylistStore.Playlist> all = PlaylistStore.all();
        for (int i = 0; i < all.size(); i++) {
            if (id.equals(all.get(i).ytId)) {
                return all.get(i);
            }
        }
        return null;
    }

    /** New local playlist, or - if this YouTube playlist was imported before - only its new songs. */
    private void finishImport(YtApi.RemotePlaylist remote) {
        PlaylistStore.Playlist existing = findByYouTubeId(remote.id);
        if (existing != null) {
            int added = PlaylistStore.mergeNew(existing, remote.tracks);
            Toast.makeText(this, added > 0
                    ? getString(R.string.import_updated, added, existing.name)
                    : getString(R.string.import_uptodate, existing.name), Toast.LENGTH_LONG).show();
        } else {
            PlaylistStore.Playlist p = PlaylistStore.importPlaylist(remote.title, remote.id, remote.tracks);
            Toast.makeText(this, getString(R.string.import_done, p.name, p.tracks.size()),
                    Toast.LENGTH_LONG).show();
        }
        adapter.reload();
    }

    private void showSearchResults(final List<YtApi.PlaylistInfo> found) {
        String[] items = new String[found.size()];
        for (int i = 0; i < items.length; i++) {
            YtApi.PlaylistInfo p = found.get(i);
            items[i] = getString(R.string.playlist_hit, p.title, p.count, p.author);
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.import_pick)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        startImport(found.get(which).id);
                    }
                })
                .show();
    }

    private class PlaylistSearchTask extends AsyncTask<Void, Void, List<YtApi.PlaylistInfo>> {
        private final String query;
        private String error = "";

        PlaylistSearchTask(String query) {
            this.query = query;
        }

        @Override
        protected List<YtApi.PlaylistInfo> doInBackground(Void... params) {
            try {
                return YtApi.searchPlaylists(query);
            } catch (IOException e) {
                error = L.describe(e);
            } catch (RuntimeException e) {
                L.e("Unexpected error during playlist search", e);
                error = L.describe(e);
            }
            return null;
        }

        @Override
        protected void onPostExecute(List<YtApi.PlaylistInfo> found) {
            if (isCancelled() || isFinishing()) {
                return;
            }
            dismissBusy();
            if (found == null) {
                showError(error);
            } else if (found.isEmpty()) {
                Toast.makeText(PlaylistsActivity.this, getString(R.string.import_none, query),
                        Toast.LENGTH_LONG).show();
            } else {
                showSearchResults(found);
            }
        }
    }

    private class ImportTask extends AsyncTask<Void, Void, YtApi.RemotePlaylist> {
        private final String id;
        private String error = "";

        ImportTask(String id) {
            this.id = id;
        }

        @Override
        protected YtApi.RemotePlaylist doInBackground(Void... params) {
            try {
                return YtApi.fetchPlaylist(id);
            } catch (IOException e) {
                error = L.describe(e);
            } catch (RuntimeException e) {
                L.e("Unexpected error while loading the playlist", e);
                error = L.describe(e);
            }
            return null;
        }

        @Override
        protected void onPostExecute(YtApi.RemotePlaylist remote) {
            if (isCancelled() || isFinishing()) {
                return;
            }
            dismissBusy();
            if (remote == null) {
                showError(error);
            } else {
                finishImport(remote);
            }
        }
    }

    private class PlaylistAdapter extends BaseAdapter {
        private final LayoutInflater inflater = LayoutInflater.from(PlaylistsActivity.this);
        private List<PlaylistStore.Playlist> items = new ArrayList<PlaylistStore.Playlist>();
        private boolean showDownloads;
        private String downloadsSummary = "";

        void reload() {
            items = PlaylistStore.all();
            DownloadStore.init(PlaylistsActivity.this);
            int n = DownloadStore.all().size();
            showDownloads = n > 0;
            if (showDownloads) {
                downloadsSummary = getString(R.string.downloads_summary,
                        getResources().getQuantityString(R.plurals.song_count, n, n),
                        android.text.format.Formatter.formatFileSize(
                                PlaylistsActivity.this, DownloadStore.totalBytes()));
            }
            notifyDataSetChanged();
        }

        /** The "Downloads" entry is always the first row, when there is anything downloaded. */
        boolean isDownloadsRow(int position) {
            return showDownloads && position == 0;
        }

        @Override
        public int getCount() {
            return items.size() + (showDownloads ? 1 : 0);
        }

        /** null for the Downloads row. */
        @Override
        public PlaylistStore.Playlist getItem(int position) {
            return isDownloadsRow(position) ? null : items.get(position - (showDownloads ? 1 : 0));
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView != null ? convertView
                    : inflater.inflate(android.R.layout.simple_list_item_2, parent, false);
            TextView title = (TextView) v.findViewById(android.R.id.text1);
            TextView subtitle = (TextView) v.findViewById(android.R.id.text2);
            if (isDownloadsRow(position)) {
                title.setText(R.string.downloads_title);
                subtitle.setText(downloadsSummary);
                return v;
            }
            PlaylistStore.Playlist p = getItem(position);
            int n = p.tracks.size();
            title.setText(p.name);
            subtitle.setText(getResources().getQuantityString(R.plurals.track_count, n, n));
            return v;
        }
    }
}
