package com.ntvdm.iview;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.widget.ListView;

/** A ListView whose right edge (the "≡" handle) drags rows instead of scrolling. */
public class DragListView extends ListView {
    interface Listener {
        void onDragStart(int row);

        void onDragMove(float y);

        void onDragEnd();
    }

    private Listener listener;
    private boolean dragging;

    public DragListView(Context context) {
        super(context);
    }

    public DragListView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public DragListView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
    }

    void setDragListener(Listener l) {
        listener = l;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (listener == null) {
            return super.dispatchTouchEvent(e);
        }
        int action = e.getAction() & MotionEvent.ACTION_MASK;
        if (action == MotionEvent.ACTION_DOWN) {
            float handleWidth = 56 * getResources().getDisplayMetrics().density;
            if (e.getX() > getWidth() - handleWidth) {
                int p = pointToPosition((int) e.getX(), (int) e.getY());
                int row = p - getHeaderViewsCount();
                if (p != INVALID_POSITION && row >= 0 && row < getAdapter().getCount() - 0) {
                    dragging = true;
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    listener.onDragStart(row);
                    return true;
                }
            }
        } else if (dragging) {
            if (action == MotionEvent.ACTION_MOVE) {
                listener.onDragMove(e.getY());
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                listener.onDragEnd();
            }
            return true;
        }
        return super.dispatchTouchEvent(e);
    }
}
