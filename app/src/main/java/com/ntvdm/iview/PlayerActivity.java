package com.ntvdm.iview;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Toast;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The full player screen. It owns no audio: {@link PlaybackService} plays, this screen only
 * shows its state and sends commands. Leaving the screen keeps the music going.
 */
public class PlayerActivity extends Activity implements PlaybackService.Listener {
    private int appliedTheme;

    private static final String EXTRA_STARTING = "com.ntvdm.iview.STARTING";
    private static final int TICK_MS = 250;

    /** Plays tracks.get(position) with the list as queue and opens the player. */
    public static void start(Context context, List<Track> tracks, int position) {
        start(context, tracks, position, null);
    }

    /** Same, with a name for the queue (shown in the queue view, default name when it is saved). */
    public static void start(Context context, List<Track> tracks, int position, String queueName) {
        PlaybackService.play(context, tracks, position, queueName);
        Intent intent = new Intent(context, PlayerActivity.class);
        intent.putExtra(EXTRA_STARTING, true);
        context.startActivity(intent);
    }

    /** Plays one song, then recommended songs (instead of the next search result). */
    public static void startRelated(Context context, Track track) {
        PlaybackService.playRelated(context, track);
        Intent intent = new Intent(context, PlayerActivity.class);
        intent.putExtra(EXTRA_STARTING, true);
        context.startActivity(intent);
    }

    /** Continues the saved session (last queue, song and position) and opens the player. */
    public static void startResume(Context context) {
        if (PlaybackService.resumeSaved(context)) {
            Intent intent = new Intent(context, PlayerActivity.class);
            intent.putExtra(EXTRA_STARTING, true);
            context.startActivity(intent);
        }
    }

    /** Opens the player for whatever is playing right now (mini player). */
    public static void show(Context context) {
        context.startActivity(new Intent(context, PlayerActivity.class));
    }

    private ImageView artView;
    private VisualizerView visualizerView;
    private boolean visualizerOn;
    private SeekBar seekBar;
    private TextView timeView;
    private TextView statusView;
    private TextView detailsView;
    private ProgressBar progressView;
    private ImageButton playButton;
    private ImageButton prevButton;
    private ImageButton nextButton;

    // queue view ("Up next"): replaces the cover while shown
    private static final String STATE_QUEUE_SHOWN = "queue_shown";
    private DragListView queueList;
    private TextView queueToggle;
    private TextView queueFromView;
    private TrackAdapter queueAdapter;
    private boolean queueShown;
    private String queueKey = "";
    private int queueShownIndex = -1;

    private ImageView favView;
    private TextView shuffleView;
    private TextView repeatView;
    private int dragRow = -1;          // queue row being dragged, or -1
    private float dragRawY;
    private final Runnable dragScroll = new Runnable() {
        @Override
        public void run() {
            if (dragRow < 0) {
                return;
            }
            int[] loc = new int[2];
            queueList.getLocationOnScreen(loc);
            float y = dragRawY - loc[1];
            int h = queueList.getHeight();
            int edge = h / 6;
            int dy = 0;
            if (y < edge) {
                dy = -Math.max(6, (int) ((edge - y) / 3));
            } else if (y > h - edge) {
                dy = Math.max(6, (int) ((y - (h - edge)) / 3));
            }
            if (dy != 0) {
                queueList.smoothScrollBy(dy, 30);
                moveDragTo(y);
            }
            handler.postDelayed(this, 30);
        }
    };

    private final Handler handler = new Handler();
    private boolean startingPending;   // we just asked the service to play; it may not be up yet
    private boolean userSeeking;
    private String shownVideoId;
    private int shownIndex = -1;
    private int shownSize = -1;
    private int shownMax = -1;

    /** LayoutParams copy constructor only exists on API 19+, so copy the fields by hand. */
    private static LinearLayout.LayoutParams copyParams(LinearLayout.LayoutParams src) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(src.width, src.height);
        p.weight = src.weight;
        p.gravity = src.gravity;
        p.setMargins(src.leftMargin, src.topMargin, src.rightMargin, src.bottomMargin);
        return p;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        appliedTheme = Settings.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_player);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        startingPending = getIntent().getBooleanExtra(EXTRA_STARTING, false);

        artView = (ImageView) findViewById(R.id.player_art);
        // the visualiser sits where the thumbnail is and replaces it when it is switched on
        visualizerView = new VisualizerView(this);
        ViewGroup artParent = (ViewGroup) artView.getParent();
        artParent.addView(visualizerView, artParent.indexOfChild(artView) + 1,
                copyParams((LinearLayout.LayoutParams) artView.getLayoutParams()));
        visualizerView.setVisibility(View.GONE);
        visualizerView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int next = Settings.nextVizStyle(PlayerActivity.this);
                visualizerView.reloadSettings();
                Toast.makeText(PlayerActivity.this,
                        getResources().getStringArray(R.array.viz_style_entries)[next],
                        Toast.LENGTH_SHORT).show();
            }
        });
        seekBar = (SeekBar) findViewById(R.id.player_seek);
        timeView = (TextView) findViewById(R.id.player_time);
        statusView = (TextView) findViewById(R.id.player_status);
        detailsView = (TextView) findViewById(R.id.player_details);
        progressView = (ProgressBar) findViewById(R.id.player_progress);
        playButton = (ImageButton) findViewById(R.id.player_play);
        prevButton = (ImageButton) findViewById(R.id.player_prev);
        nextButton = (ImageButton) findViewById(R.id.player_next);

        playButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackService s = PlaybackService.get();
                if (s != null) {
                    s.toggle();
                }
            }
        });
        prevButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackService s = PlaybackService.get();
                if (s != null) {
                    s.prev();
                }
            }
        });
        nextButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackService s = PlaybackService.get();
                if (s != null) {
                    s.next();
                }
            }
        });
        setUpQueueView();
        favView = (ImageView) findViewById(R.id.player_fav);
        shuffleView = (TextView) findViewById(R.id.player_shuffle);
        repeatView = (TextView) findViewById(R.id.player_repeat);
        favView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackService s = PlaybackService.get();
                if (s != null && s.getTrack() != null) {
                    boolean now = Favourites.toggle(PlayerActivity.this, s.getTrack());
                    Toast.makeText(PlayerActivity.this, now ? R.string.favourite_added
                            : R.string.favourite_removed, Toast.LENGTH_SHORT).show();
                    updateFav(s.getTrack());
                }
            }
        });
        shuffleView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Settings.toggleShuffle(PlayerActivity.this);
                updateModes();
                PlaybackService s = PlaybackService.get();
                if (s != null) {
                    s.modeChanged();
                }
            }
        });
        repeatView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Settings.nextRepeat(PlayerActivity.this);
                updateModes();
                PlaybackService s = PlaybackService.get();
                if (s != null) {
                    s.modeChanged();
                }
            }
        });
        updateModes();
        if (savedInstanceState != null && savedInstanceState.getBoolean(STATE_QUEUE_SHOWN)) {
            setQueueShown(true);
        }
        findViewById(R.id.player_download).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackService s = PlaybackService.get();
                if (s != null && s.getTrack() != null) {
                    confirmDownload(s.getTrack());
                }
            }
        });
        findViewById(R.id.player_add).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackService s = PlaybackService.get();
                if (s != null && s.getTrack() != null) {
                    Dialogs.trackActions(PlayerActivity.this, s.getTrack(), null);
                }
            }
        });

        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) {
                    PlaybackService s = PlaybackService.get();
                    updateTime(progress, s == null ? 0 : s.getDurationMs());
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                userSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                userSeeking = false;
                PlaybackService s = PlaybackService.get();
                if (s != null) {
                    s.seekTo(sb.getProgress());
                }
            }
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_QUEUE_SHOWN, queueShown);
    }

    @Override
    public void onBackPressed() {
        if (queueShown) {
            setQueueShown(false);   // first Back closes the queue, like the toggle
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        PlaybackService.addListener(this);
        visualizerOn = Settings.visualizer(this);
        visualizerView.reloadSettings();
        updateModes();
        refresh();
        updateArt();
    }

    @Override
    protected void onStop() {
        PlaybackService.removeListener(this);
        visualizerView.release();   // the effect is only needed while the screen is visible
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
        handler.post(ticker);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(ticker);   // no UI updates while hidden; audio keeps playing
        super.onPause();
    }

    @Override
    public void onPlaybackChanged() {
        refresh();
    }

    // ------------------------------------------------------------------- views

    /** Brings every view in line with the service. Cheap and safe to call at any time. */
    private void refresh() {
        PlaybackService s = PlaybackService.get();
        Track t = s == null ? null : s.getTrack();
        if (t == null) {
            if (!startingPending) {
                finish();           // nothing playing (stopped, or stale launch)
                return;
            }
            setBusy(true);
            statusView.setText(R.string.stream_loading);
            return;
        }
        startingPending = false;

        if (!t.videoId.equals(shownVideoId) || s.getIndex() != shownIndex
                || s.getQueueSize() != shownSize) {
            showTrack(t, s.getIndex(), s.getQueueSize());
        }

        int state = s.getState();
        boolean busy = state == PlaybackService.STATE_LOADING || state == PlaybackService.STATE_BUFFERING;
        setBusy(busy);
        switch (state) {
            case PlaybackService.STATE_LOADING:
                statusView.setText(R.string.stream_loading);
                break;
            case PlaybackService.STATE_BUFFERING:
                statusView.setText(R.string.stream_buffering);
                break;
            case PlaybackService.STATE_LOOKUP_FAILED:
                statusView.setText(getString(R.string.stream_failed) + "\n" + s.getErrorDetail());
                break;
            case PlaybackService.STATE_PLAY_FAILED:
                statusView.setText(R.string.stream_error);
                break;
            default:
                statusView.setText("");
                break;
        }

        boolean ready = state == PlaybackService.STATE_READY;
        int duration = s.getDurationMs();
        if (ready && duration > 0 && duration != shownMax) {
            shownMax = duration;
            seekBar.setMax(duration);
        }
        seekBar.setEnabled(ready);
        if (!ready) {
            seekBar.setProgress(0);
            seekBar.setSecondaryProgress(0);
            updateTime(0, 0);
        }
        playButton.setImageResource(s.isPlaying()
                ? android.R.drawable.ic_media_pause
                : android.R.drawable.ic_media_play);
        refreshQueue(false);
        syncVisualizer();
    }

    // ------------------------------------------------------------------- queue view

    private void setUpQueueView() {
        queueList = (DragListView) findViewById(R.id.player_queue_list);
        queueToggle = (TextView) findViewById(R.id.player_queue_toggle);
        DownloadStore.init(this);

        // header: "Playing from <name>" and a Save button (makes the queue a real playlist)
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setPadding(10, 6, 10, 6);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView from = new TextView(this);
        from.setText(R.string.queue_playing_from);
        from.setTextColor(Settings.color(this, R.attr.ivMuted));
        from.setTextSize(12);
        queueFromView = new TextView(this);
        queueFromView.setTextSize(15);
        queueFromView.setTypeface(Typeface.DEFAULT_BOLD);
        queueFromView.setSingleLine(true);
        texts.addView(from);
        texts.addView(queueFromView);
        header.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button save = new Button(this);
        save.setText(R.string.queue_save);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveQueue();
            }
        });
        header.addView(save, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        queueList.addHeaderView(header, null, false);   // before setAdapter (needed before Android 4.4)

        queueAdapter = new TrackAdapter(this);
        queueList.setAdapter(queueAdapter);
        queueAdapter.setDragListener(new TrackAdapter.DragListener() {
            @Override
            public void onDrag(int position, android.view.MotionEvent event) {
                // touches on the handle are handled by the list itself (DragListView)
            }
        });
        queueList.setDragListener(new DragListView.Listener() {
            @Override
            public void onDragStart(int row) {
                startDrag(row);
            }

            @Override
            public void onDragMove(float y) {
                dragMoved(y);
            }

            @Override
            public void onDragEnd() {
                endDrag();
            }
        });
        queueList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                int row = position - queueList.getHeaderViewsCount();
                PlaybackService s = PlaybackService.get();
                if (s != null && row >= 0 && row < queueAdapter.getCount()) {
                    s.jumpTo(row);
                }
            }
        });
        queueList.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                int row = position - queueList.getHeaderViewsCount();
                if (row >= 0 && row < queueAdapter.getCount()) {
                    final int removeRow = row;
                    Dialogs.trackActions(PlayerActivity.this, queueAdapter.getItem(row), new Runnable() {
                        @Override
                        public void run() {
                            queueAdapter.notifyDataSetChanged();
                        }
                    }, new Runnable() {
                        @Override
                        public void run() {
                            PlaybackService service = PlaybackService.get();
                            if (service != null) {
                                service.removeFromQueue(removeRow);
                                refreshQueue(false);
                            }
                        }
                    });
                }
                return true;
            }
        });
        queueToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setQueueShown(!queueShown);
            }
        });
    }

    private void updateModes() {
        int accent = Settings.color(this, R.attr.ivAccent);
        int muted = Settings.color(this, R.attr.ivMuted);
        shuffleView.setTextColor(Settings.shuffle(this) ? accent : muted);
        int r = Settings.repeat(this);
        repeatView.setText(r == Settings.REPEAT_ONE ? R.string.repeat_one
                : r == Settings.REPEAT_OFF ? R.string.repeat_off : R.string.repeat_all);
        repeatView.setTextColor(r == Settings.REPEAT_OFF ? muted : accent);
    }

    private void updateFav(Track t) {
        boolean fav = t != null && Favourites.is(this, t);
        favView.setImageResource(fav ? android.R.drawable.btn_star_big_on : android.R.drawable.btn_star_big_off);
    }

    private void startDrag(int row) {
        dragRow = row;
        queueAdapter.setDragging(row);
        handler.removeCallbacks(dragScroll);
        handler.post(dragScroll);
    }

    private void dragMoved(float localY) {
        int[] loc = new int[2];
        queueList.getLocationOnScreen(loc);
        dragRawY = localY + loc[1];
        moveDragTo(localY);
    }

    private void endDrag() {
        dragRow = -1;
        queueAdapter.setDragging(-1);
        handler.removeCallbacks(dragScroll);
    }

    private void moveDragTo(float localY) {
        PlaybackService s = PlaybackService.get();
        if (s == null || dragRow < 0) {
            return;
        }
        int p = queueList.pointToPosition(queueList.getWidth() / 2, (int) localY);
        int row = p - queueList.getHeaderViewsCount();
        if (p != android.widget.AdapterView.INVALID_POSITION && row >= 0
                && row < queueAdapter.getCount() && row != dragRow) {
            int from = dragRow;
            dragRow = row;
            queueAdapter.setDragging(row);
            s.moveInQueue(from, row);
        }
    }

    /** Thumbnail, visualiser or (when the queue is open) neither. */
    private void updateArt() {
        artView.setVisibility(queueShown || visualizerOn ? View.GONE : View.VISIBLE);
        visualizerView.setVisibility(!queueShown && visualizerOn ? View.VISIBLE : View.GONE);
        syncVisualizer();
    }

    /** Hooks the visualiser to the player that is playing now (every song has its own audio session). */
    private void syncVisualizer() {
        PlaybackService s = PlaybackService.get();
        if (!visualizerOn || queueShown || s == null) {
            visualizerView.release();
            return;
        }
        if (!visualizerView.attach(s.getAudioSessionId())) {
            // not possible on this device: go back to the thumbnail
            if (s.getAudioSessionId() > 0) {
                visualizerOn = false;
                artView.setVisibility(View.VISIBLE);
                visualizerView.setVisibility(View.GONE);
            }
        }
    }

    private void setQueueShown(boolean show) {
        queueShown = show;
        queueList.setVisibility(show ? View.VISIBLE : View.GONE);
        updateArt();
        queueToggle.setText(show ? R.string.queue_hide : R.string.queue_show);
        if (show) {
            queueKey = "";            // rebuild and scroll to the current song
            queueShownIndex = -1;
            refreshQueue(true);
        }
    }

    /** Keeps the queue list in line with the service while it is visible. */
    private void refreshQueue(boolean force) {
        if (!queueShown) {
            return;
        }
        PlaybackService s = PlaybackService.get();
        if (s == null) {
            return;
        }
        ArrayList<Track> items = s.getQueueCopy();
        String key = items.size() + ":" + s.getQueueVersion() + ":" + (items.isEmpty() ? "" : items.get(0).videoId + items.get(items.size() - 1).videoId);
        if (!key.equals(queueKey)) {
            queueKey = key;
            queueAdapter.setItems(items);
        }
        String name = s.getQueueName();
        queueFromView.setText(name != null && name.length() > 0 ? name
                : getString(s.isAutoplay() ? R.string.queue_autoplay : R.string.queue_this_queue));
        int index = s.getIndex();
        queueAdapter.setCurrent(index);
        if (dragRow < 0 && (force || index != queueShownIndex)) {
            queueShownIndex = index;
            if (index >= 0) {
                queueList.setSelection(index + queueList.getHeaderViewsCount());
            }
        }
    }

    private void saveQueue() {
        PlaybackService s = PlaybackService.get();
        if (s == null) {
            return;
        }
        final ArrayList<Track> items = s.getQueueCopy();
        if (items.isEmpty()) {
            return;
        }
        String name = s.getQueueName();
        if (name == null || name.length() == 0) {
            name = items.get(0).author;
        }
        Dialogs.promptName(this, R.string.queue_save, name, new Dialogs.NameCallback() {
            @Override
            public void onName(String text) {
                PlaylistStore.init(PlayerActivity.this);
                PlaylistStore.Playlist p = PlaylistStore.importPlaylist(text, null, items);
                Toast.makeText(PlayerActivity.this,
                        getString(R.string.queue_saved, p.name, p.tracks.size()), Toast.LENGTH_LONG).show();
            }
        });
    }

    private void showTrack(Track t, int index, int size) {
        shownVideoId = t.videoId;
        shownIndex = index;
        shownSize = size;
        shownMax = -1;
        setTitle(t.title);
        updateFav(t);
        ((TextView) findViewById(R.id.player_title)).setText(t.title);
        ((TextView) findViewById(R.id.player_author)).setText(t.author);

        StringBuilder details = new StringBuilder();
        String length = t.getDurationText();
        if (length.length() > 0) {
            details.append(getString(R.string.full_length, length));
        }
        if (size > 1) {
            if (details.length() > 0) {
                details.append(" - ");
            }
            details.append(getString(R.string.track_position, index + 1, size));
        }
        detailsView.setText(details);

        prevButton.setEnabled(index > 0);
        nextButton.setEnabled(index < size - 1);

        artView.setImageDrawable(null);
        Bitmap thumb = ImageLoader.getCached(t.thumbSmall);
        if (thumb != null) {
            artView.setImageBitmap(thumb);
        }
        ImageLoader.load(t.thumbLarge, artView, false);

        seekBar.setProgress(0);
        seekBar.setSecondaryProgress(0);
        updateTime(0, 0);
    }

    private void setBusy(boolean busy) {
        progressView.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void updateTime(int positionMs, int durationMs) {
        String text = Track.formatTime(positionMs);
        if (durationMs > 0) {
            text += " / " + Track.formatTime(durationMs);
        }
        timeView.setText(text);
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            PlaybackService s = PlaybackService.get();
            if (s != null && s.getState() == PlaybackService.STATE_READY && !userSeeking) {
                int duration = s.getDurationMs();
                int pos = s.getPositionMs();
                seekBar.setProgress(pos);
                seekBar.setSecondaryProgress((int) ((long) duration * s.getBufferPercent() / 100));
                updateTime(pos, duration);
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    /** Asks first: download the song, or - if it is already saved - offer to remove it. */
    private void confirmDownload(final Track track) {
        DownloadStore.init(this);
        final boolean saved = DownloadStore.has(track.videoId);
        new android.app.AlertDialog.Builder(this)
                .setMessage(getString(saved ? R.string.remove_download_confirm : R.string.download_confirm,
                        track.title))
                .setPositiveButton(saved ? R.string.remove_download : R.string.download,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int which) {
                                if (saved) {
                                    DownloadStore.remove(track.videoId);
                                    android.widget.Toast.makeText(PlayerActivity.this,
                                            R.string.download_removed,
                                            android.widget.Toast.LENGTH_SHORT).show();
                                } else {
                                    java.util.ArrayList<Track> one = new java.util.ArrayList<Track>();
                                    one.add(track);
                                    Dialogs.download(PlayerActivity.this, one);
                                }
                            }
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
