package br.pdfleitor.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Documento PDF aberto com o PdfRenderer nativo. Todo acesso ao renderer
 * acontece em uma única thread dedicada (o PdfRenderer não é thread-safe).
 */
public class PdfDoc {

    public interface OpenCallback {
        void onOpened(PdfDoc doc);

        void onError(String message);

        /** O PDF é protegido: é preciso informar a senha. */
        void onLocked();
    }

    public interface BitmapCallback {
        void onBitmap(Bitmap bmp);
    }

    private final ExecutorService ex = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private ParcelFileDescriptor pfd;
    private PdfRenderer renderer;
    /** Página mantida aberta: reabrir uma planta a cada movimento obrigaria a interpretá-la toda de novo. */
    private PdfRenderer.Page held;
    private int heldIndex = -1;
    public int count;
    public float[] w, h;
    private volatile boolean closed;
    /** Páginas desenhadas (Word, PowerPoint…): sem PdfRenderer. */
    private Pages pages;
    /** Chamado quando os tamanhos reais das páginas chegam (PDFs grandes). */
    public Runnable onSizesChanged;

    /** Documento a partir de páginas gravadas (abre sem gerar PDF). */
    public static PdfDoc fromPages(Pages p) {
        PdfDoc d = new PdfDoc();
        d.pages = p;
        d.count = p.count();
        d.w = new float[d.count];
        d.h = new float[d.count];
        for (int i = 0; i < d.count; i++) {
            d.w[i] = p.sizes.get(i)[0];
            d.h[i] = p.sizes.get(i)[1];
        }
        return d;
    }

    /** Página pronta para desenhar (o PdfRenderer só aceita uma aberta por vez). */
    private PdfRenderer.Page page(int i) {
        if (held != null && heldIndex == i) return held;
        dropPage();
        held = renderer.openPage(i);
        heldIndex = i;
        return held;
    }

    private void dropPage() {
        PdfRenderer.Page p = held;
        held = null;
        heldIndex = -1;
        if (p == null) return;
        try {
            p.close();
        } catch (Exception ignored) {
        }
    }

    /** Lê os tamanhos das páginas restantes em blocos, sem atrasar a renderização das primeiras. */
    private void sizesFrom(final int start) {
        ex.execute(new Runnable() {
            @Override
            public void run() {
                if (closed || renderer == null) return;
                boolean changed = false;
                int end = Math.min(count, start + 25);
                dropPage();
                try {
                    for (int i = start; i < end; i++) {
                        PdfRenderer.Page p = renderer.openPage(i);
                        if (p.getWidth() != w[i] || p.getHeight() != h[i]) {
                            w[i] = p.getWidth();
                            h[i] = p.getHeight();
                            changed = true;
                        }
                        p.close();
                    }
                } catch (Throwable ignored) {
                    return;
                }
                if (changed) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!closed && onSizesChanged != null) onSizesChanged.run();
                        }
                    });
                }
                if (end < count) sizesFrom(end);
            }
        });
    }

    private PdfDoc() {
    }

    public static void open(final Context c, final Uri uri, final OpenCallback cb) {
        final PdfDoc d = new PdfDoc();
        d.ex.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    d.pfd = c.getContentResolver().openFileDescriptor(uri, "r");
                    if (d.pfd == null) throw new IOException("Não foi possível abrir o arquivo.");
                    d.renderer = Converter.openRenderer(d.pfd);
                    d.count = d.renderer.getPageCount();
                    d.w = new float[d.count];
                    d.h = new float[d.count];
                    // só as primeiras páginas antes de exibir; as demais assumem o mesmo tamanho até serem lidas
                    final int first = Math.min(d.count, 12);
                    for (int i = 0; i < first; i++) {
                        PdfRenderer.Page p = d.renderer.openPage(i);
                        d.w[i] = p.getWidth();
                        d.h[i] = p.getHeight();
                        p.close();
                    }
                    for (int i = first; i < d.count; i++) {
                        d.w[i] = d.w[Math.max(0, first - 1)];
                        d.h[i] = d.h[Math.max(0, first - 1)];
                    }
                    d.main.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.onOpened(d);
                        }
                    });
                    if (first < d.count) d.sizesFrom(first);
                } catch (final Exception e) {
                    d.closeNow();
                    if (e instanceof Converter.Locked) {
                        d.main.post(new Runnable() {
                            @Override
                            public void run() {
                                cb.onLocked();
                            }
                        });
                        return;
                    }
                    final String msg = e instanceof java.io.FileNotFoundException
                            ? "Arquivo não encontrado. Ele pode ter sido movido, renomeado ou apagado."
                            : e instanceof SecurityException
                            ? "Sem permissão para abrir este arquivo. Abra-o novamente pelo botão \"+\"."
                            : (e.getMessage() != null ? e.getMessage() : "Não foi possível abrir o PDF.");
                    d.main.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.onError(msg);
                        }
                    });
                }
            }
        });
    }

    /** Renderiza a página inteira com a largura informada (em pixels). */
    public void renderPage(final int index, final int width, final BitmapCallback cb, final Check check) {
        ex.execute(new Runnable() {
            @Override
            public void run() {
                if (closed) return;
                if (check != null && !check.stillNeeded()) {
                    post(cb, null);
                    return;
                }
                Bitmap bmp = null;
                try {
                    int height = Math.max(1, Math.round(width * h[index] / w[index]));
                    bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                    bmp.eraseColor(Color.WHITE);
                    if (pages != null) {
                        Canvas c = new Canvas(bmp);
                        c.scale(width / w[index], height / h[index]);
                        c.drawPicture(pages.pics.get(index));
                    } else {
                        Matrix m = new Matrix();
                        m.setScale(width / w[index], height / h[index]);
                        page(index).render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    }
                } catch (Throwable t) {
                    if (bmp != null) bmp.recycle();
                    bmp = null;
                }
                post(cb, bmp);
            }
        });
    }

    public interface Check {
        boolean stillNeeded();
    }

    /** Uma região de página para a renderização de alta resolução. */
    public static class Region {
        public int page;
        public float left, top, width, height; // posição da página na tela (px)
    }

    /**
     * Engrossa em 1 pixel tudo o que é escuro. Plantas usam linhas de espessura
     * zero, que saem com 1 pixel em qualquer zoom — quase invisível em telas
     * de alta densidade.
     */
    private static Bitmap thicken(Bitmap src) {
        Bitmap out = null;
        try {
            out = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            c.drawBitmap(src, 0, 0, null);
            Paint p = new Paint();
            p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DARKEN));
            c.drawBitmap(src, 1, 0, p);
            c.drawBitmap(src, 0, 1, p);
            src.recycle();
            return out;
        } catch (OutOfMemoryError e) {
            if (out != null) out.recycle();
            return src;
        }
    }

    /** Renderiza um recorte da tela em alta resolução (zoom). */
    public void renderViewport(final int vw, final int vh, final Region[] regions, final boolean thicken, final Check check, final BitmapCallback cb) {
        ex.execute(new Runnable() {
            @Override
            public void run() {
                if (closed) return;
                if (!check.stillNeeded()) {
                    post(cb, null);
                    return;
                }
                Bitmap bmp = null;
                try {
                    bmp = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
                    Canvas c = new Canvas(bmp);
                    Paint white = new Paint();
                    white.setColor(Color.WHITE);
                    for (Region r : regions) {
                        if (!check.stillNeeded()) {
                            bmp.recycle();
                            post(cb, null);
                            return;
                        }
                        Rect clip = new Rect(Math.max(0, (int) Math.floor(r.left)), Math.max(0, (int) Math.floor(r.top)),
                                Math.min(vw, (int) Math.ceil(r.left + r.width)), Math.min(vh, (int) Math.ceil(r.top + r.height)));
                        if (clip.width() <= 0 || clip.height() <= 0) continue;
                        c.drawRect(clip, white);
                        if (pages != null) {
                            c.save();
                            c.clipRect(clip);
                            c.translate(r.left, r.top);
                            c.scale(r.width / w[r.page], r.height / h[r.page]);
                            c.drawPicture(pages.pics.get(r.page));
                            c.restore();
                        } else {
                            Matrix m = new Matrix();
                            m.setScale(r.width / w[r.page], r.height / h[r.page]);
                            m.postTranslate(r.left, r.top);
                            page(r.page).render(bmp, clip, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        }
                    }
                    if (thicken) bmp = thicken(bmp);
                } catch (Throwable t) {
                    if (bmp != null) bmp.recycle();
                    bmp = null;
                }
                post(cb, bmp);
            }
        });
    }

    private void post(final BitmapCallback cb, final Bitmap bmp) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (closed) {
                    if (bmp != null) bmp.recycle();
                    return;
                }
                cb.onBitmap(bmp);
            }
        });
    }

    public void close() {
        closed = true;
        ex.execute(new Runnable() {
            @Override
            public void run() {
                closeNow();
            }
        });
        ex.shutdown();
    }

    private void closeNow() {
        dropPage();
        try {
            if (renderer != null) renderer.close();
        } catch (Exception ignored) {
        }
        try {
            if (pfd != null) pfd.close();
        } catch (Exception ignored) {
        }
        renderer = null;
        pfd = null;
    }
}
