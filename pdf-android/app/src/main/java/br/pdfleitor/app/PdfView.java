package br.pdfleitor.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.LruCache;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.OverScroller;

import java.util.HashSet;
import java.util.Set;

/**
 * Visualizador de PDF com rolagem vertical contínua, zoom por pinça e toque
 * duplo. Usa bitmaps de baixa resolução por página e, quando há zoom, uma
 * renderização nítida apenas da área visível.
 */
public class PdfView extends View {

    public interface Listener {
        void onPageChanged(int page, int count);

        void onTap();
    }

    private PdfDoc doc;
    private Listener listener;
    private float[] top, dispH;
    private float dispW, totalH, pad, gap, topInset;
    private float zoom = 1f, sx, sy;
    private int currentPage = -1;
    private int pendingPage = -1;
    private boolean night;

    private final LruCache<Integer, Bitmap> cache;
    private final Set<Integer> pending = new HashSet<Integer>();
    private int renderWidth;
    private volatile int visFirst, visLast;

    /** Recorte nítido: cobre a tela com folga e acompanha o movimento até o próximo ficar pronto. */
    private Bitmap hq;
    private float hqX, hqY, hqZoom; // canto do recorte, em pixels do documento no zoom hqZoom
    private volatile int hqGen;
    private boolean hqPosted, hqBusy, hqTight;

    private final OverScroller scroller;
    private final GestureDetector gestures;
    private final ScaleGestureDetector scaler;
    private ValueAnimator zoomAnim;

    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint nightPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint pagePaint = new Paint();
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int bgColor = 0xFFE8EAED;

    private final Runnable hqTask = new Runnable() {
        @Override
        public void run() {
            hqPosted = false;
            requestHq();
        }
    };

    public PdfView(Context c) {
        super(c);
        int mem = (int) Math.min(Integer.MAX_VALUE, Runtime.getRuntime().maxMemory() / 4);
        cache = new LruCache<Integer, Bitmap>(mem) {
            @Override
            protected int sizeOf(Integer key, Bitmap value) {
                return value.getByteCount();
            }

            @Override
            protected void entryRemoved(boolean evicted, Integer key, Bitmap oldValue, Bitmap newValue) {
                // não reciclamos manualmente: o bitmap pode estar sendo desenhado
            }
        };
        scroller = new OverScroller(c);
        pad = Ui.dp(c, 6);
        gap = Ui.dp(c, 8);
        ColorMatrix inv = new ColorMatrix(new float[]{
                -1, 0, 0, 0, 255,
                0, -1, 0, 0, 255,
                0, 0, -1, 0, 255,
                0, 0, 0, 1, 0});
        nightPaint.setColorFilter(new ColorMatrixColorFilter(inv));
        shadowPaint.setColor(0x1A000000);
        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                scroller.forceFinished(true);
                if (zoomAnim != null) zoomAnim.cancel();
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (scaler.isInProgress() || e2.getPointerCount() > 1) return true;
                scrollToPos(sx + dx, sy + dy);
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
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (listener != null) listener.onTap();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                animateZoom(nextZoom(), e.getX(), e.getY());
                return true;
            }
        });
        scaler = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                zoomAround(zoom * d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                return true;
            }

            @Override
            public void onScaleEnd(ScaleGestureDetector d) {
                scheduleHq();
            }
        });
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setNight(boolean n) {
        night = n;
        bgColor = n ? 0xFF050505 : Ui.VIEWER_BG;
        invalidate();
    }

    public boolean isNight() {
        return night;
    }

    public void setTopInset(float px) {
        topInset = px;
        relayout();
    }

    /** Troca o documento por outra versão das mesmas páginas, sem sair do lugar. */
    public void replaceDocument(PdfDoc d) {
        doc = d;
        docGen++;
        hqBusy = false; // o documento antigo, ao fechar, não responde mais
        pending.clear();
        cache.evictAll();
        relayout();
    }

    private int docGen;

    public void setDocument(PdfDoc d, int startPage) {
        doc = d;
        hqBusy = false;
        pendingPage = startPage;
        relayout();
    }

    /** Os tamanhos reais das páginas mudaram (PDFs grandes): refaz o layout mantendo a página. */
    public void sizesChanged() {
        if (doc == null) return;
        if (pendingPage < 0) pendingPage = Math.max(0, currentPage);
        renderWidth = -1;
        relayout();
    }

    public int getCurrentPage() {
        return Math.max(0, currentPage);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        int keep = currentPage;
        if (keep >= 0 && pendingPage < 0) pendingPage = keep;
        relayout();
    }

    private void relayout() {
        if (doc == null || getWidth() == 0) return;
        int n = doc.count;
        top = new float[n];
        dispH = new float[n];
        dispW = getWidth() - 2 * pad;
        float y = topInset + gap;
        for (int i = 0; i < n; i++) {
            top[i] = y;
            dispH[i] = dispW * doc.h[i] / doc.w[i];
            y += dispH[i] + gap;
        }
        totalH = y + Ui.dp(getContext(), 64);
        int newWidth = (int) dispW;
        if (newWidth != renderWidth) {
            renderWidth = newWidth;
            cache.evictAll();
        }
        dropHq();
        if (pendingPage >= 0) {
            int p = pendingPage;
            pendingPage = -1;
            goToPage(p);
        } else {
            scrollToPos(sx, sy);
        }
        invalidate();
    }

    // ------------------------------------------------------------------ folhas grandes (plantas)

    /** Folha de planta: A2 ou maior. */
    private boolean plan(int i) {
        return doc != null && i >= 0 && i < doc.count && Math.max(doc.w[i], doc.h[i]) > 1500;
    }

    /** Zoom em que a página aparece no tamanho impresso (cerca de 3x numa A4 e 13x numa A1 em retrato). */
    private float printZoom() {
        int i = getCurrentPage();
        if (doc == null || i >= doc.count || dispW <= 0) return 3f;
        return Math.max(1f, doc.w[i] / 72f * getResources().getDisplayMetrics().density * 160f / dispW);
    }

    private float maxZoom() {
        return Math.max(6f, Math.min(60f, printZoom() * 4));
    }

    /** Toque duplo: 2,5x e volta; em plantas há um passo a mais, até dar para ler os textos. */
    private float nextZoom() {
        if (!plan(getCurrentPage())) return zoom < 1.6f ? 2.5f : 1f;
        float a = Math.max(2.5f, printZoom() * 0.45f), b = Math.max(a * 1.8f, printZoom() * 1.2f);
        return zoom < a * 0.8f ? a : zoom < b * 0.8f ? b : 1f;
    }

    /**
     * Largura do bitmap da página inteira. Plantas são desenhadas maiores e
     * reduzidas na tela: sem isso cada linha fina ocupa 1 pixel inteiro e
     * tabelas e símbolos viram borrões.
     */
    private int baseWidth(int i) {
        if (!plan(i)) return renderWidth;
        double ratio = doc.h[i] / doc.w[i];
        // cabem na memória as páginas visíveis e as vizinhas
        double px = Math.min(8e6, cache.maxSize() / 4.0 / Math.min(6, doc.count + 1));
        return Math.max(renderWidth, (int) Math.min(renderWidth * 3.0, Math.sqrt(px / ratio)));
    }

    private float maxX() {
        return Math.max(0, getWidth() * zoom - getWidth());
    }

    private float maxY() {
        return Math.max(0, totalH * zoom - getHeight());
    }

    private void scrollToPos(float x, float y) {
        sx = Math.max(0, Math.min(maxX(), x));
        sy = Math.max(0, Math.min(maxY(), y));
        updatePage();
        invalidate();
        scheduleHq();
    }

    public void goToPage(int page) {
        if (doc == null || top == null) {
            pendingPage = page;
            return;
        }
        page = Math.max(0, Math.min(doc.count - 1, page));
        scroller.forceFinished(true);
        scrollToPos(sx, (top[page] - gap) * zoom);
    }

    private void zoomAround(float nz, float fx, float fy) {
        nz = Math.max(1f, Math.min(maxZoom(), nz));
        float cx = (sx + fx) / zoom, cy = (sy + fy) / zoom;
        zoom = nz;
        scrollToPos(cx * zoom - fx, cy * zoom - fy);
    }

    private void animateZoom(final float target, final float fx, final float fy) {
        if (zoomAnim != null) zoomAnim.cancel();
        zoomAnim = ValueAnimator.ofFloat(zoom, target);
        zoomAnim.setDuration(220);
        zoomAnim.setInterpolator(new DecelerateInterpolator());
        zoomAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                zoomAround((Float) a.getAnimatedValue(), fx, fy);
            }
        });
        zoomAnim.start();
    }

    private void updatePage() {
        if (doc == null || top == null || doc.count == 0) return;
        float center = (sy + getHeight() / 2f) / zoom;
        int p = indexAt(center);
        if (p != currentPage) {
            currentPage = p;
            if (listener != null) listener.onPageChanged(p, doc.count);
        }
    }

    private int indexAt(float y) {
        int lo = 0, hi = top.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (top[mid] <= y) lo = mid;
            else hi = mid - 1;
        }
        return lo;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scaler.onTouchEvent(e);
        gestures.onTouchEvent(e);
        if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) scheduleHq();
        return true;
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollToPos(scroller.getCurrX(), scroller.getCurrY());
            postInvalidateOnAnimation();
        }
    }

    // ------------------------------------------------------------------ desenho

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(bgColor);
        if (doc == null || top == null) return;
        float vTop = sy / zoom, vBottom = (sy + getHeight()) / zoom;
        int first = indexAt(vTop);
        int last = first;
        while (last + 1 < doc.count && top[last + 1] < vBottom) last++;
        visFirst = first;
        visLast = last;
        canvas.save();
        canvas.translate(-sx, -sy);
        canvas.scale(zoom, zoom);
        pagePaint.setColor(night ? 0xFF1E1E1E : 0xFFFFFFFF);
        RectF r = new RectF();
        for (int i = first; i <= last; i++) {
            r.set(pad, top[i], pad + dispW, top[i] + dispH[i]);
            if (!night) canvas.drawRect(r.left - 0.5f, r.top + 1f, r.right + 0.5f, r.bottom + 2f, shadowPaint);
            Bitmap b = cache.get(i);
            if (b != null && !b.isRecycled()) {
                canvas.drawBitmap(b, null, r, night ? nightPaint : bmpPaint);
            } else {
                canvas.drawRect(r, pagePaint);
                request(i);
            }
        }
        canvas.restore();
        // pré-carrega vizinhas
        if (first > 0) request(first - 1);
        if (last + 1 < doc.count) request(last + 1);
        if (hq != null && !hq.isRecycled() && needsHq()) {
            float k = zoom / hqZoom;
            if (k == 1f) canvas.drawBitmap(hq, Math.round(hqX - sx), Math.round(hqY - sy), night ? nightPaint : bmpPaint);
            else {
                float l = hqX * k - sx, t = hqY * k - sy;
                r.set(l, t, l + hq.getWidth() * k, t + hq.getHeight() * k);
                canvas.drawBitmap(hq, null, r, night ? nightPaint : bmpPaint);
            }
        }
    }

    private void request(final int i) {
        if (doc == null || renderWidth <= 0 || pending.contains(i) || cache.get(i) != null) return;
        pending.add(i);
        final int width = renderWidth;
        final int gen = docGen;
        final int bw = baseWidth(i);
        doc.renderPage(i, bw, new PdfDoc.BitmapCallback() {
            @Override
            public void onBitmap(Bitmap bmp) {
                if (gen != docGen) return; // página da versão anterior do documento
                pending.remove(i);
                if (bmp == null) return;
                if (width != renderWidth) {
                    bmp.recycle();
                    return;
                }
                if (bw > width) bmp.setHasMipMap(true); // redução suave na tela
                cache.put(i, bmp);
                invalidate();
            }
        }, new PdfDoc.Check() {
            @Override
            public boolean stillNeeded() {
                return i >= visFirst - 2 && i <= visLast + 2;
            }
        });
    }

    // ------------------------------------------------------------------ alta resolução

    /** O bitmap da página inteira já não tem resolução para o zoom atual? */
    private boolean needsHq() {
        return doc != null && top != null && zoom * renderWidth > baseWidth(getCurrentPage()) * 1.05f;
    }

    /** O recorte nítido atual serve para a tela inteira neste zoom? */
    private boolean hqCovers() {
        return hq != null && hqZoom == zoom && hqX <= sx + 1 && hqY <= sy + 1
                && hqX + hq.getWidth() >= sx + getWidth() - 1 && hqY + hq.getHeight() >= sy + getHeight() - 1;
    }

    private void scheduleHq() {
        if (hqPosted || hqBusy || !needsHq() || hqCovers()) return;
        hqPosted = true;
        postDelayed(hqTask, 60);
    }

    private void dropHq() {
        // sem recycle(): o bitmap pode estar em um frame ainda não desenhado
        hq = null;
        hqGen++;
    }

    private void requestHq() {
        if (hqBusy || !needsHq() || hqCovers() || getWidth() == 0) return;
        // no meio da pinça o zoom muda a cada quadro: espera terminar
        if (scaler.isInProgress() || (zoomAnim != null && zoomAnim.isRunning())) {
            hqPosted = true;
            postDelayed(hqTask, 60);
            return;
        }
        final float z = zoom;
        int vw = getWidth(), vh = getHeight();
        // folga de 1/4 de tela para cada lado: arrastar continua nítido
        int mx = hqTight ? 0 : vw / 4, my = hqTight ? 0 : vh / 4;
        final int x0 = (int) Math.floor(Math.max(0, sx - mx)), y0 = (int) Math.floor(Math.max(0, sy - my));
        final int bw = (int) Math.ceil(Math.min(getWidth() * z, sx + vw + mx)) - x0;
        final int bh = (int) Math.ceil(Math.max(sy + vh, Math.min(totalH * z, sy + vh + my))) - y0;
        if (bw <= 0 || bh <= 0) return;
        int first = indexAt(y0 / z);
        int last = first;
        while (last + 1 < doc.count && top[last + 1] < (y0 + bh) / z) last++;
        java.util.List<PdfDoc.Region> regions = new java.util.ArrayList<PdfDoc.Region>();
        boolean plans = true;
        for (int i = first; i <= last; i++) {
            PdfDoc.Region rg = new PdfDoc.Region();
            rg.page = i;
            rg.left = pad * z - x0;
            rg.top = top[i] * z - y0;
            rg.width = dispW * z;
            rg.height = dispH[i] * z;
            regions.add(rg);
            plans &= plan(i);
        }
        // linhas finas reforçadas só quando já há espaço entre elas
        boolean thicken = plans && getResources().getDisplayMetrics().density >= 2f && z >= printZoom() * 0.7f;
        final int gen = hqGen;
        hqBusy = true;
        doc.renderViewport(bw, bh, regions.toArray(new PdfDoc.Region[0]), thicken, new PdfDoc.Check() {
            @Override
            public boolean stillNeeded() {
                return gen == hqGen;
            }
        }, new PdfDoc.BitmapCallback() {
            @Override
            public void onBitmap(Bitmap bmp) {
                hqBusy = false;
                if (gen != hqGen) {
                    if (bmp != null) bmp.recycle();
                    scheduleHq();
                    return;
                }
                if (bmp == null) {
                    // pouca memória: tenta uma vez só com a área visível
                    if (!hqTight) {
                        hqTight = true;
                        scheduleHq();
                    }
                    return;
                }
                hq = bmp;
                hqZoom = z;
                hqX = x0;
                hqY = y0;
                invalidate();
                scheduleHq(); // a tela pode ter andado enquanto desenhava
            }
        });
    }

    public void release() {
        removeCallbacks(hqTask);
        cache.evictAll();
        dropHq();
    }
}
