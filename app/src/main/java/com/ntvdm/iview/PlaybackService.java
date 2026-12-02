package com.ntvdm.iview;

import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.wifi.WifiManager;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Plays the queue in the background. The screens (player, mini player) only show its state:
 * they register a {@link Listener}, read the getters and call the control methods.
 *
 * While a song plays, the next one is looked up and prepared in a second MediaPlayer, so
 * the change (end of song, or Next) starts almost instantly. Everything here runs on the
 * main thread.
 */
public class PlaybackService extends Service
        implements MediaPlayer.OnPreparedListener,
        MediaPlayer.OnCompletionListener,
        MediaPlayer.OnErrorListener,
        MediaPlayer.OnBufferingUpdateListener,
        AudioManager.OnAudioFocusChangeListener {

    interface Listener {
        /** Song, play state, loading state or error changed. Called on the main thread. */
        void onPlaybackChanged();
    }

    static final int STATE_IDLE = 0;
    static final int STATE_LOADING = 1;          // looking up the stream URL
    static final int STATE_BUFFERING = 2;        // MediaPlayer is preparing
    static final int STATE_READY = 3;            // prepared (playing, paused or finished)
    static final int STATE_LOOKUP_FAILED = 4;    // no instance gave a stream URL
    static final int STATE_PLAY_FAILED = 5;      // URL found, but it would not play

    static final String ACTION_PLAY = "com.ntvdm.iview.PLAY";
    static final String ACTION_TOGGLE = "com.ntvdm.iview.TOGGLE";
    static final String ACTION_NEXT = "com.ntvdm.iview.NEXT";
    static final String ACTION_PREV = "com.ntvdm.iview.PREV";
    static final String ACTION_STOP = "com.ntvdm.iview.STOP";
    private static final String EXTRA_TRACKS = "com.ntvdm.iview.TRACKS";
    private static final String EXTRA_POSITION = "com.ntvdm.iview.POSITION";
    private static final String EXTRA_QUEUE_NAME = "com.ntvdm.iview.QUEUE_NAME";
    private static final String EXTRA_AUTOPLAY = "com.ntvdm.iview.AUTOPLAY";
    private static final String EXTRA_RESUME_MS = "com.ntvdm.iview.RESUME_MS";
    private static final int SAVE_EVERY_TICKS = 30;
    private static final int MAX_RELATED_ADDED = 12;

    private static final int PREPARE_TIMEOUT_MS = 20000;
    private static final int MAX_AUTO_RETRIES = 2;
    private static final int RESTART_THRESHOLD_MS = 3000;   // "previous" restarts the song after this
    private static final int PREBUFFER_AFTER_MS = 15000;    // start preparing the next song this far in
    private static final int MONITOR_MS = 1000;

    // ------------------------------------------------------------ static access

    private static PlaybackService instance;
    private static final List<Listener> LISTENERS = new ArrayList<Listener>();

    /** The running service, or null when nothing is playing. */
    static PlaybackService get() {
        return instance;
    }

    static void addListener(Listener l) {
        if (!LISTENERS.contains(l)) {
            LISTENERS.add(l);
        }
    }

    static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    private static void fireChanged() {
        ArrayList<Listener> copy = new ArrayList<Listener>(LISTENERS);
        for (int i = 0; i < copy.size(); i++) {
            copy.get(i).onPlaybackChanged();
        }
    }

    /** Starts the service (if needed) and plays tracks.get(position) with the list as queue. */
    static void play(Context context, List<Track> tracks, int position) {
        play(context, tracks, position, null);
    }

    /** Same, with a name for the queue (for example the playlist it comes from), shown in the queue view. */
    static void play(Context context, List<Track> tracks, int position, String queueName) {
        play(context, tracks, position, queueName, false);
    }

    /** Plays one song, then keeps going with the songs YouTube recommends next to it. */
    static void playRelated(Context context, Track track) {
        ArrayList<Track> one = new ArrayList<Track>();
        one.add(track);
        play(context, one, 0, null, true);
    }

    /** "Play next" (next=true) or "Add to queue". Starts playing the song if nothing is playing. */
    static void enqueue(Context context, Track track, boolean next) {
        PlaybackService s = instance;
        if (s != null && s.track != null && !s.queue.isEmpty()) {
            if (next) {
                s.playNext(track);
            } else {
                s.addToQueue(track);
            }
            return;
        }
        ArrayList<Track> one = new ArrayList<Track>();
        one.add(track);
        play(context, one, 0);
    }

    /** Picks up the saved session: same queue, same song, same position. */
    static boolean resumeSaved(Context context) {
        ResumeStore.State st = ResumeStore.load(context);
        if (st == null) {
            return false;
        }
        play(context, st.tracks, st.index, st.queueName.length() == 0 ? null : st.queueName,
                st.autoplay, st.positionMs);
        return true;
    }

    private static void play(Context context, List<Track> tracks, int position, String queueName,
            boolean autoplay) {
        play(context, tracks, position, queueName, autoplay, 0);
    }

    private static void play(Context context, List<Track> tracks, int position, String queueName,
            boolean autoplay, int resumeAtMs) {
        Intent intent = new Intent(context, PlaybackService.class);
        intent.setAction(ACTION_PLAY);
        intent.putExtra(EXTRA_TRACKS, new ArrayList<Track>(tracks));
        intent.putExtra(EXTRA_POSITION, position);
        intent.putExtra(EXTRA_QUEUE_NAME, queueName);
        intent.putExtra(EXTRA_AUTOPLAY, autoplay);
        intent.putExtra(EXTRA_RESUME_MS, resumeAtMs);
        if (Build.VERSION.SDK_INT >= 26) {
            Api26.start(context, intent);
        } else {
            context.startService(intent);
        }
    }

    /** Own class so old Android versions never load the API 26 call. */
    private static final class Api26 {
        static void start(Context context, Intent intent) {
            context.startForegroundService(intent);
        }
    }

    // ------------------------------------------------------------------- state

    private final Handler handler = new Handler();
    private ArrayList<Track> queue = new ArrayList<Track>();
    private String queueName;         // where the queue comes from (playlist title), or null
    private boolean autoplay;         // the queue grows with recommended songs instead of wrapping around
    private RelatedTask relatedTask;
    private boolean advanceWhenRelated;   // the song ended (or Next was pressed) before the list arrived
    private int index = -1;
    private int queueVersion;         // changes whenever songs are added, moved or removed
    private final java.util.HashSet<String> played = new java.util.HashSet<String>();   // shuffle: songs heard
    private final ArrayList<String> backStack = new ArrayList<String>();                // shuffle: for Previous
    private String shuffleNextId;     // shuffle: the song chosen to follow the current one
    private boolean goingBack;
    private int saveTicks;
    private final java.util.Random random = new java.util.Random();
    private Track track;

    private MediaPlayer player;
    private boolean prepared;
    private boolean completed;        // the last song of the queue has finished
    private int state = STATE_IDLE;
    private String errorDetail = "";
    private int durationMs;
    private int bufferPercent;
    private String lastBase;          // instance whose stream failed last; avoided on retry
    private String altUrl;            // unmodified stream URL, tried if the rebased one fails
    private int autoRetries;
    private boolean countedCurrentTrack;
    private int resumeMs;             // where to continue after a mid-song failure
    private ResolveTask resolveTask;

    // the song after the current one, prepared in advance
    private MediaPlayer nextPlayer;
    private Track nextTrack;
    private boolean nextReady;
    private String nextBase;
    private String nextAlt;
    private boolean nextLocal;
    private boolean playingLocal;
    private String nextFailedId;      // do not try to prebuffer this one again for the current song
    private ResolveTask nextResolveTask;

    private AudioManager audioManager;
    private WifiManager.WifiLock wifiLock;
    private boolean pausedByFocus;
    private boolean foreground;
    private String notificationKey;
    private boolean screenOn = true;
    private String notificationWhenId;
    private long notificationWhen;
    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            screenOn = Intent.ACTION_SCREEN_ON.equals(intent.getAction());
            if (screenOn) {
                updateNotification();   // catch the bar up as the screen comes on
            }
        }
    };
    private Object sessionBridge;             // MediaSessionBridge on Android 5.0+, else null
    private ComponentName buttonReceiver;     // legacy headset/Bluetooth button receiver (before 5.0)
    private Object remoteBridge;              // RemoteControlBridge on Android 4.0 - 4.4 (lock screen), else null
    private PendingIntent openIntent;
    private PendingIntent prevIntent;
    private PendingIntent toggleIntent;
    private PendingIntent nextIntent;
    private PendingIntent stopIntent;

    private final Runnable prepareTimeout = new Runnable() {
        @Override
        public void run() {
            if (!prepared && player != null) {
                L.w("Timed out after " + PREPARE_TIMEOUT_MS + " ms waiting for the stream");
                fail();
            }
        }
    };

    private final Runnable nextTimeout = new Runnable() {
        @Override
        public void run() {
            if (nextPlayer != null && !nextReady) {
                L.w("Timed out while preparing the next song, it will be loaded when needed");
                dropNext(true);
            }
        }
    };

    /** While playing: decide when to start preparing the next song. */
    private final Runnable monitor = new Runnable() {
        @Override
        public void run() {
            if (!isPlaying()) {
                return;
            }
            maybePrebuffer();
            if (++saveTicks >= SAVE_EVERY_TICKS) {
                saveTicks = 0;
                saveResume();
            }
            if (screenOn) {
                updateNotification();   // re-posts only when the progress bar moved a percent
            }
            handler.postDelayed(this, MONITOR_MS);
        }
    };

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (isPlaying()) {
                pauseInternal(false);   // headphones unplugged
            }
        }
    };

    // ---------------------------------------------------------------- queries

    Track getTrack() {
        return track;
    }

    int getIndex() {
        return index;
    }

    int getQueueSize() {
        return queue.size();
    }

    /** A copy of the queue, for the queue view. */
    ArrayList<Track> getQueueCopy() {
        return new ArrayList<Track>(queue);
    }

    String getQueueName() {
        return queueName;
    }

    boolean isAutoplay() {
        return autoplay;
    }

    int getQueueVersion() {
        return queueVersion;
    }

    /** Remembers the queue and position for "Continue" (written on a background thread). */
    private void saveResume() {
        saveResume(false);
    }

    private void saveResume(boolean fromStart) {
        if (track == null || queue.isEmpty() || index < 0 || index >= queue.size()) {
            return;
        }
        final ArrayList<Track> copy = new ArrayList<Track>(queue);
        final int i = index;
        final int pos = !fromStart && state == STATE_READY && prepared ? getPositionMs() : 0;
        final String name = queueName;
        final boolean auto = autoplay;
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                ResumeStore.save(app, copy, i, pos, name, auto);
            }
        }).start();
    }

    private void queueEdited() {
        queueVersion++;
        if (nextTrack != null && !nextMatches(nextTrack)) {
            dropNext(false);
        }
        fetchRelatedIfNeeded();
        saveResume();
        fireChanged();
    }

    /** Puts the song right after the current one. */
    void playNext(Track t) {
        if (t == null || index < 0) {
            return;
        }
        queue.add(index + 1, t);
        shuffleNextId = t.videoId;   // also next when shuffling
        queueEdited();
    }

    /** Puts the song at the end of the queue. */
    void addToQueue(Track t) {
        if (t == null) {
            return;
        }
        queue.add(t);
        queueEdited();
    }

    /** Drag and drop in the queue view. */
    void moveInQueue(int from, int to) {
        int n = queue.size();
        if (from < 0 || to < 0 || from >= n || to >= n || from == to) {
            return;
        }
        Track t = queue.remove(from);
        queue.add(to, t);
        if (index == from) {
            index = to;
        } else if (from < index && to >= index) {
            index--;
        } else if (from > index && to <= index) {
            index++;
        }
        queueEdited();
    }

    /** Shuffle or repeat was switched. */
    void modeChanged() {
        shuffleNextId = null;
        if (nextTrack != null && !nextMatches(nextTrack)) {
            dropNext(false);
        }
        fireChanged();
    }

    /**
     * Takes a song out of the queue (for example a video that is not music). If it is the one
     * playing, the next song in line starts; if it is the only song, playback stops.
     */
    void removeFromQueue(int position) {
        if (position < 0 || position >= queue.size()) {
            return;
        }
        if (queue.size() == 1) {
            stopPlayback();
            return;
        }
        Track removed = queue.remove(position);
        queueVersion++;
        if (nextPlayer != null && nextTrack != null && nextTrack.videoId.equals(removed.videoId)) {
            dropNext(false);   // the song prepared in advance is the removed one
        }
        if (position < index) {
            index--;
            fireChanged();
        } else if (position > index) {
            fetchRelatedIfNeeded();   // the last song of an autoplay queue may have been removed
            fireChanged();
        } else {
            if (index >= queue.size()) {
                index = 0;
            }
            startIndex(index);
        }
    }

    /** Plays the song at this position of the current queue. */
    void jumpTo(int position) {
        if (position >= 0 && position < queue.size()) {
            startIndex(position);
        }
    }

    int getState() {
        return state;
    }

    String getErrorDetail() {
        return errorDetail;
    }

    int getDurationMs() {
        return durationMs;
    }

    int getBufferPercent() {
        return bufferPercent;
    }

    boolean isPlaying() {
        try {
            return player != null && prepared && player.isPlaying();
        } catch (IllegalStateException e) {
            return false;
        }
    }

    /** Audio session of the current MediaPlayer (for the visualiser), or 0. */
    int getAudioSessionId() {
        try {
            return player == null ? 0 : player.getAudioSessionId();
        } catch (IllegalStateException e) {
            return 0;
        }
    }

    int getPositionMs() {
        if (player == null || !prepared || completed) {
            return 0;
        }
        try {
            return player.getCurrentPosition();
        } catch (IllegalStateException e) {
            return 0;
        }
    }

    // --------------------------------------------------------------- lifecycle

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        registerReceiver(noisyReceiver, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        IntentFilter screenFilter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(screenReceiver, screenFilter);
        try {
            screenOn = ((android.os.PowerManager) getSystemService(Context.POWER_SERVICE)).isScreenOn();
        } catch (RuntimeException e) {
            screenOn = true;
        }

        Intent open = MainActivity.externalIntent(this, MainActivity.ACTION_OPEN_PLAYER);
        openIntent = PendingIntent.getActivity(this, 0, open, 0);
        prevIntent = serviceIntent(0, ACTION_PREV);
        toggleIntent = serviceIntent(1, ACTION_TOGGLE);
        nextIntent = serviceIntent(2, ACTION_NEXT);
        stopIntent = serviceIntent(3, ACTION_STOP);
        Http.init(getApplicationContext());   // the service can be started by the widget without any screen
        DownloadStore.init(this);
        HistoryStore.init(this);
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                sessionBridge = new MediaSessionBridge(this);
            } catch (RuntimeException e) {
                L.w("Could not create the media session", e);
            }
        } else {
            buttonReceiver = new ComponentName(getPackageName(), MediaButtonReceiver.class.getName());
            if (Build.VERSION.SDK_INT >= 14) {
                try {
                    remoteBridge = new RemoteControlBridge(this, audioManager, buttonReceiver);
                } catch (RuntimeException e) {
                    L.w("Could not create the lock screen remote control", e);
                }
            }
        }
        L.i("Playback service created");
    }

    private PendingIntent serviceIntent(int requestCode, String action) {
        return controlIntent(this, requestCode, action);
    }

    /** PendingIntent that sends a control action (ACTION_TOGGLE, ...) to the service; also used by the widget. */
    static PendingIntent controlIntent(Context context, int requestCode, String action) {
        Intent intent = new Intent(context, PlaybackService.class);
        intent.setAction(action);
        return PendingIntent.getService(context, requestCode, intent, 0);
    }

    @Override
    @SuppressWarnings("unchecked")
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_PLAY.equals(action)) {
            Object tracks = intent.getSerializableExtra(EXTRA_TRACKS);
            if (tracks instanceof ArrayList) {
                queueName = intent.getStringExtra(EXTRA_QUEUE_NAME);
                autoplay = intent.getBooleanExtra(EXTRA_AUTOPLAY, false);
                advanceWhenRelated = false;
                handlePlay((ArrayList<Track>) tracks, intent.getIntExtra(EXTRA_POSITION, 0));
                int at = intent.getIntExtra(EXTRA_RESUME_MS, 0);
                if (at > 0 && state != STATE_READY) {
                    resumeMs = at;   // used when the song is prepared
                }
            }
        } else if (ACTION_TOGGLE.equals(action)) {
            if (track == null) {
                // Widget play button while idle: start with the last played songs.
                List<Track> recent = HistoryStore.recent();
                if (!recent.isEmpty()) {
                    handlePlay(new ArrayList<Track>(recent), 0);
                }
            } else {
                toggle();
            }
        } else if (ACTION_NEXT.equals(action)) {
            next();
        } else if (ACTION_PREV.equals(action)) {
            prev();
        } else if (ACTION_STOP.equals(action)) {
            stopPlayback();
            return START_NOT_STICKY;
        }
        if (track == null) {
            stopSelf();
        }
        return START_NOT_STICKY;   // do not come back on their own after being killed
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        if (instance == this) {
            instance = null;
        }
        try {
            unregisterReceiver(noisyReceiver);
        } catch (IllegalArgumentException ignored) {
            // not registered
        }
        try {
            unregisterReceiver(screenReceiver);
        } catch (IllegalArgumentException ignored) {
            // not registered
        }
        releasePlayer();
        dropNext(false);
        if (resolveTask != null) {
            resolveTask.cancel(true);
        }
        abandonFocus();
        releaseButtons();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(PlayerNotification.ID);
        }
        L.i("Playback service destroyed");
        super.onDestroy();
        PlayerWidget.refresh(getApplicationContext());
        fireChanged();
    }

    // ---------------------------------------------------------------- controls

    private void handlePlay(ArrayList<Track> newQueue, int position) {
        if (newQueue.isEmpty() || position < 0 || position >= newQueue.size()) {
            return;
        }
        Track wanted = newQueue.get(position);
        played.clear();
        backStack.clear();
        shuffleNextId = null;
        queueVersion++;
        boolean active = state == STATE_LOADING || state == STATE_BUFFERING || state == STATE_READY;
        queue = newQueue;
        if (active && track != null && track.videoId.equals(wanted.videoId)) {
            // Same song already on its way or playing: keep it running, just take the new queue.
            index = position;
            track = wanted;
            if (nextTrack != null && !nextMatches(nextTrack)) {
                dropNext(false);
            }
            fetchRelatedIfNeeded();
            changed();
            return;
        }
        startIndex(position);
    }

    /** Play button of a headset or the media session: only does something when paused. */
    void resume() {
        if (state == STATE_READY && player != null && prepared && !isPlaying()) {
            resumeInternal();
        } else if (state == STATE_LOOKUP_FAILED || state == STATE_PLAY_FAILED) {
            toggle();   // failed earlier: try again
        }
    }

    /** Pause button of a headset or the media session. */
    void pause() {
        if (isPlaying()) {
            pauseInternal(false);
        }
    }

    void toggle() {
        if (state == STATE_LOADING || state == STATE_BUFFERING || track == null) {
            return;
        }
        if (state != STATE_READY || player == null) {
            autoRetries = 0;       // failed before: try again, on another instance if needed
            startPlayback();
            return;
        }
        if (isPlaying()) {
            pauseInternal(false);
        } else {
            resumeInternal();
        }
    }

    private int indexOfId(String id) {
        for (int i = 0; i < queue.size(); i++) {
            if (i != index && queue.get(i).videoId.equals(id)) {
                return i;
            }
        }
        return -1;
    }

    /** Shuffle: a random song that was not heard yet (everything is fair game again after a full round). */
    private int pickShuffle(int repeat) {
        ArrayList<Integer> fresh = new ArrayList<Integer>();
        for (int i = 0; i < queue.size(); i++) {
            if (i != index && !played.contains(queue.get(i).videoId)) {
                fresh.add(i);
            }
        }
        if (fresh.isEmpty() && repeat != Settings.REPEAT_OFF && !autoplay) {
            for (int i = 0; i < queue.size(); i++) {
                if (i != index) {
                    fresh.add(i);
                }
            }
        }
        return fresh.isEmpty() ? -1 : fresh.get(random.nextInt(fresh.size()));
    }

    /** Index of the song after the current one (wraps unless repeat is off). -1 if there is none. */
    private int nextIndex() {
        if (index < 0 || queue.size() < 2) {
            return -1;
        }
        int repeat = Settings.repeat(this);
        if (Settings.shuffle(this)) {
            int n = shuffleNextId == null ? -1 : indexOfId(shuffleNextId);
            if (n < 0) {
                n = pickShuffle(repeat);
                shuffleNextId = n < 0 ? null : queue.get(n).videoId;
            }
            if (n >= 0) {
                return n;
            }
            if (!autoplay) {
                return -1;   // everything was heard and repeat is off
            }
        }
        if (index == queue.size() - 1 && (autoplay || repeat == Settings.REPEAT_OFF)) {
            return -1;   // autoplay: the recommendations are appended when they arrive
        }
        return (index + 1) % queue.size();
    }

    private boolean nextMatches(Track t) {
        int n = nextIndex();
        return n >= 0 && queue.get(n).videoId.equals(t.videoId);
    }

    void next() {
        int n = nextIndex();
        if (n >= 0) {
            startIndex(n);
        } else if (autoplay && index >= 0) {
            advanceWhenRelated = true;
            fetchRelatedIfNeeded();
            if (relatedTask == null) {
                advanceWhenRelated = false;   // nothing to wait for
            }
        }
    }

    /** Autoplay: at the end of the queue, asks for songs related to the last one and appends them. */
    private void fetchRelatedIfNeeded() {
        if (!autoplay || relatedTask != null || queue.isEmpty() || index != queue.size() - 1) {
            return;
        }
        relatedTask = new RelatedTask(queue.get(queue.size() - 1));
        Tasks.run(relatedTask);
    }

    private class RelatedTask extends AsyncTask<Void, Void, List<Track>> {
        private final Track seed;

        RelatedTask(Track seed) {
            this.seed = seed;
        }

        @Override
        protected List<Track> doInBackground(Void... params) {
            try {
                return YtApi.related(seed);
            } catch (IOException e) {
                L.w("No related songs: " + L.describe(e));
                return null;
            }
        }

        @Override
        protected void onPostExecute(List<Track> found) {
            if (relatedTask != this) {
                return;
            }
            relatedTask = null;
            boolean wait = advanceWhenRelated;
            advanceWhenRelated = false;
            if (!autoplay || found == null || queue.isEmpty()
                    || !queue.get(queue.size() - 1).videoId.equals(seed.videoId)) {
                return;   // failed, or the queue changed meanwhile
            }
            java.util.HashSet<String> have = new java.util.HashSet<String>();
            for (int i = 0; i < queue.size(); i++) {
                have.add(queue.get(i).videoId);
            }
            int added = 0;
            for (int i = 0; i < found.size() && added < MAX_RELATED_ADDED; i++) {
                if (Settings.allowTrack(PlaybackService.this, found.get(i)) && have.add(found.get(i).videoId)) {
                    queue.add(found.get(i));
                    added++;
                }
            }
            if (added == 0) {
                return;
            }
            queueVersion++;
            if (wait && index == queue.size() - added - 1) {
                startIndex(index + 1);
            } else {
                changed();
            }
        }
    }

    void prev() {
        if (isPlaying() && getPositionMs() > RESTART_THRESHOLD_MS) {
            player.seekTo(0);   // like most players: the first press restarts the song
            return;
        }
        if (Settings.shuffle(this) && !backStack.isEmpty()) {
            String id = backStack.remove(backStack.size() - 1);
            int i = indexOfId(id);
            if (i >= 0) {
                goingBack = true;
                startIndex(i);
                goingBack = false;
                return;
            }
        }
        if (index > 0) {
            startIndex(index - 1);
        } else if (index == 0 && queue.size() > 1 && !autoplay) {
            startIndex(queue.size() - 1);   // wrap to the last song
        }
    }

    void seekTo(int ms) {
        if (state == STATE_READY && player != null && prepared) {
            completed = false;
            player.seekTo(ms);
        }
    }

    void stopPlayback() {
        saveResume();
        if (resolveTask != null) {
            resolveTask.cancel(true);
            resolveTask = null;
        }
        releasePlayer();
        dropNext(false);
        abandonFocus();
        queue = new ArrayList<Track>();
        index = -1;
        track = null;
        state = STATE_IDLE;
        foreground = false;
        notificationKey = null;
        stopForeground(true);
        updateSession();
        PlayerWidget.refresh(this);
        stopSelf();
        fireChanged();
    }

    private void pauseInternal(boolean byFocus) {
        try {
            player.pause();
        } catch (IllegalStateException e) {
            return;
        }
        pausedByFocus = byFocus;
        saveResume();
        handler.removeCallbacks(monitor);
        setWifiLock(false);
        changed();
    }

    private void resumeInternal() {
        pausedByFocus = false;
        requestFocus();
        setWifiLock(true);
        if (completed) {
            completed = false;
            player.seekTo(0);
        }
        player.start();
        startMonitor();
        changed();
    }

    // ------------------------------------------------------------ track change

    private void startIndex(int i) {
        if (track != null && !goingBack && i != index && Settings.shuffle(this)) {
            backStack.add(track.videoId);
            while (backStack.size() > 50) {
                backStack.remove(0);
            }
        }
        index = i;
        track = queue.get(i);
        countedCurrentTrack = false;
        played.add(track.videoId);
        if (track.videoId.equals(shuffleNextId)) {
            shuffleNextId = null;
        }
        saveResume(true);
        fetchRelatedIfNeeded();
        lastBase = null;
        altUrl = null;
        autoRetries = 0;
        resumeMs = 0;
        nextFailedId = null;
        if (nextPlayer != null && nextTrack != null && nextTrack.videoId.equals(track.videoId)) {
            adoptNext();
        } else {
            dropNext(false);
            startPlayback();
        }
    }

    private void startPlayback() {
        if (resolveTask != null) {
            resolveTask.cancel(true);   // a late answer for an old request must not start a second player
        }
        releasePlayer();
        state = STATE_LOADING;
        errorDetail = "";
        ImageLoader.prefetch(track.thumbSmall);   // for the notification
        resolveTask = new ResolveTask(track, false, lastBase);
        run(resolveTask);
        changed();
    }

    /** The prebuffered song becomes the current one. */
    private void adoptNext() {
        if (resolveTask != null) {
            resolveTask.cancel(true);
            resolveTask = null;
        }
        releasePlayer();
        handler.removeCallbacks(nextTimeout);
        boolean ready = nextReady;
        player = nextPlayer;
        lastBase = nextBase;
        altUrl = nextAlt;
        playingLocal = nextLocal;
        nextPlayer = null;
        nextTrack = null;
        nextReady = false;
        errorDetail = "";
        L.i("Using the prebuffered song" + (ready ? "" : " (still loading)"));
        if (ready) {
            onCurrentPrepared(player);
        } else {
            state = STATE_BUFFERING;
            handler.postDelayed(prepareTimeout, PREPARE_TIMEOUT_MS);
            changed();
        }
    }

    private void prepare(String url) {
        try {
            MediaPlayer mp = createPlayer();
            player = mp;
            mp.setDataSource(url);
            setWifiLock(true);
            state = STATE_BUFFERING;
            mp.prepareAsync();
            handler.postDelayed(prepareTimeout, PREPARE_TIMEOUT_MS);
            changed();
        } catch (Exception e) {
            L.e("MediaPlayer setup failed for " + url, e);
            fail();
        }
    }

    private MediaPlayer createPlayer() {
        MediaPlayer mp = new MediaPlayer();
        mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
        mp.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
        mp.setOnPreparedListener(this);
        mp.setOnCompletionListener(this);
        mp.setOnErrorListener(this);
        mp.setOnBufferingUpdateListener(this);
        return mp;
    }

    /** Playback did not start (or broke): try the unmodified URL, then other instances, then give up. */
    private void fail() {
        if (playingLocal && !prepared) {
            // The saved file is unusable: forget it and stream the song instead.
            L.w("Downloaded file of " + track.videoId + " does not play; removing it");
            DownloadStore.remove(track.videoId);
            playingLocal = false;
            startPlayback();
            return;
        }
        releasePlayer();
        if (altUrl != null) {
            String url = altUrl;
            altUrl = null;
            L.i("Trying the stream URL exactly as the instance returned it");
            prepare(url);
            return;
        }
        if (autoRetries < MAX_AUTO_RETRIES) {
            autoRetries++;
            L.i("Retrying on another instance (" + autoRetries + "/" + MAX_AUTO_RETRIES + ")");
            startPlayback();
            return;
        }
        resumeMs = 0;
        state = STATE_PLAY_FAILED;
        abandonFocus();
        changed();
    }

    /**
     * MediaPlayer.release() can block for a long time while a stalled HTTP stream is still being
     * read (Android 4.0 waits for the socket, which froze the UI and caused an ANR), so it runs
     * on its own thread. The listeners are removed first so nothing calls back into the service.
     */
    private static void releaseAsync(final MediaPlayer mp) {
        try {
            mp.setOnPreparedListener(null);
            mp.setOnCompletionListener(null);
            mp.setOnErrorListener(null);
            mp.setOnBufferingUpdateListener(null);
        } catch (Exception ignored) {
            // already gone
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    mp.release();
                } catch (Exception ignored) {
                    // nothing to do
                }
            }
        }, "iview-release");
        t.start();
    }

    private void releasePlayer() {
        handler.removeCallbacks(monitor);
        handler.removeCallbacks(prepareTimeout);
        if (player != null) {
            releaseAsync(player);
            player = null;
        }
        setWifiLock(false);
        prepared = false;
        completed = false;
        durationMs = 0;
        bufferPercent = 0;
    }

    // ---------------------------------------------------------------- prebuffer

    private void maybePrebuffer() {
        if (Build.VERSION.SDK_INT < 16) {
            // The Android 4.0 media server cannot keep two HTTP streams going: with the next song
            // loading beside the current one it died mid-song ("media server died, error 100").
            return;
        }
        if (nextPlayer != null || nextResolveTask != null || player == null || !Settings.autoplay(this)) {
            return;
        }
        int nextIndex = nextIndex();
        if (nextIndex < 0) {
            return;
        }
        Track target = queue.get(nextIndex);
        if (target.videoId.equals(nextFailedId)) {
            return;
        }
        if (getPositionMs() < PREBUFFER_AFTER_MS && durationMs > 2 * PREBUFFER_AFTER_MS) {
            return;
        }
        L.i("Preparing the next song in advance: " + target.title);
        ImageLoader.prefetch(target.thumbSmall);
        nextResolveTask = new ResolveTask(target, true, null);
        run(nextResolveTask);
    }

    private void onNextResolved(ResolveTask task, YtApi.Resolved resolved) {
        nextResolveTask = null;
        Track target = task.target;
        if (resolved == null) {
            nextFailedId = target.videoId;
            return;
        }
        if (!nextMatches(target)) {
            return;   // the queue moved on while the lookup ran
        }
        try {
            MediaPlayer mp = createPlayer();
            mp.setDataSource(resolved.url);
            nextPlayer = mp;
            nextTrack = target;
            nextReady = false;
            nextBase = resolved.base;
            nextAlt = resolved.altUrl;
            nextLocal = resolved.local;
            mp.prepareAsync();
            handler.postDelayed(nextTimeout, PREPARE_TIMEOUT_MS);
        } catch (Exception e) {
            L.w("Could not prepare the next song", e);
            dropNext(true);
            nextFailedId = target.videoId;
        }
    }

    /** Throws the prepared (or preparing) next song away. markFailed: do not try it again for now. */
    private void dropNext(boolean markFailed) {
        if (nextResolveTask != null) {
            nextResolveTask.cancel(true);
            nextResolveTask = null;
        }
        handler.removeCallbacks(nextTimeout);
        if (markFailed && nextTrack != null) {
            nextFailedId = nextTrack.videoId;
        }
        if (nextPlayer != null) {
            releaseAsync(nextPlayer);
            nextPlayer = null;
        }
        nextTrack = null;
        nextReady = false;
    }

    // -------------------------------------------------------- player callbacks

    @Override
    public void onPrepared(MediaPlayer mp) {
        if (mp == player) {
            onCurrentPrepared(mp);
        } else if (mp == nextPlayer) {
            handler.removeCallbacks(nextTimeout);
            nextReady = true;
            L.i("Next song is ready");
        }
    }

    private void onCurrentPrepared(MediaPlayer mp) {
        handler.removeCallbacks(prepareTimeout);
        autoRetries = 0;
        altUrl = null;   // this URL works; the fallback must not be used if it breaks later
        prepared = true;
        completed = false;
        durationMs = mp.getDuration();
        if (durationMs <= 0) {
            durationMs = track.lengthSeconds * 1000;
        }
        L.i("Prepared, duration " + durationMs + " ms");
        int start = resumeMs > 0 && resumeMs < durationMs ? resumeMs : 0;
        resumeMs = 0;
        if (start > 0) {
            L.i("Continuing at " + start + " ms");
            mp.seekTo(start);
        }
        state = STATE_READY;
        pausedByFocus = false;
        requestFocus();
        registerButtons();
        setWifiLock(true);
        mp.start();
        if (!countedCurrentTrack) {
            HistoryStore.record(track);
            countedCurrentTrack = true;
        }
        startMonitor();
        changed();
    }

    @Override
    public void onBufferingUpdate(MediaPlayer mp, int percent) {
        if (mp == player) {
            bufferPercent = percent;
        }
    }

    @Override
    public void onCompletion(MediaPlayer mp) {
        if (mp != player) {
            return;
        }
        L.d("Playback completed");
        if (Settings.repeat(this) == Settings.REPEAT_ONE) {
            try {
                completed = false;
                player.seekTo(0);
                player.start();
                HistoryStore.record(track);
                startMonitor();
                changed();
            } catch (IllegalStateException e) {
                startIndex(index);
            }
            return;
        }
        if (!Settings.autoplay(this)) {
            // Autoplay is off: the song just ends (Next / Previous still work).
            dropNext(false);
            completed = true;
            handler.removeCallbacks(monitor);
            changed();
            return;
        }
        int n = nextIndex();
        if (n >= 0) {
            startIndex(n);   // after the last song the queue starts over
            return;
        }
        if (autoplay && index >= 0 && index == queue.size() - 1) {
            advanceWhenRelated = true;   // continue as soon as the recommendations are there
            fetchRelatedIfNeeded();
        }
        completed = true;
        handler.removeCallbacks(monitor);
        changed();
    }

    @Override
    public boolean onError(MediaPlayer mp, int what, int extra) {
        L.e("MediaPlayer error what=" + what + " extra=" + extra, null);
        if (mp == nextPlayer) {
            dropNext(true);   // the next song just gets loaded normally when it is its turn
            return true;
        }
        if (mp != player) {
            return true;
        }
        resumeMs = 0;
        if (prepared) {   // broke in the middle of the song: carry on from there on another instance
            try {
                resumeMs = mp.getCurrentPosition();
            } catch (IllegalStateException ignored) {
                // position unknown, start over
            }
        }
        fail();
        return true;
    }

    // ----------------------------------------------------------- audio focus

    private void requestFocus() {
        if (audioManager != null) {
            audioManager.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
    }

    private void abandonFocus() {
        if (audioManager != null) {
            audioManager.abandonAudioFocus(this);
        }
    }

    @Override
    public void onAudioFocusChange(int change) {
        if (player == null || !prepared) {
            return;
        }
        try {
            switch (change) {
                case AudioManager.AUDIOFOCUS_LOSS:
                    if (isPlaying()) {
                        pauseInternal(false);
                    }
                    break;
                case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                    if (isPlaying()) {
                        pauseInternal(true);
                    }
                    break;
                case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                    player.setVolume(0.2f, 0.2f);
                    break;
                case AudioManager.AUDIOFOCUS_GAIN:
                    player.setVolume(1f, 1f);
                    if (pausedByFocus) {
                        resumeInternal();
                    }
                    break;
                default:
                    break;
            }
        } catch (IllegalStateException e) {
            L.w("Audio focus change ignored", e);
        }
    }

    // ------------------------------------------------------------------ locks

    /** Keeps WiFi awake while streaming with the screen off. */
    private void setWifiLock(boolean hold) {
        try {
            if (hold) {
                if (wifiLock == null) {
                    WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    if (wm == null) {
                        return;
                    }
                    wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL, "iView");
                    wifiLock.setReferenceCounted(false);
                }
                if (!wifiLock.isHeld()) {
                    wifiLock.acquire();
                }
            } else if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (RuntimeException e) {
            L.w("WiFi lock unavailable", e);   // e.g. permission missing
        }
    }

    // ------------------------------------------------------------ notification

    private void startMonitor() {
        handler.removeCallbacks(monitor);
        handler.post(monitor);
    }

    /** Something changed: refresh the notification and tell the screens. */
    private void changed() {
        updateNotification();
        updateSession();
        PlayerWidget.refresh(this);
        fireChanged();
    }

    // -------------------------------------------------- headset / Bluetooth buttons

    /** Makes this app the one that gets play/pause/next/previous from headsets and Bluetooth. */
    private void registerButtons() {
        if (buttonReceiver != null && audioManager != null) {
            try {
                audioManager.registerMediaButtonEventReceiver(buttonReceiver);   // moves us to the top again
            } catch (RuntimeException e) {
                L.w("Could not register the media button receiver", e);
            }
        }
        if (remoteBridge != null) {
            ((RemoteControlBridge) remoteBridge).register();   // again on every play, like Play Music
        }
    }

    private void releaseButtons() {
        if (buttonReceiver != null && audioManager != null) {
            try {
                audioManager.unregisterMediaButtonEventReceiver(buttonReceiver);
            } catch (RuntimeException e) {
                L.w("Could not unregister the media button receiver", e);
            }
        }
        if (sessionBridge != null) {
            ((MediaSessionBridge) sessionBridge).release();
            sessionBridge = null;
        }
        if (remoteBridge != null) {
            ((RemoteControlBridge) remoteBridge).release();
            remoteBridge = null;
        }
    }

    /** Keeps the media session (Android 5.0+) or the lock screen remote control (4.0 - 4.4) in sync. */
    private void updateSession() {
        if (sessionBridge == null && remoteBridge == null) {
            return;
        }
        Bitmap art = null;
        if (track != null) {
            art = ImageLoader.getCached(track.thumbLarge);
            if (art == null) {
                art = ImageLoader.getCached(track.thumbSmall);
            }
        }
        try {
            if (sessionBridge != null) {
                ((MediaSessionBridge) sessionBridge).update(track, state, isPlaying(),
                        getPositionMs(), durationMs, art);
            }
            if (remoteBridge != null) {
                ((RemoteControlBridge) remoteBridge).update(track, state, isPlaying(),
                        getPositionMs(), durationMs, art);
            }
        } catch (RuntimeException e) {
            L.w("Media session update failed", e);
        }
    }

    /** The first call turns the service into a foreground service; later ones only post when needed. */
    private void updateNotification() {
        if (track == null) {
            return;
        }
        boolean playing = isPlaying();
        Bitmap art = ImageLoader.getCached(track.thumbSmall);
        int permille = -1;
        if (Settings.notificationProgress(this) && durationMs > 0) {
            permille = (int) ((long) getPositionMs() * 1000 / durationMs);
            permille = Math.max(0, Math.min(1000, permille));
            // Every re-post redraws the notification, which is visible on Android 4.x, so there
            // the bar only moves in 5% steps (about every 8 s); newer versions use 1%.
            int step = Build.VERSION.SDK_INT < 21 && !PlayerNotification.STANDARD_4X ? 50 : 10;
            permille -= permille % step;
        }
        if (!track.videoId.equals(notificationWhenId)) {
            notificationWhenId = track.videoId;
            notificationWhen = System.currentTimeMillis();
        }
        String key = track.videoId + (playing ? "|1" : "|0") + (art != null ? "|a" : "|n")
                + "|" + permille;
        // A paused (or finished) song may be swiped away, like in modern players: the service
        // leaves the foreground and the notification stops being ongoing.
        boolean swipeable = state == STATE_READY && !playing;
        key += swipeable ? "|w" : "";
        if (key.equals(notificationKey) && foreground != swipeable) {
            return;
        }
        notificationKey = key;
        android.app.Notification n = PlayerNotification.build(this, track, playing, art,
                openIntent, prevIntent, toggleIntent, nextIntent, stopIntent,
                sessionBridge == null ? null : ((MediaSessionBridge) sessionBridge).getToken(),
                permille, notificationWhen, !swipeable);
        if (swipeable) {
            if (foreground) {
                stopForeground(false);   // keep the notification, but it can be swiped away
                foreground = false;
            }
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(PlayerNotification.ID, n);
            }
        } else if (!foreground) {
            startForeground(PlayerNotification.ID, n);
            foreground = true;
        } else {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(PlayerNotification.ID, n);
            }
        }
    }

    // ------------------------------------------------------------ stream lookup

    private void run(ResolveTask task) {
        Tasks.run(task);
    }

    private class ResolveTask extends AsyncTask<Void, Void, YtApi.Resolved> {
        final Track target;
        final boolean forNext;
        final String avoidBase;
        String error = "";

        ResolveTask(Track target, boolean forNext, String avoidBase) {
            this.target = target;
            this.forNext = forNext;
            this.avoidBase = avoidBase;
        }

        @Override
        protected YtApi.Resolved doInBackground(Void... params) {
            try {
                java.io.File saved = DownloadStore.find(target.videoId);
                if (saved != null) {
                    return new YtApi.Resolved(saved.getAbsolutePath(), null, null, true);
                }
                return YtApi.resolveAudioUrl(target, avoidBase);
            } catch (IOException e) {
                L.w("Could not find a stream for " + target.videoId, e);
                error = L.describe(e);
            } catch (RuntimeException e) {
                L.e("Unexpected error while looking up the stream", e);
                error = L.describe(e);
            }
            return null;
        }

        @Override
        protected void onPostExecute(YtApi.Resolved resolved) {
            if (isCancelled()) {
                return;
            }
            if (forNext) {
                if (this == nextResolveTask) {
                    onNextResolved(this, resolved);
                }
                return;
            }
            if (this != resolveTask) {
                return;
            }
            resolveTask = null;
            if (resolved == null) {
                state = STATE_LOOKUP_FAILED;
                errorDetail = error;
                changed();
                return;
            }
            lastBase = resolved.base;   // avoided next time if this one does not play
            altUrl = resolved.altUrl;
            playingLocal = resolved.local;
            L.i("Streaming: " + resolved.url);
            prepare(resolved.url);
        }
    }
}
