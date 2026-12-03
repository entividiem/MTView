package com.ntvdm.iview;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.graphics.Typeface;
import android.widget.LinearLayout;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.AutoCompleteTextView;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Search bar + result list. Tapping a result opens {@link PlayerActivity} with all results as
 * queue; long-press adds a result to a playlist. Before the first search (or after searching for
 * nothing) the list shows the last played songs.
 */
public class MainActivity extends Activity {
    static final String ACTION_OPEN_PLAYER = "com.ntvdm.iview.OPEN_PLAYER";
    static final String ACTION_OPEN_PLAYLISTS = "com.ntvdm.iview.OPEN_PLAYLISTS";

    /** Put the main screen underneath an external destination, including on Gingerbread. */
    static Intent externalIntent(android.content.Context context, String action) {
        return new Intent(context, MainActivity.class).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }
    private int appliedTheme;

    private EditText searchInput;
    private ListView listView;
    private ProgressBar progress;
    private TextView statusText;
    private TrackAdapter adapter;
    private SearchTask task;
    private View historyHeader;
    private LinearLayout quickPlayTracks;
    private int quickPlayRevision = -1;
    private View forYouSection;
    private LinearLayout forYouTracks;
    private TextView forYouStatus;
    private ForYouTask forYouTask;
    private List<Track> forYouResults;
    private final List<String> forYouSeedIds = new ArrayList<String>();
    private long forYouRetryAt;
    private TextView continueRow;
    private MiniPlayer miniPlayer;
    private boolean searched;          // a search was started; the list shows its results
    private boolean showingHistory;
    private String historyTop;         // newest song currently shown in the history list
    private LinearLayout playlistHeader;   // playlists that match the search, above the songs
    private PlaylistsTask playlistsTask;
    private ProgressDialog busyDialog;

    private final PlaybackService.Listener historyListener = new PlaybackService.Listener() {
        @Override
        public void onPlaybackChanged() {
            updateContinue();
            // A new song started while this screen is visible: bring the history up to date.
            if (showingHistory) {
                List<Track> recent = HistoryStore.recent();
                if (!recent.isEmpty() && !recent.get(0).videoId.equals(historyTop)) {
                    showHistory();
                } else {
                    refreshQuickPlay();
                }
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        appliedTheme = Settings.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        Http.init(getApplicationContext());
        PlaylistStore.init(this);
        HistoryStore.init(this);

        searchInput = withSuggestions((EditText) findViewById(R.id.search_input));
        listView = (ListView) findViewById(R.id.result_list);
        progress = (ProgressBar) findViewById(R.id.progress);
        statusText = (TextView) findViewById(R.id.status_text);
        continueRow = (TextView) findViewById(R.id.continue_row);
        continueRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                continueRow.setVisibility(View.GONE);
                PlayerActivity.startResume(MainActivity.this);
            }
        });

        adapter = new TrackAdapter(this);
        historyHeader = getLayoutInflater().inflate(R.layout.home_history_header, listView, false);
        quickPlayTracks = (LinearLayout) historyHeader.findViewById(R.id.quick_play_tracks);
        forYouSection = historyHeader.findViewById(R.id.for_you_section);
        forYouTracks = (LinearLayout) historyHeader.findViewById(R.id.for_you_tracks);
        forYouStatus = (TextView) historyHeader.findViewById(R.id.for_you_status);
        historyHeader.setVisibility(View.GONE);
        listView.addHeaderView(historyHeader, null, false);
        playlistHeader = new LinearLayout(this);
        playlistHeader.setOrientation(LinearLayout.VERTICAL);
        playlistHeader.setVisibility(View.GONE);
        listView.addHeaderView(playlistHeader, null, false);   // before setAdapter (needed before Android 4.4)
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                int row = position - listView.getHeaderViewsCount();
                if (row >= 0 && row < adapter.getCount()) {
                    if (Settings.autoplay(MainActivity.this)) {
                        // like YouTube Music: this song, then songs related to it (not the next result)
                        PlayerActivity.startRelated(MainActivity.this, adapter.getItem(row));
                    } else {
                        PlayerActivity.start(MainActivity.this, adapter.getItems(), row);
                    }
                }
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                int row = position - listView.getHeaderViewsCount();
                if (row < 0 || row >= adapter.getCount()) {
                    return true;
                }
                final Track picked = adapter.getItem(row);
                Dialogs.trackActions(MainActivity.this, picked, new Runnable() {
                    @Override
                    public void run() {
                        adapter.notifyDataSetChanged();
                    }
                }, !showingHistory ? null : new Runnable() {
                    @Override
                    public void run() {
                        HistoryStore.remove(picked.videoId);   // only in "Recently played"
                        showHistory();
                    }
                });
                return true;
            }
        });

        miniPlayer = new MiniPlayer(this);
        findViewById(R.id.playlists_button).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, PlaylistsActivity.class));
            }
        });

        findViewById(R.id.search_button).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startSearch();
            }
        });

        searchInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                boolean enterKey = event != null
                        && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN;
                if (actionId == EditorInfo.IME_ACTION_SEARCH || enterKey) {
                    startSearch();
                    return true;
                }
                return false;
            }
        });
        if (savedInstanceState == null) openExternalDestination(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        openExternalDestination(intent);
    }

    private void openExternalDestination(Intent intent) {
        String action = intent.getAction();
        Class<?> destination;
        if (ACTION_OPEN_PLAYER.equals(action)) {
            destination = PlayerActivity.class;
        } else if (ACTION_OPEN_PLAYLISTS.equals(action)) {
            destination = PlaylistsActivity.class;
        } else {
            return;
        }
        // A theme restart should recreate the main screen without opening the destination again.
        setIntent(new Intent(intent).setAction(null));
        startActivity(new Intent(this, destination));
    }

    /**
     * Swaps the search box for an AutoCompleteTextView with the same look (no layout change
     * needed): typing shows search suggestions, tapping one starts the search.
     */
    private EditText withSuggestions(EditText old) {
        ViewGroup parent = (ViewGroup) old.getParent();
        int index = parent.indexOfChild(old);
        final AutoCompleteTextView box = new AutoCompleteTextView(this);
        box.setId(old.getId());
        box.setLayoutParams(old.getLayoutParams());
        box.setHint(old.getHint());
        box.setSingleLine(true);
        box.setInputType(old.getInputType());
        box.setImeOptions(old.getImeOptions());
        box.setThreshold(2);
        box.setAdapter(new SuggestAdapter(this));
        box.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> p, View view, int position, long id) {
                startSearch();
            }
        });
        parent.removeViewAt(index);
        parent.addView(box, index);
        return box;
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
    }

    @Override
    protected void onStart() {
        super.onStart();
        miniPlayer.start();
        PlaybackService.addListener(historyListener);
        if (!searched) {
            showHistory();
        }
        updateContinue();
    }

    /** "Continue: <song>" while nothing is playing and a session was saved. */
    private void updateContinue() {
        PlaybackService s = PlaybackService.get();
        boolean idle = s == null || s.getTrack() == null;
        ResumeStore.State st = idle && !searched ? ResumeStore.load(this) : null;
        if (st == null) {
            continueRow.setVisibility(View.GONE);
            return;
        }
        continueRow.setText(getString(R.string.continue_playing, st.tracks.get(st.index).title));
        continueRow.setVisibility(View.VISIBLE);
    }

    @Override
    protected void onStop() {
        miniPlayer.stop();
        PlaybackService.removeListener(historyListener);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (task != null) {
            task.cancel(true);
        }
        if (playlistsTask != null) {
            playlistsTask.cancel(true);
        }
        if (forYouTask != null) {
            forYouTask.cancel(true);
            forYouTask = null;
        }
        dismissBusy();
        super.onDestroy();
    }

    @Override public void onLowMemory() {
        super.onLowMemory();
        ImageLoader.clearMemoryCache();
    }

    private void startSearch() {
        String term = searchInput.getText().toString().trim();
        ((AutoCompleteTextView) searchInput).dismissDropDown();
        hideKeyboard();
        if (task != null) {
            task.cancel(true);
        }
        if (playlistsTask != null) {
            playlistsTask.cancel(true);
        }
        playlistHeader.setVisibility(View.GONE);
        if (term.length() == 0) {
            searched = false;      // empty search: back to the recently played songs
            showHistory();
            updateContinue();
            return;
        }
        searched = true;
        continueRow.setVisibility(View.GONE);
        showProgress();
        task = new SearchTask();
        Tasks.run(task, term);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        }
    }

    /** The last played songs (at most HistoryStore.MAX_ENTRIES), or the hint text if there are none. */
    private void showHistory() {
        List<Track> recent = HistoryStore.recent();
        List<Track> seeds = forYouSeeds();
        if (recent.isEmpty() && seeds.isEmpty()) {
            showStatus(getString(R.string.hint_initial));
            return;
        }
        showingHistory = true;
        historyTop = recent.isEmpty() ? null : recent.get(0).videoId;
        refreshQuickPlay();
        int historyVisibility = recent.isEmpty() ? View.GONE : View.VISIBLE;
        historyHeader.findViewById(R.id.quick_play_heading).setVisibility(historyVisibility);
        historyHeader.findViewById(R.id.quick_play_scroll).setVisibility(historyVisibility);
        historyHeader.findViewById(R.id.recent_heading).setVisibility(historyVisibility);
        refreshForYou(seeds);
        adapter.setItems(recent);
        listView.setSelection(0);
        progress.setVisibility(View.GONE);
        statusText.setVisibility(View.GONE);
        historyHeader.setVisibility(View.VISIBLE);
        listView.setVisibility(View.VISIBLE);
    }

    private void refreshQuickPlay() {
        int revision = HistoryStore.revision();
        if (quickPlayRevision == revision) return;
        quickPlayRevision = revision;
        showTrackCards(quickPlayTracks, HistoryStore.quickPlay(9));
    }

    private void showTrackCards(LinearLayout row, final List<Track> tracks) {
        row.removeAllViews();
        for (int i = 0; i < tracks.size(); i++) {
            final int position = i;
            final Track track = tracks.get(i);
            View card = getLayoutInflater().inflate(R.layout.quick_play_card, row, false);
            ((TextView) card.findViewById(R.id.quick_play_title)).setText(track.title);
            ImageLoader.load(track.thumbSmall, (ImageView) card.findViewById(R.id.quick_play_art));
            card.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) {
                    if (Settings.autoplay(MainActivity.this)) {
                        PlayerActivity.startRelated(MainActivity.this, track);
                    } else {
                        PlayerActivity.start(MainActivity.this, tracks, position);
                    }
                }
            });
            row.addView(card);
        }
    }

    private List<Track> forYouSeeds() {
        ArrayList<Track> seeds = new ArrayList<Track>();
        Set<String> used = new HashSet<String>();
        PlaylistStore.Playlist liked = PlaylistStore.find(getString(R.string.favourites_name));
        long day = System.currentTimeMillis() / 86400000L;
        if (liked != null) addForYouSeed(liked.tracks, day, seeds, used);
        addForYouSeed(HistoryStore.quickPlay(9), 0, seeds, used);
        List<PlaylistStore.Playlist> playlists = PlaylistStore.all();
        for (int i = 0; i < playlists.size(); i++) {
            PlaylistStore.Playlist playlist = playlists.get((int) ((day + i) % playlists.size()));
            if (playlist != liked && addForYouSeed(playlist.tracks, day, seeds, used)) break;
        }
        return seeds;
    }

    private static boolean addForYouSeed(List<Track> source, long offset, List<Track> seeds,
                                        Set<String> used) {
        for (int i = 0; i < source.size(); i++) {
            Track track = source.get((int) ((offset + i) % source.size()));
            if (track.videoId != null && track.videoId.length() > 0 && used.add(track.videoId)) {
                seeds.add(track);
                return true;
            }
        }
        return false;
    }

    private void refreshForYou(List<Track> seeds) {
        List<String> ids = new ArrayList<String>(seeds.size());
        for (Track seed : seeds) ids.add(seed.videoId);
        if (!ids.equals(forYouSeedIds)) {
            forYouSeedIds.clear();
            forYouSeedIds.addAll(ids);
            forYouResults = null;
            forYouRetryAt = 0;
            if (forYouTask != null) {
                forYouTask.cancel(true);
                forYouTask = null;
            }
            forYouTracks.removeAllViews();
        }
        forYouSection.setVisibility(seeds.isEmpty() ? View.GONE : View.VISIBLE);
        if (seeds.isEmpty() || forYouTask != null || forYouResults != null) return;
        if (android.os.SystemClock.elapsedRealtime() < forYouRetryAt) return;

        Set<String> excluded = new HashSet<String>(ids);
        for (PlaylistStore.Playlist playlist : PlaylistStore.all()) {
            for (Track track : playlist.tracks) excluded.add(track.videoId);
        }
        for (Track track : HistoryStore.recent()) excluded.add(track.videoId);
        forYouStatus.setText(R.string.for_you_loading);
        forYouStatus.setVisibility(View.VISIBLE);
        forYouTask = new ForYouTask(seeds, excluded);
        Tasks.run(forYouTask);
    }

    private class ForYouTask extends AsyncTask<Void, Void, List<Track>> {
        private final List<Track> seeds;
        private final Set<String> seen;

        ForYouTask(List<Track> seeds, Set<String> seen) {
            this.seeds = seeds;
            this.seen = seen;
        }

        @Override protected List<Track> doInBackground(Void... params) {
            List<Track> results = new ArrayList<Track>();
            for (Track seed : seeds) {
                if (isCancelled()) break;
                try {
                    int added = 0;
                    for (Track track : YtApi.related(seed)) {
                        if (track.videoId != null && track.videoId.length() > 0
                                && track.lengthSeconds > 0 && track.lengthSeconds <= 30 * 60
                                && seen.add(track.videoId)) {
                            results.add(track);
                            if (++added == 4) break;
                        }
                    }
                } catch (IOException e) {
                    L.w("For You lookup failed: " + L.describe(e));
                }
            }
            return results;
        }

        @Override protected void onPostExecute(List<Track> results) {
            if (forYouTask != this) return;
            forYouTask = null;
            if (results.isEmpty()) {
                forYouRetryAt = android.os.SystemClock.elapsedRealtime() + 60000L;
                forYouStatus.setText(R.string.for_you_empty);
            } else {
                forYouResults = results;
                forYouStatus.setVisibility(View.GONE);
                showTrackCards(forYouTracks, results);
            }
        }
    }

    private void showProgress() {
        showingHistory = false;
        historyHeader.setVisibility(View.GONE);
        listView.setVisibility(View.GONE);
        statusText.setVisibility(View.GONE);
        progress.setVisibility(View.VISIBLE);
    }

    private void showStatus(String message) {
        showingHistory = false;
        historyHeader.setVisibility(View.GONE);
        progress.setVisibility(View.GONE);
        listView.setVisibility(View.GONE);
        statusText.setText(message);
        statusText.setVisibility(View.VISIBLE);
    }

    private void showResults() {
        showingHistory = false;
        historyHeader.setVisibility(View.GONE);
        progress.setVisibility(View.GONE);
        statusText.setVisibility(View.GONE);
        listView.setVisibility(View.VISIBLE);
    }

    private class SearchTask extends AsyncTask<String, Void, List<Track>> {
        private String term;
        private String errorDetail;
        private String linkedVideoId;

        @Override
        protected List<Track> doInBackground(String... params) {
            term = params[0];
            try {
                linkedVideoId = YtApi.videoIdFromLink(term);
                if (linkedVideoId != null) {
                    return java.util.Collections.singletonList(YtApi.trackForLink(linkedVideoId));
                }
                List<Track> found = YtApi.search(term);
                return Settings.filterTracks(MainActivity.this, found);
            } catch (IOException e) {
                L.e("Search failed", e);
                errorDetail = L.describe(e);
            } catch (RuntimeException e) {
                L.e("Unexpected error during search", e);
                errorDetail = L.describe(e);
            }
            return null;
        }

        @Override
        protected void onPostExecute(List<Track> tracks) {
            if (isCancelled()) {
                return;
            }
            if (linkedVideoId != null && tracks != null && !tracks.isEmpty()) {
                adapter.setItems(tracks);
                showResults();
                PlayerActivity.start(MainActivity.this, tracks, 0);
                return;
            }
            if (tracks == null) {
                showStatus(getString(R.string.error_network) + "\n\n" + errorDetail);
            } else if (tracks.isEmpty()) {
                showStatus(getString(R.string.no_results, term));
            } else {
                adapter.setItems(tracks);
                listView.setSelection(0);
                showResults();
            }
            if (tracks != null) {
                playlistsTask = new PlaylistsTask(term);   // playlists are added above the songs when they arrive
                Tasks.run(playlistsTask);
            }
        }
    }

    // ------------------------------------------------------- playlists in the results

    private class PlaylistsTask extends AsyncTask<Void, Void, List<YtApi.PlaylistInfo>> {
        private final String query;

        PlaylistsTask(String query) {
            this.query = query;
        }

        @Override
        protected List<YtApi.PlaylistInfo> doInBackground(Void... params) {
            try {
                return YtApi.searchPlaylists(query);
            } catch (IOException e) {
                L.w("Playlists for the results: " + L.describe(e));
            } catch (RuntimeException e) {
                L.w("Playlists for the results failed", e);
            }
            return null;
        }

        @Override
        protected void onPostExecute(List<YtApi.PlaylistInfo> found) {
            if (isCancelled() || isFinishing() || found == null || found.isEmpty()) {
                return;
            }
            showPlaylistRows(found);
        }
    }

    private void showPlaylistRows(List<YtApi.PlaylistInfo> found) {
        playlistHeader.removeAllViews();
        TextView label = new TextView(this);
        label.setText(R.string.playlists_title);
        label.setTextColor(Settings.color(this, R.attr.ivMuted));
        label.setTextSize(13);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setPadding(10, 6, 10, 2);
        playlistHeader.addView(label);
        int shown = Math.min(3, found.size());
        for (int i = 0; i < shown; i++) {
            final YtApi.PlaylistInfo info = found.get(i);
            TextView row = new TextView(this);
            row.setText(getString(R.string.playlist_hit, info.title, info.count, info.author));
            row.setTextSize(15);
            row.setMaxLines(2);
            row.setPadding(10, 12, 10, 12);
            row.setBackgroundResource(android.R.drawable.list_selector_background);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    loadPlaylist(info.id, false);   // plays it right away, no import needed
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    confirmImport(info);
                    return true;
                }
            });
            playlistHeader.addView(row);
        }
        playlistHeader.setVisibility(View.VISIBLE);
        listView.setSelection(0);
    }

    private void confirmImport(final YtApi.PlaylistInfo info) {
        new AlertDialog.Builder(this)
                .setMessage(getString(R.string.import_playlist_confirm, info.title, info.count))
                .setPositiveButton(R.string.import_action, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        loadPlaylist(info.id, true);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Loads a YouTube playlist, then plays it (import = false) or saves it as a local playlist and opens that. */
    private void loadPlaylist(String youTubeId, boolean importIt) {
        final ImportTask importTask = new ImportTask(youTubeId, importIt);
        dismissBusy();
        busyDialog = ProgressDialog.show(this, null, getString(R.string.import_loading), true, true,
                new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface dialog) {
                        importTask.cancel(true);
                    }
                });
        Tasks.run(importTask);
    }

    private void dismissBusy() {
        if (busyDialog != null) {
            try {
                busyDialog.dismiss();
            } catch (IllegalArgumentException ignored) {
                // window already gone
            }
            busyDialog = null;
        }
    }

    /** Loads the playlist; a new local playlist is made (or the new songs of an earlier import are added), then it opens. */
    private class ImportTask extends AsyncTask<Void, Void, YtApi.RemotePlaylist> {
        private final String id;
        private final boolean importIt;
        private String error = "";

        ImportTask(String id, boolean importIt) {
            this.id = id;
            this.importIt = importIt;
        }

        @Override
        protected YtApi.RemotePlaylist doInBackground(Void... params) {
            try {
                return YtApi.fetchPlaylist(id);
            } catch (IOException e) {
                error = L.describe(e);
            } catch (RuntimeException e) {
                L.e("Unexpected error during playlist import", e);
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
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(getString(R.string.import_failed, error))
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
                return;
            }
            if (!importIt) {
                if (remote.tracks.isEmpty()) {
                    new AlertDialog.Builder(MainActivity.this)
                            .setMessage(getString(R.string.import_failed, "-"))
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                } else {
                    PlayerActivity.start(MainActivity.this, remote.tracks, 0, remote.title);
                }
                return;
            }
            PlaylistStore.Playlist target = null;
            List<PlaylistStore.Playlist> all = PlaylistStore.all();
            for (int i = 0; i < all.size(); i++) {
                if (remote.id.equals(all.get(i).ytId)) {
                    target = all.get(i);
                    break;
                }
            }
            if (target != null) {
                PlaylistStore.mergeNew(target, remote.tracks);
            } else {
                target = PlaylistStore.importPlaylist(remote.title, remote.id, remote.tracks);
            }
            startActivity(new Intent(MainActivity.this, PlaylistActivity.class)
                    .putExtra(PlaylistActivity.EXTRA_NAME, target.name));
        }
    }
}
