package com.ntvdm.iview;

import android.app.Activity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

final class MiniPlayer implements PlaybackService.Listener {
    private final Activity activity;
    private final View bar;
    private final ImageView art;
    private final TextView title;
    private final TextView author;
    private final ImageButton playButton;
    private String shownVideoId;

    MiniPlayer(Activity activity) {
        this.activity = activity;
        bar = activity.findViewById(R.id.mini_player);
        art = (ImageView) bar.findViewById(R.id.mini_art);
        title = (TextView) bar.findViewById(R.id.mini_title);
        author = (TextView) bar.findViewById(R.id.mini_author);
        playButton = (ImageButton) bar.findViewById(R.id.mini_play);

        bar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlayerActivity.show(MiniPlayer.this.activity);
            }
        });
        playButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackService s = PlaybackService.get();
                if (s != null) {
                    s.toggle();
                }
            }
        });
        bar.findViewById(R.id.mini_close).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackService s = PlaybackService.get();
                if (s != null) {
                    s.stopPlayback();
                }
            }
        });
    }

    /** Call from the activity's onStart. */
    void start() {
        PlaybackService.addListener(this);
        refresh();
    }

    /** Call from the activity's onStop. */
    void stop() {
        PlaybackService.removeListener(this);
    }

    @Override
    public void onPlaybackChanged() {
        refresh();
    }

    private void refresh() {
        PlaybackService s = PlaybackService.get();
        Track t = s == null ? null : s.getTrack();
        if (t == null) {
            bar.setVisibility(View.GONE);
            shownVideoId = null;
            return;
        }
        bar.setVisibility(View.VISIBLE);
        if (!t.videoId.equals(shownVideoId)) {
            shownVideoId = t.videoId;
            title.setText(t.title);
            author.setText(t.author);
            ImageLoader.load(t.thumbSmall, art);
        }
        playButton.setImageResource(s.isPlaying()
                ? android.R.drawable.ic_media_pause
                : android.R.drawable.ic_media_play);
    }
}
