package br.pdfleitor.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.OverScroller;

import br.pdfleitor.core.rich.Sheets;

/** Grade de planilha com cabeçalhos fixos, rolagem 2D e zoom por pinça. */
public class SheetView extends View {

    private SheetPainter painter;
    private float zoom = 1f, sx, sy;
    private final float pt; // pixels por ponto no zoom 1
    private final float headW, headH;
    private float topInset, bottomInset;
    private final OverScroller scroller;
    private final GestureDetector gestures;
    private final ScaleGestureDetector scaler;
    private final Paint headBg = new Paint(), headLine = new Paint(), headText = new Paint(Paint.ANTI_ALIAS_FLAG), page = new Paint();

    public SheetView(Context c) {
        super(c);
        pt = c.getResources().getDisplayMetrics().density * 1.15f;
        headW = Ui.dp(c, 40);
        headH = Ui.dp(c, 24);
        scroller = new OverScroller(c);
        headBg.setColor(Ui.dark ? 0xFF1C1C1A : 0xFFF1EFEA);
        headLine.setColor(Ui.dark ? 0xFF33322F : 0xFFD8D4CB);
        headText.setColor(Ui.INK2);
        headText.setTypeface(Fonts.mono);
        headText.setTextAlign(Paint.Align.CENTER);
        headText.setTextSize(Ui.dp(c, 10));
        page.setColor(0xFFFFFFFF);
        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                scroller.forceFinished(true);
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (scaler.isInProgress() || e2.getPointerCount() > 1) return true;
                scrollTo2(sx + dx, sy + dy);
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (scaler.isInProgress()) return true;
                scroller.fling((int) sx, (int) sy, (int) -vx, (int) -vy, 0, (int) maxX(), 0, (int) maxY());
                postInvalidateOnAnimation();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                zoomAround(zoom < 1.4f ? 2f : 1f, e.getX() - headW, e.getY() - headH - topInset);
                return true;
            }
        });
        scaler = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                zoomAround(zoom * d.getScaleFactor(), d.getFocusX() - headW, d.getFocusY() - headH - topInset);
                return true;
            }
        });
    }

    public void setInsets(float top, float bottom) {
        topInset = top;
        bottomInset = bottom;
        invalidate();
    }

    public void setSheet(Sheets.Sheet s) {
        painter = new SheetPainter(s, 30, 8);
        sx = sy = 0;
        zoom = 1f;
        invalidate();
    }

    private float k() {
        return pt * zoom;
    }

    private float viewW() {
        return getWidth() - headW;
    }

    private float viewH() {
        return getHeight() - headH - topInset - bottomInset;
    }

    private float maxX() {
        return painter == null ? 0 : Math.max(0, painter.width() * k() - viewW());
    }

    private float maxY() {
        return painter == null ? 0 : Math.max(0, painter.height() * k() - viewH());
    }

    private void scrollTo2(float x, float y) {
        sx = Math.max(0, Math.min(maxX(), x));
        sy = Math.max(0, Math.min(maxY(), y));
        invalidate();
    }

    private void zoomAround(float nz, float fx, float fy) {
        nz = Math.max(0.35f, Math.min(4f, nz));
        float cx = (sx + fx) / k(), cy = (sy + fy) / k();
        zoom = nz;
        scrollTo2(cx * k() - fx, cy * k() - fy);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scaler.onTouchEvent(e);
        gestures.onTouchEvent(e);
        return true;
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo2(scroller.getCurrX(), scroller.getCurrY());
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(Ui.VIEWER_BG);
        if (painter == null) return;
        float k = k();
        float top = topInset + headH;
        int c0 = SheetPainter.index(painter.colX, sx / k), c1 = SheetPainter.index(painter.colX, (sx + viewW()) / k);
        int r0 = SheetPainter.index(painter.rowY, sy / k), r1 = SheetPainter.index(painter.rowY, (sy + viewH()) / k);
        // células
        c.save();
        c.clipRect(headW, top, getWidth(), getHeight() - bottomInset);
        c.drawRect(headW, top, getWidth(), getHeight(), page);
        c.translate(headW - sx, top - sy);
        c.scale(k, k);
        painter.draw(c, r0, r1, c0, c1, painter.s.gridlines);
        c.restore();
        // cabeçalho de colunas
        c.drawRect(0, topInset, getWidth(), top, headBg);
        c.save();
        c.clipRect(headW, topInset, getWidth(), top);
        float ty = topInset + headH / 2 - (headText.descent() + headText.ascent()) / 2;
        for (int col = c0; col <= c1 && col < painter.cols; col++) {
            float x0 = headW - sx + painter.colX[col] * k, x1 = headW - sx + painter.colX[col + 1] * k;
            if (x1 - x0 < 1) continue;
            c.drawLine(x1, topInset, x1, top, headLine);
            if (x1 - x0 > Ui.dp(getContext(), 12)) c.drawText(Sheets.colName(col), (x0 + x1) / 2, ty, headText);
        }
        c.restore();
        // cabeçalho de linhas
        c.drawRect(0, top, headW, getHeight() - bottomInset, headBg);
        c.save();
        c.clipRect(0, top, headW, getHeight() - bottomInset);
        for (int r = r0; r <= r1 && r < painter.rows; r++) {
            float y0 = top - sy + painter.rowY[r] * k, y1 = top - sy + painter.rowY[r + 1] * k;
            if (y1 - y0 < 1) continue;
            c.drawLine(0, y1, headW, y1, headLine);
            if (y1 - y0 > headText.getTextSize() * 0.9f)
                c.drawText(String.valueOf(r + 1), headW / 2, (y0 + y1) / 2 - (headText.descent() + headText.ascent()) / 2, headText);
        }
        c.restore();
        c.drawLine(headW, topInset, headW, getHeight() - bottomInset, headLine);
        c.drawLine(0, top, getWidth(), top, headLine);
        c.drawRect(0, topInset, headW, top, headBg);
    }
}
