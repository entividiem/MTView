package com.ntvdm.iview;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Small dialogs shared by the screens: pick a playlist, ask for a name. */
final class Dialogs {
    interface NameCallback {
        void onName(String name);
    }

    private Dialogs() {
    }

    /** What to do with one song: add it to a playlist, or save / delete it for offline playback. */
    static void trackActions(final Activity activity, final Track track, final Runnable changed) {
        trackActions(activity, track, changed, null);
    }

    /** Same, with a "Remove song" entry that runs onRemove (null: no such entry). */
    static void trackActions(final Activity activity, final Track track, final Runnable changed,
                             final Runnable onRemove) {
        DownloadStore.init(activity);
        final boolean saved = DownloadStore.has(track.videoId);
        final boolean favourite = Favourites.is(activity, track);
        final ArrayList<String> labels = new ArrayList<String>();
        final ArrayList<Integer> codes = new ArrayList<Integer>();
        labels.add(activity.getString(R.string.play_next));
        codes.add(0);
        labels.add(activity.getString(R.string.add_to_queue));
        codes.add(1);
        labels.add(activity.getString(R.string.add_to_playlist));
        codes.add(2);
        labels.add(activity.getString(favourite ? R.string.remove_favourite : R.string.add_favourite));
        codes.add(3);
        labels.add(activity.getString(saved ? R.string.remove_download : R.string.download));
        codes.add(4);
        if (onRemove != null) {
            labels.add(activity.getString(R.string.remove_song));
            codes.add(5);
        }
        new AlertDialog.Builder(activity)
                .setTitle(track.title)
                .setItems(labels.toArray(new String[labels.size()]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        switch (codes.get(which)) {
                            case 0:
                                PlaybackService.enqueue(activity, track, true);
                                Toast.makeText(activity, R.string.queued_next, Toast.LENGTH_SHORT).show();
                                break;
                            case 1:
                                PlaybackService.enqueue(activity, track, false);
                                Toast.makeText(activity, R.string.queued_end, Toast.LENGTH_SHORT).show();
                                break;
                            case 2:
                                addToPlaylist(activity, track);
                                break;
                            case 3:
                                boolean now = Favourites.toggle(activity, track);
                                Toast.makeText(activity, now ? R.string.favourite_added
                                        : R.string.favourite_removed, Toast.LENGTH_SHORT).show();
                                if (changed != null) {
                                    changed.run();
                                }
                                break;
                            case 4:
                                if (saved) {
                                    DownloadStore.remove(track.videoId);
                                    Toast.makeText(activity, R.string.download_removed, Toast.LENGTH_SHORT).show();
                                    if (changed != null) {
                                        changed.run();
                                    }
                                } else {
                                    ArrayList<Track> one = new ArrayList<Track>();
                                    one.add(track);
                                    download(activity, one);
                                }
                                break;
                            default:
                                onRemove.run();
                                Toast.makeText(activity, R.string.song_removed, Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .show();
    }

    /** Queues the songs and tells the user how many are on their way (asks for storage access first if needed). */
    static void download(Activity activity, List<Track> tracks) {
        if (StoragePermissionActivity.needed(activity)) {
            StoragePermissionActivity.start(activity, new ArrayList<Track>(tracks));
            return;
        }
        reportQueued(activity, DownloadService.enqueue(activity, tracks));
    }

    static void reportQueued(Context context, int n) {
        if (n == 0) {
            Toast.makeText(context, R.string.download_already, Toast.LENGTH_SHORT).show();
        } else {
            String songs = context.getResources().getQuantityString(R.plurals.song_count, n, n);
            Toast.makeText(context, context.getString(R.string.download_started, songs),
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** "Add to playlist": existing playlists plus a "New playlist..." entry. */
    static void addToPlaylist(final Activity activity, final Track track) {
        PlaylistStore.init(activity);
        final List<PlaylistStore.Playlist> lists = PlaylistStore.all();
        String[] items = new String[lists.size() + 1];
        items[0] = activity.getString(R.string.new_playlist_item);
        for (int i = 0; i < lists.size(); i++) {
            PlaylistStore.Playlist p = lists.get(i);
            items[i + 1] = p.name + " (" + p.tracks.size() + ")";
        }
        new AlertDialog.Builder(activity)
                .setTitle(R.string.add_to_playlist)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            promptName(activity, R.string.new_playlist, "", new NameCallback() {
                                @Override
                                public void onName(String name) {
                                    PlaylistStore.Playlist p = PlaylistStore.create(name);
                                    if (p != null) {
                                        addAndTell(activity, p, track);
                                    }
                                }
                            });
                        } else {
                            addAndTell(activity, lists.get(which - 1), track);
                        }
                    }
                })
                .show();
    }

    private static void addAndTell(Activity activity, PlaylistStore.Playlist p, Track track) {
        boolean added = PlaylistStore.add(p, track);
        Toast.makeText(activity,
                activity.getString(added ? R.string.added_to : R.string.already_in, p.name),
                Toast.LENGTH_SHORT).show();
    }

    static void promptName(Activity activity, int titleRes, String initial,
                           final NameCallback callback) {
        promptText(activity, titleRes, R.string.playlist_name_hint, initial, callback);
    }

    /** Text input dialog; the callback gets the trimmed text and is not called for blank input. */
    static void promptText(Activity activity, int titleRes, int hintRes, String initial,
                           final NameCallback callback) {
        final EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setHint(hintRes);
        input.setText(initial);
        input.setSelection(input.getText().length());
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(titleRes)
                .setView(input)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String name = input.getText().toString().trim();
                        if (name.length() > 0) {
                            callback.onName(name);
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dialog.show();
    }
}
