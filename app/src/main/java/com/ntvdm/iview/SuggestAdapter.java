package com.ntvdm.iview;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Filter;
import android.widget.Filterable;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Search suggestions for the search box; the network lookup runs in the filter's worker thread. */
final class SuggestAdapter extends BaseAdapter implements Filterable {
    private static final long TYPING_PAUSE_MS = 250;

    private final Context context;
    private List<String> items = new ArrayList<String>();
    private volatile int latest;   // newest request; older ones give up before touching the network

    SuggestAdapter(Context context) {
        this.context = context;
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public String getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        TextView v = (TextView) convertView;
        if (v == null) {
            v = new TextView(context);
            v.setSingleLine(true);
            v.setTextSize(16);
            v.setPadding(12, 14, 12, 14);
        }
        v.setText(items.get(position));
        return v;
    }

    @Override
    public Filter getFilter() {
        return new Filter() {
            @Override
            protected FilterResults performFiltering(CharSequence constraint) {
                FilterResults results = new FilterResults();
                int mine = ++latest;
                if (constraint == null || constraint.toString().trim().length() < 2) {
                    results.values = new ArrayList<String>();
                    results.count = 0;
                    return results;
                }
                try {
                    Thread.sleep(TYPING_PAUSE_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                if (mine != latest) {
                    return null;   // typed on meanwhile: keep what is shown
                }
                List<String> found = YtApi.suggestions(constraint.toString().trim());
                results.values = found;
                results.count = found.size();
                return results;
            }

            @Override
            @SuppressWarnings("unchecked")
            protected void publishResults(CharSequence constraint, FilterResults results) {
                if (results == null || results.values == null) {
                    return;
                }
                items = (List<String>) results.values;
                if (items.isEmpty()) {
                    notifyDataSetInvalidated();
                } else {
                    notifyDataSetChanged();
                }
            }

            @Override
            public CharSequence convertResultToString(Object resultValue) {
                return (String) resultValue;
            }
        };
    }
}
