package dev.goftar.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/**
 * A Google-style live waveform: the microphone level scrolls right to left as
 * rounds of rounded bars. Purely cosmetic, so it never blocks the audio path.
 */
public class WaveView extends View {

    private static final int BARS = 31;
    private static final int COLOR = 0xFF2A6FDB;

    private final float[] levels = new float[BARS];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public WaveView(Context context) {
        this(context, null);
    }

    public WaveView(Context context, AttributeSet attrs) {
        super(context, attrs);
        paint.setColor(COLOR);
    }

    /** level is 0..1. */
    public void push(float level) {
        float v = Math.max(0f, Math.min(1f, level));
        System.arraycopy(levels, 1, levels, 0, BARS - 1);
        levels[BARS - 1] = v;
        invalidate();
    }

    public void clear() {
        for (int i = 0; i < BARS; i++) {
            levels[i] = 0f;
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float slot = (float) w / BARS;
        float bar = Math.max(2f, slot * 0.45f);
        float min = Math.max(2f, h * 0.06f);
        float cy = h / 2f;
        float radius = bar / 2f;
        for (int i = 0; i < BARS; i++) {
            float height = Math.max(min, levels[i] * h * 0.95f);
            float cx = slot * i + slot / 2f;
            canvas.drawRoundRect(cx - bar / 2f, cy - height / 2f,
                    cx + bar / 2f, cy + height / 2f, radius, radius, paint);
        }
    }
}
