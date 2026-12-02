package com.ntvdm.iview;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.media.RemoteControlClient;

/**
 * Android 4.0 - 4.4: lock screen (and remote display) controls through a RemoteControlClient,
 * set up the same way Google Play Music 4.x does it: media button receiver and client are
 * registered again on every play (that puts us back on top of the system's list), the client gets
 * the full metadata set in one go, and the old "com.android.music" broadcasts are sent too for
 * lock screens and widgets that listen to those instead (some Samsung ROMs, car kits).
 * Button presses arrive at {@link MediaButtonReceiver}. Android 5.0+ uses the MediaSession instead.
 */
final class RemoteControlBridge {
    private static final int META_ALBUM = 1;
    private static final int META_ARTIST = MediaMetadataRetriever.METADATA_KEY_ARTIST;       // 2
    private static final int META_TITLE = MediaMetadataRetriever.METADATA_KEY_TITLE;         // 7
    private static final int META_DURATION = MediaMetadataRetriever.METADATA_KEY_DURATION;   // 9
    private static final int META_ALBUM_ARTIST = 13;

    private final Context context;
    private final AudioManager audioManager;
    private final RemoteControlClient client;
    private final ComponentName buttonReceiver;
    private boolean registered;
    private String metadataFor;
    private int metadataDuration = -1;
    private boolean artShown;
    private int lastBroadcastState = -1;
    private String broadcastFor;

    RemoteControlBridge(Context context, AudioManager audioManager, ComponentName buttonReceiver) {
        this.context = context.getApplicationContext();
        this.audioManager = audioManager;
        this.buttonReceiver = buttonReceiver;
        Intent buttonIntent = new Intent(Intent.ACTION_MEDIA_BUTTON);
        buttonIntent.setComponent(buttonReceiver);
        client = new RemoteControlClient(PendingIntent.getBroadcast(context, 0, buttonIntent, 0));
        client.setTransportControlFlags(RemoteControlClient.FLAG_KEY_MEDIA_PREVIOUS
                | RemoteControlClient.FLAG_KEY_MEDIA_NEXT
                | RemoteControlClient.FLAG_KEY_MEDIA_PLAY
                | RemoteControlClient.FLAG_KEY_MEDIA_PAUSE
                | RemoteControlClient.FLAG_KEY_MEDIA_STOP);
    }

    /**
     * (Re-)registers the media button receiver and the client, in that order. Called every time
     * playback starts or resumes, like Play Music does: a later registration moves us to the top
     * of the list the lock screen follows.
     */
    void register() {
        try {
            audioManager.registerMediaButtonEventReceiver(buttonReceiver);
            audioManager.registerRemoteControlClient(client);
            if (!registered) {
                L.i("Lock screen remote control registered");
            }
            registered = true;
        } catch (RuntimeException e) {
            L.w("Could not register the lock screen remote control", e);
        }
    }

    /**
     * @param state one of the PlaybackService.STATE_* values
     * @param art cover or null
     */
    void update(Track track, int state, boolean playing, int positionMs, int durationMs, Bitmap art) {
        if (!registered) {
            if (track == null || state == PlaybackService.STATE_IDLE) {
                return;
            }
            register();
        }
        if (track == null || state == PlaybackService.STATE_IDLE) {
            client.setPlaybackState(RemoteControlClient.PLAYSTATE_STOPPED);   // stays registered, like Play Music
            metadataFor = null;
            artShown = false;
            return;
        }
        boolean newArt = art != null && !artShown;
        if (!track.videoId.equals(metadataFor) || durationMs != metadataDuration || newArt) {
            if (!track.videoId.equals(metadataFor)) {
                artShown = false;
            }
            metadataFor = track.videoId;
            metadataDuration = durationMs;
            String author = track.author == null ? "" : track.author;
            String album = context.getString(R.string.app_name);
            RemoteControlClient.MetadataEditor editor = client.editMetadata(true);
            editor.putString(META_ALBUM, album);
            editor.putString(META_ALBUM_ARTIST, author);
            editor.putString(META_ARTIST, author);
            editor.putString(META_TITLE, track.title);
            editor.putLong(META_DURATION, durationMs > 0 ? durationMs : 0);
            if (art != null && !art.isRecycled()) {
                editor.putBitmap(RemoteControlClient.MetadataEditor.BITMAP_KEY_ARTWORK, copyOf(art));
                artShown = true;
            }
            editor.apply();
        }
        int playState;
        if (playing) {
            playState = RemoteControlClient.PLAYSTATE_PLAYING;
        } else if (state == PlaybackService.STATE_LOADING || state == PlaybackService.STATE_BUFFERING) {
            playState = RemoteControlClient.PLAYSTATE_BUFFERING;
        } else if (state == PlaybackService.STATE_LOOKUP_FAILED || state == PlaybackService.STATE_PLAY_FAILED) {
            playState = RemoteControlClient.PLAYSTATE_ERROR;
        } else {
            playState = RemoteControlClient.PLAYSTATE_PAUSED;
        }
        client.setPlaybackState(playState);   // the one-argument form works on every 4.x version
        sendLegacyBroadcasts(track, playing, positionMs, durationMs);
    }

    /** "com.android.music.metachanged" / "playstatechanged": the pre-RemoteControlClient way, still read by some lock screens. */
    private void sendLegacyBroadcasts(Track track, boolean playing, int positionMs, int durationMs) {
        int stateKey = playing ? 1 : 0;
        boolean newSong = !track.videoId.equals(broadcastFor);
        if (!newSong && stateKey == lastBroadcastState) {
            return;
        }
        broadcastFor = track.videoId;
        lastBroadcastState = stateKey;
        try {
            Intent i = new Intent(newSong ? "com.android.music.metachanged"
                    : "com.android.music.playstatechanged");
            i.putExtra("id", (long) track.videoId.hashCode());
            i.putExtra("artist", track.author == null ? "" : track.author);
            i.putExtra("album", context.getString(R.string.app_name));
            i.putExtra("track", track.title);
            i.putExtra("playing", playing);
            i.putExtra("duration", (long) durationMs);
            i.putExtra("position", (long) positionMs);
            i.putExtra("package", context.getPackageName());
            context.sendBroadcast(i);
            if (newSong) {
                Intent s = new Intent("com.android.music.playstatechanged");
                s.putExtras(i);
                context.sendBroadcast(s);
            }
        } catch (RuntimeException e) {
            L.w("Could not send the music broadcast", e);
        }
    }

    /** Service is going away: unregister like Play Music does in onDestroy. */
    void release() {
        if (registered) {
            try {
                client.setPlaybackState(RemoteControlClient.PLAYSTATE_STOPPED);
                audioManager.unregisterRemoteControlClient(client);
            } catch (RuntimeException e) {
                L.w("Could not unregister the remote control client", e);
            }
            registered = false;
        }
    }

    /** The system recycles artwork it was given, so never hand it the shared cached bitmap. */
    private static Bitmap copyOf(Bitmap b) {
        try {
            Bitmap c = b.copy(Bitmap.Config.ARGB_8888, false);
            return c != null ? c : b;
        } catch (Throwable t) {
            return b;
        }
    }
}
