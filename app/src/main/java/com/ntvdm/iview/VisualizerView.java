package com.ntvdm.iview;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.Paint;
import android.media.audiofx.Visualizer;
import android.view.View;

/** Spectrum bars for the song that is playing (android.media.audiofx.Visualizer, needs RECORD_AUDIO). */
public class VisualizerView extends View {
    private static final int MAX_BARS = 64;

    private final Paint paint = new Paint();
    private final Path path = new Path();
    private final float[] levels = new float[MAX_BARS];
    private final float[] target = new float[MAX_BARS];
    private final float[] peaks = new float[MAX_BARS];
    private final float[] hsv = new float[]{0f, 0.8f, 1f};
    private Visualizer visualizer;
    private int session = -1;

    // settings (reloadSettings)
    private String style = "bars";
    private String colorMode = "accent";
    private int bars = 28;
    private float decay = 0.82f;
    private int frameMs = 40;
    private int accent;
    private int plain;

    public VisualizerView(Context context) {
        super(context);
        paint.setAntiAlias(true);
        accent = Settings.color(context, R.attr.ivAccent);
        plain = Settings.isLight() ? 0xFF222222 : 0xFFFFFFFF;
        reloadSettings();
    }

    /** Reads the visualiser options again (after the settings screen or a tap on the view). */
    void reloadSettings() {
        Context c = getContext();
        style = Settings.vizStyle(c);
        colorMode = Settings.vizColor(c);
        int n = Settings.vizBars(c);
        if (n != bars) {
            bars = n;
            for (int i = 0; i < MAX_BARS; i++) {
                levels[i] = 0;
                target[i] = 0;
                peaks[i] = 0;
            }
        }
        String fall = Settings.vizFall(c);
        decay = "fast".equals(fall) ? 0.6f : "slow".equals(fall) ? 0.92f : 0.82f;
        frameMs = "saver".equals(Settings.vizFps(c)) ? 80 : 40;
        postInvalidate();
    }

    /** Listens to this MediaPlayer audio session. Returns false if the device does not allow it. */
    boolean attach(int audioSession) {
        if (audioSession == session && visualizer != null) {
            return true;
        }
        release();
        if (audioSession <= 0) {
            return false;
        }
        try {
            int[] range = Visualizer.getCaptureSizeRange();
            Visualizer v = new Visualizer(audioSession);
            v.setCaptureSize(Math.max(range[0], Math.min(range[1], 512)));
            v.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override
                public void onWaveFormDataCapture(Visualizer vis, byte[] waveform, int samplingRate) {
                    // not used
                }

                @Override
                public void onFftDataCapture(Visualizer vis, byte[] fft, int samplingRate) {
                    consume(fft);
                }
            }, Math.min(Visualizer.getMaxCaptureRate(), 25000), false, true);
            v.setEnabled(true);
            visualizer = v;
            session = audioSession;
            return true;
        } catch (RuntimeException e) {   // no permission, unsupported, or too many effects
            L.w("Visualizer not available: " + e);
            visualizer = null;
            session = -1;
            return false;
        }
    }

    void release() {
        Visualizer v = visualizer;
        visualizer = null;
        session = -1;
        if (v != null) {
            try {
                v.setEnabled(false);
                v.release();
            } catch (RuntimeException ignored) {
                // already gone
            }
        }
    }

    /** Turns the FFT (re, im pairs; low frequencies first) into bars levels from 0 to 1. */
    private void consume(byte[] fft) {
        int bins = fft.length / 2 - 1;
        if (bins < bars) {
            return;
        }
        for (int i = 0; i < bars; i++) {
            // logarithmic spacing: the low bars cover few bins, the high bars many
            int from = 1 + (int) (Math.pow((double) bins, (double) i / bars) - 1);
            int to = 1 + (int) (Math.pow((double) bins, (double) (i + 1) / bars) - 1);
            if (to <= from) {
                to = from + 1;
            }
            float peak = 0;
            for (int k = from; k < to && 2 * k + 1 < fft.length; k++) {
                float re = fft[2 * k];
                float im = fft[2 * k + 1];
                peak = Math.max(peak, (float) Math.sqrt(re * re + im * im));
            }
            target[i] = (float) Math.min(1.0, Math.log10(1 + peak) / Math.log10(182));
        }
        postInvalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        release();
        super.onDetachedFromWindow();
    }

    private int colorFor(int i, float level) {
        if ("plain".equals(colorMode)) {
            return plain;
        }
        if ("rainbow".equals(colorMode)) {
            hsv[0] = 300f * i / bars;
            return Color.HSVToColor(hsv);
        }
        if ("level".equals(colorMode)) {
            hsv[0] = 120f * (1f - Math.min(1f, level * 1.1f));   // green when quiet, red when loud
            return Color.HSVToColor(hsv);
        }
        return accent;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        boolean moving = false;
        for (int i = 0; i < bars; i++) {
            // rise fast, fall slowly
            levels[i] = target[i] > levels[i] ? target[i] : levels[i] * decay + target[i] * (1 - decay);
            if (visualizer == null) {
                target[i] = 0;
            }
            peaks[i] = levels[i] > peaks[i] ? levels[i] : Math.max(levels[i], peaks[i] - 0.012f);
            if (levels[i] > 0.01f || peaks[i] > 0.02f) {
                moving = true;
            }
        }
        if ("circle".equals(style)) {
            drawCircle(canvas, w, h);
        } else if ("line".equals(style)) {
            drawLine(canvas, w, h);
        } else if ("mirror".equals(style)) {
            drawBars(canvas, w, h, true, false);
        } else {
            drawBars(canvas, w, h, false, "peaks".equals(style));
        }
        if (moving) {
            postInvalidateDelayed(frameMs);   // lets the bars sink when the music pauses
        }
    }

    private void drawBars(Canvas canvas, float w, float h, boolean mirror, boolean caps) {
        float slot = w / bars;
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < bars; i++) {
            paint.setColor(colorFor(i, levels[i]));
            float left = i * slot + slot * 0.15f;
            float right = (i + 1) * slot - slot * 0.15f;
            if (mirror) {
                float half = Math.max(1f, levels[i] * h / 2f);
                canvas.drawRect(left, h / 2f - half, right, h / 2f + half, paint);
            } else {
                float bar = Math.max(2f, levels[i] * h);
                canvas.drawRect(left, h - bar, right, h, paint);
                if (caps) {
                    float cap = Math.max(bar + 3f, peaks[i] * h);
                    canvas.drawRect(left, h - cap - 3f, right, h - cap, paint);
                }
            }
        }
    }

    private void drawLine(Canvas canvas, float w, float h) {
        float step = w / (bars - 1);
        path.reset();
        path.moveTo(0, h);
        for (int i = 0; i < bars; i++) {
            path.lineTo(i * step, h - Math.max(2f, levels[i] * h));
        }
        path.lineTo(w, h);
        path.close();
        int base = colorFor(bars / 2, levels[bars / 2]);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor((base & 0x00FFFFFF) | 0x55000000);
        canvas.drawPath(path, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(2f, w / 160f));
        paint.setColor(base);
        path.reset();
        for (int i = 0; i < bars; i++) {
            float y = h - Math.max(2f, levels[i] * h);
            if (i == 0) {
                path.moveTo(0, y);
            } else {
                path.lineTo(i * step, y);
            }
        }
        canvas.drawPath(path, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawCircle(Canvas canvas, float w, float h) {
        float size = Math.min(w, h);
        float cx = w / 2f;
        float cy = h / 2f;
        float inner = size * 0.26f;
        float reach = size / 2f - inner - 4f;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(2f, (float) (2 * Math.PI * inner / bars) * 0.6f));
        for (int i = 0; i < bars; i++) {
            paint.setColor(colorFor(i, levels[i]));
            double angle = 2 * Math.PI * i / bars - Math.PI / 2;
            float len = Math.max(2f, levels[i] * reach);
            float cos = (float) Math.cos(angle);
            float sin = (float) Math.sin(angle);
            canvas.drawLine(cx + cos * inner, cy + sin * inner,
                    cx + cos * (inner + len), cy + sin * (inner + len), paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }
}
