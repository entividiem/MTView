package com.ntvdm.iview;

import android.content.Context;

/** Favourites are an ordinary playlist with a fixed name, so they show up with the other playlists. */
final class Favourites {
    private Favourites() {
    }

    private static PlaylistStore.Playlist list(Context context, boolean create) {
        PlaylistStore.init(context);
        String name = context.getString(R.string.favourites_name);
        PlaylistStore.Playlist p = PlaylistStore.find(name);
        if (p == null && create) {
            p = PlaylistStore.create(name);
        }
        return p;
    }

    static int merge(Context context, java.util.List<Track> tracks) {
        return PlaylistStore.mergeNew(list(context, true), tracks);
    }

    private static int indexOf(PlaylistStore.Playlist p, String videoId) {
        for (int i = 0; i < p.tracks.size(); i++) {
            if (p.tracks.get(i).videoId.equals(videoId)) {
                return i;
            }
        }
        return -1;
    }

    static boolean is(Context context, Track t) {
        PlaylistStore.Playlist p = list(context, false);
        return p != null && t != null && indexOf(p, t.videoId) >= 0;
    }

    /** Adds or removes the song. Returns true if it is a favourite now. */
    static boolean toggle(Context context, Track t) {
        PlaylistStore.Playlist p = list(context, true);
        if (p == null || t == null) {
            return false;
        }
        int i = indexOf(p, t.videoId);
        if (i >= 0) {
            PlaylistStore.remove(p, i);
            return false;
        }
        PlaylistStore.add(p, t);
        return true;
    }
}
