package br.pdfleitor.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * Ajuste dos cantos da folha: a foto com o contorno detectado, quatro alças
 * nos cantos e quatro nos lados, e uma lupa enquanto se arrasta.
 */
final class CropView extends View {

    private Bitmap bmp;
    /** Cantos em pixels da imagem: TL, TR, BR, BL. */
    private float[] quad;
    private final RectF dst = new RectF();
    private float scale = 1;
    private int active = -1; // 0..3 cantos, 4..7 lados (topo, direita, base, esquerda)
    private float lastX, lastY, touchX, touchY;
    private final Paint img = new Paint(Paint.FILTER_BITMAP_FLAG), dim = new Paint(), line = new Paint(Paint.ANTI_ALIAS_FLAG),
            handle = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG), loupeRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float d;
    private int topInset, bottomInset;

    CropView(Context c) {
        super(c);
        d = getResources().getDisplayMetrics().density;
        dim.setColor(0x99000000);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(2.2f * d);
        line.setColor(Ui.ACCENT);
        line.setStrokeJoin(Paint.Join.ROUND);
        handle.setColor(0xFFFFFFFF);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(3f * d);
        ring.setColor(Ui.ACCENT);
        loupeRing.setStyle(Paint.Style.STROKE);
        loupeRing.setStrokeWidth(3f * d);
        loupeRing.setColor(0xFFFFFFFF);
    }

    void setInsets(int top, int bottom) {
        topInset = top;
        bottomInset = bottom;
        layoutImage();
        invalidate();
    }

    void setImage(Bitmap b, float[] q) {
        bmp = b;
        quad = q.clone();
        layoutImage();
        invalidate();
    }

    void setQuad(float[] q) {
        quad = q.clone();
        invalidate();
    }

    float[] getQuad() {
        return quad.clone();
    }

    private void layoutImage() {
        if (bmp == null || getWidth() == 0) return;
        float pad = 26 * d;
        float aw = getWidth() - 2 * pad, ah = getHeight() - topInset - bottomInset - 2 * pad;
        scale = Math.min(aw / bmp.getWidth(), ah / bmp.getHeight());
        float w = bmp.getWidth() * scale, h = bmp.getHeight() * scale;
        float l = (getWidth() - w) / 2, t = topInset + pad + (ah - h) / 2;
        dst.set(l, t, l + w, t + h);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        layoutImage();
    }

    private float sx(float x) {
        return dst.left + x * scale;
    }

    private float sy(float y) {
        return dst.top + y * scale;
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(0xFF101010);
        if (bmp == null || quad == null) return;
        c.drawBitmap(bmp, null, dst, img);
        // escurece fora do documento
        Path q = new Path();
        q.moveTo(sx(quad[0]), sy(quad[1]));
        for (int i = 1; i < 4; i++) q.lineTo(sx(quad[i * 2]), sy(quad[i * 2 + 1]));
        q.close();
        Path outside = new Path();
        outside.addRect(dst, Path.Direction.CW);
        outside.addPath(q);
        outside.setFillType(Path.FillType.EVEN_ODD);
        c.drawPath(outside, dim);
        c.drawPath(q, line);
        // alças dos lados
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            float mx = (sx(quad[i * 2]) + sx(quad[j * 2])) / 2, my = (sy(quad[i * 2 + 1]) + sy(quad[j * 2 + 1])) / 2;
            c.drawCircle(mx, my, 6.5f * d, handle);
            c.drawCircle(mx, my, 6.5f * d, ring);
        }
        // alças dos cantos
        for (int i = 0; i < 4; i++) {
            float x = sx(quad[i * 2]), y = sy(quad[i * 2 + 1]);
            float r = (active == i ? 15f : 11.5f) * d;
            c.drawCircle(x, y, r, handle);
            c.drawCircle(x, y, r, ring);
        }
        if (active >= 0 && active < 4) drawLoupe(c, quad[active * 2], quad[active * 2 + 1]);
    }

    /** Lupa: mostra o canto ampliado, no lado oposto ao dedo. */
    private void drawLoupe(Canvas c, float ix, float iy) {
        float r = 56 * d;
        float cx = touchX < getWidth() / 2f ? getWidth() - r - 18 * d : r + 18 * d;
        float cy = topInset + r + 18 * d;
        float zoom = Math.max(scale * 2.6f, 1.2f);
        c.save();
        Path clip = new Path();
        clip.addCircle(cx, cy, r, Path.Direction.CW);
        c.clipPath(clip);
        c.drawColor(0xFF000000);
        Matrix m = new Matrix();
        m.postTranslate(-ix, -iy);
        m.postScale(zoom, zoom);
        m.postTranslate(cx, cy);
        c.drawBitmap(bmp, m, img);
        // contorno do documento dentro da lupa
        Path q = new Path();
        q.moveTo(quad[0], quad[1]);
        for (int i = 1; i < 4; i++) q.lineTo(quad[i * 2], quad[i * 2 + 1]);
        q.close();
        q.transform(m);
        c.drawPath(q, line);
        c.restore();
        c.drawCircle(cx, cy, r, loupeRing);
        c.drawCircle(cx, cy, 3 * d, ring);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (bmp == null || quad == null) return false;
        float x = e.getX(), y = e.getY();
        touchX = x;
        touchY = y;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                active = -1;
                float best = 34 * d;
                for (int i = 0; i < 4; i++) {
                    float dd = (float) Math.hypot(x - sx(quad[i * 2]), y - sy(quad[i * 2 + 1]));
                    if (dd < best) {
                        best = dd;
                        active = i;
                    }
                }
                if (active < 0) {
                    best = 30 * d;
                    for (int i = 0; i < 4; i++) {
                        int j = (i + 1) % 4;
                        float mx = (sx(quad[i * 2]) + sx(quad[j * 2])) / 2, my = (sy(quad[i * 2 + 1]) + sy(quad[j * 2 + 1])) / 2;
                        float dd = (float) Math.hypot(x - mx, y - my);
                        if (dd < best) {
                            best = dd;
                            active = 4 + i;
                        }
                    }
                }
                lastX = x;
                lastY = y;
                if (active >= 0 && getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                invalidate();
                return active >= 0;
            }
            case MotionEvent.ACTION_MOVE: {
                if (active < 0) return false;
                float dx = (x - lastX) / scale, dy = (y - lastY) / scale;
                lastX = x;
                lastY = y;
                float[] old = quad.clone();
                if (active < 4) move(active, dx, dy);
                else {
                    move(active - 4, dx, dy);
                    move((active - 3) % 4, dx, dy);
                }
                if (!convex(quad)) quad = old;
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                active = -1;
                invalidate();
                return true;
            default:
                return false;
        }
    }

    private void move(int i, float dx, float dy) {
        quad[i * 2] = Math.max(0, Math.min(bmp.getWidth(), quad[i * 2] + dx));
        quad[i * 2 + 1] = Math.max(0, Math.min(bmp.getHeight(), quad[i * 2 + 1] + dy));
    }

    /** Mantém o quadrilátero convexo e com lados mínimos. */
    private static boolean convex(float[] q) {
        float sign = 0;
        for (int i = 0; i < 4; i++) {
            int a = i, b = (i + 1) % 4, c = (i + 2) % 4;
            float cr = (q[b * 2] - q[a * 2]) * (q[c * 2 + 1] - q[b * 2 + 1]) - (q[b * 2 + 1] - q[a * 2 + 1]) * (q[c * 2] - q[b * 2]);
            if (Math.abs(cr) < 400) return false;
            if (sign == 0) sign = Math.signum(cr);
            else if (Math.signum(cr) != sign) return false;
        }
        return true;
    }
}
