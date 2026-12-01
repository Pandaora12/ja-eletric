package br.pdfleitor.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.OverScroller;

import br.pdfleitor.core.cad.CadScene;

/** Visualizador de plantas com arrastar, pinça para zoom, toque duplo e inércia. */
final class CadView extends View {

    interface Listener {
        void onTap();
    }

    private CadScene scene;
    private CadPainter painter;
    private float s = 1, tx, ty, fitS = 1;
    private boolean dark = true, fitted;
    private final OverScroller scroller;
    private final GestureDetector gestures;
    private final ScaleGestureDetector scaler;
    private Listener listener;
    private int topInset, bottomInset;
    private final RectF visible = new RectF();
    // cache para plantas pesadas: durante o gesto desenha o último quadro transformado
    private boolean heavy;
    private Bitmap cache;
    private float cs, ctx, cty;
    private boolean moving;
    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Runnable settle = new Runnable() {
        @Override
        public void run() {
            moving = false;
            invalidate();
        }
    };

    CadView(Context c) {
        super(c);
        scroller = new OverScroller(c);
        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                scroller.forceFinished(true);
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                tx -= dx;
                ty -= dy;
                touched();
                return true;
            }

            @Override
            public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                lastFx = 0;
                lastFy = 0;
                scroller.fling(0, 0, (int) vx, (int) vy, -100000, 100000, -100000, 100000);
                postInvalidateOnAnimation();
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (listener != null) listener.onTap();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (s > fitS * 6) animateTo(fitParams());
                else zoomAnimated(e.getX(), e.getY(), 2.6f);
                return true;
            }
        });
        scaler = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                zoom(d.getFocusX(), d.getFocusY(), d.getScaleFactor());
                return true;
            }
        });
        if (android.os.Build.VERSION.SDK_INT >= 19) scaler.setQuickScaleEnabled(true);
    }

    private int lastFx, lastFy;

    void setScene(CadScene sc, Typeface tf) {
        scene = sc;
        painter = new CadPainter(sc, tf);
        int segs = 0;
        for (CadScene.Batch b : sc.batches) segs += b.n / 4;
        heavy = segs > 250000 || sc.texts.size() > 20000;
        fitted = false;
        requestLayout();
        invalidate();
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setInsets(int top, int bottom) {
        topInset = top;
        bottomInset = bottom;
    }

    void setDark(boolean d) {
        dark = d;
        dropCache();
        invalidate();
    }

    boolean isDark() {
        return dark;
    }

    void refresh() {
        dropCache();
        invalidate();
    }

    private void dropCache() {
        if (cache != null) {
            cache.recycle();
            cache = null;
        }
    }

    private float[] fitParams() {
        int h = getHeight() - topInset - bottomInset;
        float[] f = CadPainter.fit(scene, getWidth(), Math.max(1, h), Math.min(getWidth(), h) * 0.04f);
        f[2] += topInset;
        return f;
    }

    void fit() {
        if (scene == null || getWidth() == 0) return;
        animateTo(fitParams());
    }

    private void animateTo(final float[] t) {
        final float s0 = s, x0 = tx, y0 = ty;
        // interpola no espaço logarítmico da escala, mantendo o ponto central coerente
        ValueAnimator a = ValueAnimator.ofFloat(0, 1);
        a.setDuration(420);
        a.setInterpolator(Ui.EASE);
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator v) {
                float f = (Float) v.getAnimatedValue();
                s = (float) (s0 * Math.pow(t[0] / s0, f));
                tx = x0 + (t[1] - x0) * f;
                ty = y0 + (t[2] - y0) * f;
                touched();
            }
        });
        a.start();
    }

    private void zoomAnimated(final float fx, final float fy, final float factor) {
        ValueAnimator a = ValueAnimator.ofFloat(0, 1);
        a.setDuration(320);
        a.setInterpolator(Ui.EASE);
        final float[] prev = {1f};
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator v) {
                float f = (float) Math.pow(factor, (Float) v.getAnimatedValue());
                zoom(fx, fy, f / prev[0]);
                prev[0] = f;
            }
        });
        a.start();
    }

    private void zoom(float fx, float fy, float k) {
        float ns = Math.max(fitS / 50f, Math.min(fitS * 50000f, s * k));
        k = ns / s;
        s = ns;
        tx = fx - (fx - tx) * k;
        ty = fy - (fy - ty) * k;
        touched();
    }

    private void touched() {
        moving = true;
        removeCallbacks(settle);
        postDelayed(settle, 140);
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scaler.onTouchEvent(e);
        if (!scaler.isInProgress()) gestures.onTouchEvent(e);
        return true;
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            int x = scroller.getCurrX(), y = scroller.getCurrY();
            tx += x - lastFx;
            ty += y - lastFy;
            lastFx = x;
            lastFy = y;
            touched();
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        dropCache();
        fitted = false;
    }

    @Override
    protected void onDraw(Canvas c) {
        if (scene == null) {
            c.drawColor(dark ? CadPainter.DARK_BG : CadPainter.LIGHT_BG);
            return;
        }
        if (!fitted && getWidth() > 0) {
            float[] f = fitParams();
            s = fitS = f[0];
            tx = f[1];
            ty = f[2];
            fitted = true;
        }
        float lw = getResources().getDisplayMetrics().density * 0.9f;
        visible.set(0, 0, getWidth(), getHeight());
        if (heavy && moving && cache != null) {
            // quadro anterior reposicionado enquanto o dedo se move
            c.drawColor(dark ? CadPainter.DARK_BG : CadPainter.LIGHT_BG);
            Matrix mm = new Matrix();
            float k = s / cs;
            mm.setScale(k, k);
            mm.postTranslate(tx - ctx * k, ty - cty * k);
            c.drawBitmap(cache, mm, bmpPaint);
            return;
        }
        if (heavy) {
            if (cache == null || cache.getWidth() != getWidth() || cache.getHeight() != getHeight()) {
                dropCache();
                cache = Bitmap.createBitmap(getWidth(), getHeight(), Bitmap.Config.ARGB_8888);
            }
            painter.draw(new Canvas(cache), s, tx, ty, dark, lw, visible);
            cs = s;
            ctx = tx;
            cty = ty;
            c.drawBitmap(cache, 0, 0, null);
        } else {
            painter.draw(c, s, tx, ty, dark, lw, visible);
        }
    }

    void release() {
        dropCache();
    }
}
