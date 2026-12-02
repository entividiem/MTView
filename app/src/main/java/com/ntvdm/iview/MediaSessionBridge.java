package com.ntvdm.iview;

import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;

/**
 * Android 5.0+: a MediaSession is how the system delivers headset and Bluetooth buttons
 * (play/pause, next, previous) and shows the song on car stereos. The session token is also given to
 * the notification, which is what shows the controls on the lock screen. Only created on API 21+.
 */
final class MediaSessionBridge {
    private static final long ACTIONS = PlaybackState.ACTION_PLAY
            | PlaybackState.ACTION_PAUSE
            | PlaybackState.ACTION_PLAY_PAUSE
            | PlaybackState.ACTION_SKIP_TO_NEXT
            | PlaybackState.ACTION_SKIP_TO_PREVIOUS
            | PlaybackState.ACTION_SEEK_TO
            | PlaybackState.ACTION_STOP;

    private final MediaSession session;
    private String metadataFor;
    private int metadataDuration = -1;
    private boolean artShown;

    @SuppressWarnings("deprecation")
    MediaSessionBridge(final PlaybackService service) {
        session = new MediaSession(service, "iView");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                service.resume();
            }

            @Override
            public void onPause() {
                service.pause();
            }

            @Override
            public void onSkipToNext() {
                service.next();
            }

            @Override
            public void onSkipToPrevious() {
                service.prev();
            }

            @Override
            public void onSeekTo(long pos) {
                service.seekTo((int) pos);
            }

            @Override
            public void onStop() {
                service.stopPlayback();
            }
        });
    }

    /** The MediaSession.Token (typed Object so old Android versions never load that class). */
    Object getToken() {
        return session.getSessionToken();
    }

    /**
     * @param state one of the PlaybackService.STATE_* values
     * @param art cover or null
     */
    void update(Track track, int state, boolean playing, int positionMs, int durationMs, Bitmap art) {
        if (track == null || state == PlaybackService.STATE_IDLE) {
            session.setActive(false);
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
            MediaMetadata.Builder meta = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, track.author)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs);
            if (art != null) {
                meta.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art.copy(Bitmap.Config.ARGB_8888, false));
                artShown = true;
            }
            session.setMetadata(meta.build());
        }
        int playbackState;
        if (playing) {
            playbackState = PlaybackState.STATE_PLAYING;
        } else if (state == PlaybackService.STATE_LOADING || state == PlaybackService.STATE_BUFFERING) {
            playbackState = PlaybackState.STATE_BUFFERING;
        } else if (state == PlaybackService.STATE_LOOKUP_FAILED || state == PlaybackService.STATE_PLAY_FAILED) {
            playbackState = PlaybackState.STATE_ERROR;
        } else {
            playbackState = PlaybackState.STATE_PAUSED;
        }
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(ACTIONS)
                .setState(playbackState, positionMs, playing ? 1f : 0f)
                .build());
        session.setActive(true);
    }

    void release() {
        session.release();
    }
}
