package dk.spotseek;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The desktop window's colours, fonts and drawn pieces. */
final class Looks {
    static final int PAPER = 0xFFF3F2EE, INK = 0xFF0B0B0B, MUTED = 0xFF8D8D8A, RED = 0xFFE8321E,
            BLUE = 0xFF4A62D8, WHITE = 0xFFFFFFFF, FAINT = 0x400B0B0B, LINE = 0x0E0B0B0B;

    final Context context;
    final Typeface display, mono, bold;
    private final float density;

    Looks(Context c) {
        context = c;
        density = c.getResources().getDisplayMetrics().density;
        display = Typeface.createFromAsset(c.getAssets(), "Anton-Regular.ttf");
        mono = Typeface.createFromAsset(c.getAssets(), "IBMPlexMono-Medium.ttf");
        bold = Typeface.createFromAsset(c.getAssets(), "IBMPlexMono-SemiBold.ttf");
    }

    int dp(float v) {
        return Math.round(v * density);
    }

    TextView text(String s, float size, int color, Typeface face) {
        TextView t = new TextView(context);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setTypeface(face);
        return t;
    }

    GradientDrawable box(int fill, int border, float width, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (width > 0) d.setStroke(dp(width), border);
        d.setCornerRadius(dp(radius));
        return d;
    }

    /** A square-cornered button: filled black, or white with a black border. */
    TextView button(String label, boolean dark, View.OnClickListener press) {
        TextView b = text(label, 14, dark ? PAPER : INK, bold);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(18), dp(14), dp(18), dp(14));
        b.setBackground(box(dark ? INK : PAPER, INK, 2, 0));
        b.setOnClickListener(press);
        return b;
    }

    static LinearLayout.LayoutParams wide(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = top;
        return p;
    }

    /** Paper with the faint grid. */
    View grid() {
        final Paint line = new Paint();
        line.setColor(LINE);
        line.setStrokeWidth(Math.max(1, dp(1)));
        return new View(context) {
            @Override
            protected void onDraw(Canvas c) {
                c.drawColor(PAPER);
                int step = dp(44);
                for (int x = step; x < getWidth(); x += step) c.drawLine(x, 0, x, getHeight(), line);
                for (int y = step; y < getHeight(); y += step) c.drawLine(0, y, getWidth(), y, line);
            }
        };
    }

    /** The big words, as wide as the screen, with the red and blue shadows; they jitter while busy. */
    final class Headline extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private String[] lines = {""};
        private boolean busy;

        Headline() {
            super(context);
            paint.setTypeface(display);
        }

        void say(String words, boolean moving) {
            lines = words.split("\n");
            busy = moving;
            requestLayout();
            invalidate();
        }

        private float size(int width) {
            paint.setTextSize(100);
            float widest = 1;
            for (String l : lines) widest = Math.max(widest, paint.measureText(l));
            return Math.min(dp(132), 100 * (width - dp(8)) / widest);
        }

        @Override
        protected void onMeasure(int w, int h) {
            int width = MeasureSpec.getSize(w);
            setMeasuredDimension(width, Math.round(size(width) * 1.12f * lines.length + dp(8)));
        }

        @Override
        protected void onDraw(Canvas c) {
            float s = size(getWidth());
            paint.setTextSize(s);
            float shake = busy && System.currentTimeMillis() % 900 < 180 ? dp(5) : dp(2);
            float y = s;
            for (String l : lines) {
                float x = (getWidth() - paint.measureText(l)) / 2;
                paint.setColor(RED);
                c.drawText(l, x - shake, y, paint);
                paint.setColor(BLUE);
                c.drawText(l, x + shake, y, paint);
                paint.setColor(INK);
                c.drawText(l, x, y, paint);
                y += s * 1.12f;
            }
            if (busy) postInvalidateDelayed(90);
        }
    }

    /** The rounded progress bar with the black border. */
    final class Bar extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float share;

        Bar() {
            super(context);
        }

        void set(float v) {
            share = Math.max(0, Math.min(1, v));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float edge = dp(2), r = getHeight() / 2f;
            RectF all = new RectF(edge, edge, getWidth() - edge, getHeight() - edge);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(WHITE);
            c.drawRoundRect(all, r, r, paint);
            if (share > 0) {
                c.save();
                c.clipRect(0, 0, all.left + all.width() * share, getHeight());
                paint.setColor(RED);
                c.drawRoundRect(all, r, r, paint);
                c.restore();
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(3));
            paint.setColor(INK);
            c.drawRoundRect(all, r, r, paint);
        }
    }
}
