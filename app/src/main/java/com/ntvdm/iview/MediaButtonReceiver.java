package com.ntvdm.iview;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.view.KeyEvent;

/**
 * Headset and Bluetooth buttons on Android 2.3 - 4.4 (from 5.0 on the MediaSession gets them).
 * The service registers this receiver while it runs; buttons are ignored when nothing plays.
 */
public class MediaButtonReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_MEDIA_BUTTON.equals(intent.getAction())) {
            return;
        }
        KeyEvent event = (KeyEvent) intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
        PlaybackService service = PlaybackService.get();
        if (event == null || service == null || service.getTrack() == null) {
            return;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() > 0) {
            return;
        }
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_HEADSETHOOK:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                service.toggle();
                break;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                service.resume();
                break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                service.pause();
                break;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                service.next();
                break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                service.prev();
                break;
            case KeyEvent.KEYCODE_MEDIA_STOP:
                service.stopPlayback();
                break;
            default:
                return;
        }
        if (isOrderedBroadcast()) {
            abortBroadcast();   // handled: do not pass it on to another player
        }
    }
}
