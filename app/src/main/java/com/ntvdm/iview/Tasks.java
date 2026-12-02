package com.ntvdm.iview;

import android.os.AsyncTask;
import android.os.Build;

/** Starts AsyncTasks so that a slow network request never blocks the others. */
final class Tasks {
    private Tasks() {
    }

    @SuppressWarnings("unchecked")
    static <P> void run(AsyncTask<P, ?, ?> task, P... params) {
        if (Build.VERSION.SDK_INT >= 11) {
            Api11.run(task, params);
        } else {
            task.execute(params);
        }
    }

    private static final class Api11 {
        static <P> void run(AsyncTask<P, ?, ?> task, P[] params) {
            task.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR, params);
        }
    }
}
