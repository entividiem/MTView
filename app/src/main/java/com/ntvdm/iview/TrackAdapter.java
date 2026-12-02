package com.ntvdm.iview;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public class TrackAdapter extends BaseAdapter {
    private static final int SELECTED_COLOR = 0x663399ff;

    private final LayoutInflater inflater;
    private final Context context;
    private List<Track> items = new ArrayList<Track>();

    public TrackAdapter(Context context) {
        this.context = context;
        DownloadStore.init(context);
        inflater = LayoutInflater.from(context);
    }

    /** Non-null while the user is picking songs (multi-select); one flag per row. */
    private boolean[] checked;

    /** Drag and drop in the queue view: the handle reports touches to this listener. */
    interface DragListener {
        void onDrag(int position, android.view.MotionEvent event);
    }

    private DragListener dragListener;
    private int dragging = -1;

    void setDragListener(DragListener l) {
        dragListener = l;
        notifyDataSetChanged();
    }

    void setDragging(int position) {
        if (dragging != position) {
            dragging = position;
            notifyDataSetChanged();
        }
    }

    public void setItems(List<Track> newItems) {
        items = newItems;
        if (checked != null) {
            checked = new boolean[items.size()];
        }
        notifyDataSetChanged();
    }

    private int current = -1;

    /** Row to highlight as the song that is playing (queue view); -1 for none. */
    public void setCurrent(int position) {
        if (position != current) {
            current = position;
            notifyDataSetChanged();
        }
    }

    public boolean isSelecting() {
        return checked != null;
    }

    public void setSelecting(boolean on) {
        checked = on ? new boolean[items.size()] : null;
        notifyDataSetChanged();
    }

    public void toggle(int position) {
        if (checked != null && position >= 0 && position < checked.length) {
            checked[position] = !checked[position];
            notifyDataSetChanged();
        }
    }

    /** Selects everything, or clears the selection if everything is selected already. */
    public void toggleAll() {
        if (checked == null) {
            return;
        }
        boolean all = getSelectedCount() == checked.length;
        for (int i = 0; i < checked.length; i++) {
            checked[i] = !all;
        }
        notifyDataSetChanged();
    }

    public int getSelectedCount() {
        int n = 0;
        if (checked != null) {
            for (int i = 0; i < checked.length; i++) {
                if (checked[i]) {
                    n++;
                }
            }
        }
        return n;
    }

    /** Selected rows, highest position first (so they can be removed one by one). */
    public List<Integer> getSelectedDescending() {
        ArrayList<Integer> result = new ArrayList<Integer>();
        if (checked != null) {
            for (int i = checked.length - 1; i >= 0; i--) {
                if (checked[i]) {
                    result.add(i);
                }
            }
        }
        return result;
    }

    public List<Track> getItems() {
        return items;
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public Track getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder h;
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.list_item_track, parent, false);
            h = new ViewHolder();
            h.art = (ImageView) convertView.findViewById(R.id.track_art);
            h.title = (TextView) convertView.findViewById(R.id.track_title);
            h.author = (TextView) convertView.findViewById(R.id.track_author);
            h.duration = (TextView) convertView.findViewById(R.id.track_duration);
            h.handle = (TextView) convertView.findViewById(R.id.track_handle);
            convertView.setTag(h);
        } else {
            h = (ViewHolder) convertView.getTag();
        }

        Track t = items.get(position);
        h.title.setText(t.title);
        h.author.setText(t.author);
        String duration = t.getDurationText();
        if (DownloadStore.has(t.videoId)) {
            duration = duration + (duration.length() > 0 ? "  -  " : "")
                    + context.getString(R.string.saved_offline);
        }
        h.duration.setText(duration);
        ImageLoader.load(t.thumbSmall, h.art);
        if (dragListener == null) {
            h.handle.setVisibility(View.GONE);
        } else {
            h.handle.setVisibility(View.VISIBLE);
        }
        boolean picked = checked != null && position < checked.length && checked[position];
        convertView.setBackgroundColor(picked ? SELECTED_COLOR : (position == dragging ? 0x66ffaa33 : position == current ? Settings.color(context, R.attr.ivCurrentRow) : 0));
        return convertView;
    }

    private static class ViewHolder {
        ImageView art;
        TextView title;
        TextView author;
        TextView duration;
        TextView handle;
    }
}
