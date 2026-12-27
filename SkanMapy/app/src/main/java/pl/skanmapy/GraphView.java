package pl.skanmapy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Maly wykres: ile punktow przybywa na sekunde. */
final class GraphView extends View {
    private final int[] v = new int[60];
    private int n;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    GraphView(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(2 * d);
        line.setColor(0xFFF2E9B8);
        text.setColor(0xFF9FB0B8);
        text.setTextSize(11 * d);
        setBackgroundColor(0x99101A1F);
    }

    void push(int value) {
        System.arraycopy(v, 1, v, 0, v.length - 1);
        v[v.length - 1] = Math.max(0, value);
        n = Math.min(n + 1, v.length);
        invalidate();
    }

    void reset() {
        n = 0;
        java.util.Arrays.fill(v, 0);
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        int max = 1;
        for (int x : v) max = Math.max(max, x);
        float top = text.getTextSize() * 1.6f, h = getHeight() - top - line.getStrokeWidth();
        path.reset();
        for (int i = v.length - n; i < v.length; i++) {
            float x = getWidth() * i / (float) (v.length - 1), y = top + h * (1 - v[i] / (float) max);
            if (i == v.length - n) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        c.drawPath(path, line);
        c.drawText("punkty/s  maks. " + max, text.getTextSize() * 0.5f, text.getTextSize() * 1.2f, text);
    }
}
