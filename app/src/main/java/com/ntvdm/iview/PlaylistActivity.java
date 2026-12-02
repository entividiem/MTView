package com.ntvdm.iview;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.AdapterView;
import android.widget.ListView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;

/** The songs of one playlist: play all, shuffle, tap to play, long-press to move or remove. */
public class PlaylistActivity extends Activity {
    private int appliedTheme;

    public static final String EXTRA_NAME = "com.ntvdm.iview.PLAYLIST";
    /** Show the downloaded songs instead of a playlist. */
    public static final String EXTRA_DOWNLOADS = "com.ntvdm.iview.DOWNLOADS";

    private static final int ACTION_UP = 0;
    private static final int ACTION_DOWN = 1;
    private static final int ACTION_REMOVE = 2;
    private static final int ACTION_DOWNLOAD = 3;
    private static final int ACTION_REMOVE_DOWNLOAD = 4;
    private static final int ACTION_ADD = 5;

    private PlaylistStore.Playlist playlist;
    private TrackAdapter adapter;
    private MiniPlayer miniPlayer;
    private boolean downloadsMode;
    private Thread metadataWorker;
    private int unsavedMetadata;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        appliedTheme = Settings.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_playlist);
        PlaylistStore.init(this);

        DownloadStore.init(this);
        downloadsMode = getIntent().getBooleanExtra(EXTRA_DOWNLOADS, false);
        if (downloadsMode) {
            playlist = new PlaylistStore.Playlist(getString(R.string.downloads_title));
            playlist.tracks.addAll(DownloadStore.all());
        } else {
            playlist = PlaylistStore.find(getIntent().getStringExtra(EXTRA_NAME));
        }
        if (playlist == null) {
            finish();
            return;
        }
        setTitle(playlist.name);
        miniPlayer = new MiniPlayer(this);

        ListView listView = (ListView) findViewById(R.id.playlist_tracks);
        listView.setEmptyView(findViewById(R.id.playlist_empty));
        adapter = new TrackAdapter(this);
        listView.setAdapter(adapter);

        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (adapter.isSelecting()) {
                    adapter.toggle(position);
                    updateSelectBar();
                    return;
                }
                PlayerActivity.start(PlaylistActivity.this, playlist.tracks, position);
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                if (adapter.isSelecting()) {
                    adapter.toggle(position);
                    updateSelectBar();
                } else {
                    showTrackDialog(position);
                }
                return true;
            }
        });

        findViewById(R.id.play_all_button).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!playlist.tracks.isEmpty()) {
                    PlayerActivity.start(PlaylistActivity.this, playlist.tracks, 0);
                }
            }
        });
        findViewById(R.id.select_button).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!playlist.tracks.isEmpty()) {
                    setSelecting(true);
                }
            }
        });
        findViewById(R.id.select_all_button).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                adapter.toggleAll();
                updateSelectBar();
            }
        });
        findViewById(R.id.select_cancel_button).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setSelecting(false);
            }
        });
        findViewById(R.id.delete_selected_button).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDeleteSelected();
            }
        });
        findViewById(R.id.shuffle_button).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!playlist.tracks.isEmpty()) {
                    ArrayList<Track> shuffled = new ArrayList<Track>(playlist.tracks);
                    Collections.shuffle(shuffled);
                    PlayerActivity.start(PlaylistActivity.this, shuffled, 0);
                }
            }
        });
    }

    private void setSelecting(boolean on) {
        adapter.setSelecting(on);
        findViewById(R.id.top_bar).setVisibility(on ? View.GONE : View.VISIBLE);
        findViewById(R.id.select_bar).setVisibility(on ? View.VISIBLE : View.GONE);
        updateSelectBar();
    }

    private void updateSelectBar() {
        ((Button) findViewById(R.id.delete_selected_button)).setText(
                getString(R.string.delete_selected, adapter.getSelectedCount()));
    }

    private void confirmDeleteSelected() {
        final int count = adapter.getSelectedCount();
        if (count == 0) {
            Toast.makeText(this, R.string.select, Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setMessage(getString(downloadsMode ? R.string.remove_selected_downloads_confirm
                        : R.string.remove_selected_confirm, count))
                .setPositiveButton(R.string.delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        deleteSelected();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void deleteSelected() {
        java.util.List<Integer> rows = adapter.getSelectedDescending();   // highest first: indexes stay valid
        for (int i = 0; i < rows.size(); i++) {
            int row = rows.get(i);
            if (downloadsMode) {
                DownloadStore.remove(playlist.tracks.get(row).videoId);
            } else {
                PlaylistStore.remove(playlist, row);
            }
        }
        reload();
        setSelecting(false);
    }

    @Override
    public void onBackPressed() {
        if (adapter != null && adapter.isSelecting()) {
            setSelecting(false);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (miniPlayer != null) {
            miniPlayer.start();
        }
        resolveMissingTitles();
    }

    @Override
    protected void onStop() {
        if (metadataWorker != null) {
            metadataWorker.interrupt();
            metadataWorker = null;
        }
        saveTrackMetadata();
        if (miniPlayer != null) {
            miniPlayer.stop();
        }
        super.onStop();
    }

    private void resolveMissingTitles() {
        if (downloadsMode || playlist == null || metadataWorker != null) return;
        final ArrayList<String> ids = new ArrayList<String>();
        for (Track track : playlist.tracks) {
            if (track.videoId.equals(track.title)) ids.add(track.videoId);
        }
        if (ids.isEmpty()) return;
        Http.init(getApplicationContext());
        metadataWorker = new Thread(new Runnable() {
            @Override public void run() {
                final Thread worker = Thread.currentThread();
                for (String id : ids) {
                    if (worker.isInterrupted()) break;
                    final Track resolved = YtApi.trackForLink(id);
                    if (id.equals(resolved.title)) continue;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (metadataWorker != worker) return;
                            if (PlaylistStore.applyTrackMetadata(resolved)) {
                                adapter.notifyDataSetChanged();
                                if (++unsavedMetadata >= 5) saveTrackMetadata();
                            }
                        }
                    });
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (metadataWorker == worker) {
                            metadataWorker = null;
                            saveTrackMetadata();
                        }
                    }
                });
            }
        }, "mtview-playlist-metadata");
        metadataWorker.start();
    }

    private void saveTrackMetadata() {
        if (unsavedMetadata > 0) {
            PlaylistStore.saveMetadata();
            unsavedMetadata = 0;
        }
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
        if (playlist != null) {
            reload();
        }
    }

    private void reload() {
        if (downloadsMode) {
            playlist.tracks.clear();
            playlist.tracks.addAll(DownloadStore.all());
        }
        adapter.setItems(new ArrayList<Track>(playlist.tracks));
    }

    private void showTrackDialog(final int position) {
        final Track track = playlist.tracks.get(position);
        int last = playlist.tracks.size() - 1;
        ArrayList<String> labels = new ArrayList<String>();
        final ArrayList<Integer> actions = new ArrayList<Integer>();
        if (!downloadsMode) {
            if (position > 0) {
                labels.add(getString(R.string.move_up));
                actions.add(ACTION_UP);
            }
            if (position < last) {
                labels.add(getString(R.string.move_down));
                actions.add(ACTION_DOWN);
            }
        } else {
            labels.add(getString(R.string.add_to_playlist));
            actions.add(ACTION_ADD);
        }
        if (DownloadStore.has(track.videoId)) {
            labels.add(getString(R.string.remove_download));
            actions.add(ACTION_REMOVE_DOWNLOAD);
        } else {
            labels.add(getString(R.string.download));
            actions.add(ACTION_DOWNLOAD);
        }
        if (!downloadsMode) {
            labels.add(getString(R.string.remove_from_playlist));
            actions.add(ACTION_REMOVE);
        }

        new AlertDialog.Builder(this)
                .setTitle(track.title)
                .setItems(labels.toArray(new String[labels.size()]),
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                switch (actions.get(which)) {
                                    case ACTION_UP:
                                        PlaylistStore.move(playlist, position, position - 1);
                                        break;
                                    case ACTION_DOWN:
                                        PlaylistStore.move(playlist, position, position + 1);
                                        break;
                                    case ACTION_ADD:
                                        Dialogs.addToPlaylist(PlaylistActivity.this, track);
                                        break;
                                    case ACTION_DOWNLOAD:
                                        ArrayList<Track> one = new ArrayList<Track>();
                                        one.add(track);
                                        Dialogs.download(PlaylistActivity.this, one);
                                        break;
                                    case ACTION_REMOVE_DOWNLOAD:
                                        DownloadStore.remove(track.videoId);
                                        break;
                                    default:
                                        PlaylistStore.remove(playlist, position);
                                        break;
                                }
                                reload();
                            }
                        })
                .show();
    }
}
