package br.pdfleitor.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.media.ExifInterface;

import java.io.File;

import br.pdfleitor.core.scan.DocDetect;

/** Operações de imagem do scanner: carregar a foto, achar a folha, endireitar e filtrar. */
final class ScanImage {

    static final int ORIGINAL = 0, DOCUMENT = 1, GRAY = 2, BW = 3;
    static final String[] FILTER_NAMES = {"Original", "Documento", "Cinza", "P&B"};
    /** Lado maior da página final (≈ A4 a 190 dpi: nítido e leve). */
    static final int PAGE_SIDE = 2200;

    private ScanImage() {
    }

    /** Carrega a foto com o lado maior até maxSide, já na orientação correta (EXIF). */
    static Bitmap load(File f, int maxSide) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        Bitmap b;
        try {
            b = BitmapFactory.decodeFile(f.getPath(), o2);
        } catch (OutOfMemoryError e) {
            o2.inSampleSize = sample * 2;
            b = BitmapFactory.decodeFile(f.getPath(), o2);
        }
        if (b == null) return null;
        int deg = 0;
        try {
            int or = new ExifInterface(f.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (or == ExifInterface.ORIENTATION_ROTATE_90) deg = 90;
            else if (or == ExifInterface.ORIENTATION_ROTATE_180) deg = 180;
            else if (or == ExifInterface.ORIENTATION_ROTATE_270) deg = 270;
        } catch (Throwable ignored) {
        }
        float scale = Math.min(1f, (float) maxSide / Math.max(b.getWidth(), b.getHeight()));
        if (deg != 0 || scale < 0.999f) b = transform(b, deg, scale);
        return b;
    }

    static Bitmap transform(Bitmap b, int deg, float scale) {
        Matrix m = new Matrix();
        if (scale != 1f) m.postScale(scale, scale);
        if (deg != 0) m.postRotate(deg);
        Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (r != b) b.recycle();
        return r;
    }

    /** Cantos da folha (em pixels da imagem), ou um retângulo com pequena margem se não achar. */
    static float[] detect(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        float k = 400f / Math.max(w, h);
        int sw = Math.max(16, Math.round(w * k)), sh = Math.max(16, Math.round(h * k));
        float[] q = null;
        try {
            Bitmap small = Bitmap.createScaledBitmap(b, sw, sh, true);
            int[] px = new int[sw * sh];
            small.getPixels(px, 0, sw, 0, 0, sw, sh);
            if (small != b) small.recycle();
            q = DocDetect.detect(px, sw, sh);
        } catch (Throwable ignored) {
        }
        if (q == null) return full(w, h, 0.06f);
        float cx = 0, cy = 0;
        for (int i = 0; i < 8; i += 2) {
            q[i] *= w - 1;
            q[i + 1] *= h - 1;
            cx += q[i] / 4;
            cy += q[i + 1] / 4;
        }
        // puxa os cantos ~1,2% para dentro: evita sobrar um filete do fundo nas bordas
        for (int i = 0; i < 8; i += 2) {
            q[i] += (cx - q[i]) * 0.012f;
            q[i + 1] += (cy - q[i + 1]) * 0.012f;
        }
        return q;
    }

    static float[] full(int w, int h, float inset) {
        float dx = w * inset, dy = h * inset;
        return new float[]{dx, dy, w - dx, dy, w - dx, h - dy, dx, h - dy};
    }

    /** Endireita o quadrilátero (TL, TR, BR, BL) num retângulo. */
    static Bitmap warp(Bitmap src, float[] q) {
        double top = Math.hypot(q[2] - q[0], q[3] - q[1]), bottom = Math.hypot(q[4] - q[6], q[5] - q[7]);
        double left = Math.hypot(q[6] - q[0], q[7] - q[1]), right = Math.hypot(q[4] - q[2], q[5] - q[3]);
        double w = Math.max(top, bottom), h = Math.max(left, right);
        double k = Math.min(1.0, PAGE_SIDE / Math.max(w, h));
        int ow = Math.max(8, (int) Math.round(w * k)), oh = Math.max(8, (int) Math.round(h * k));
        Bitmap out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888);
        Matrix m = new Matrix();
        m.setPolyToPoly(q, 0, new float[]{0, 0, ow, 0, ow, oh, 0, oh}, 0, 4);
        Canvas c = new Canvas(out);
        c.drawColor(0xFFFFFFFF);
        c.drawBitmap(src, m, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG));
        return out;
    }

    // ------------------------------------------------------------------ filtros

    /**
     * Aplica o filtro e devolve um novo bitmap (o original não é alterado).
     * "Documento", "Cinza" e "P&B" igualam a iluminação: estimam o branco do
     * papel em cada região e clareiam sombras, deixando o fundo branco.
     */
    static Bitmap filter(Bitmap src, int mode) {
        if (mode == ORIGINAL) return src.copy(Bitmap.Config.ARGB_8888, false);
        int w = src.getWidth(), h = src.getHeight();
        // mapa do "branco do papel" em baixa resolução
        int cell = Math.max(8, Math.max(w, h) / 48);
        int gw = (w + cell - 1) / cell, gh = (h + cell - 1) / cell;
        float[] white = new float[gw * gh];
        int[] row = new int[w * cell];
        int[] hist = new int[256];
        for (int gy = 0; gy < gh; gy++) {
            int y0 = gy * cell, rows = Math.min(cell, h - y0);
            src.getPixels(row, 0, w, 0, y0, w, rows);
            for (int gx = 0; gx < gw; gx++) {
                java.util.Arrays.fill(hist, 0);
                int x0 = gx * cell, cols = Math.min(cell, w - x0), n = 0;
                for (int yy = 0; yy < rows; yy += 2) {
                    for (int xx = 0; xx < cols; xx += 2) {
                        int c = row[yy * w + x0 + xx];
                        hist[(((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 150 + (c & 255) * 29) >> 8]++;
                        n++;
                    }
                }
                // percentil 85: o papel, ignorando o texto escuro
                int target = (int) (n * 0.15f), acc = 0, v = 255;
                for (int i = 255; i >= 0; i--) {
                    acc += hist[i];
                    if (acc > target) {
                        v = i;
                        break;
                    }
                }
                white[gy * gw + gx] = Math.max(60, v);
            }
        }
        // células dominadas por figura/texto herdam o branco das vizinhas (máximo local) e suavização
        white = spread(white, gw, gh);
        white = smooth(white, gw, gh);

        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        int strip = 64;
        int[] px = new int[w * strip];
        int[] lut = curve(mode);
        for (int y0 = 0; y0 < h; y0 += strip) {
            int rows = Math.min(strip, h - y0);
            src.getPixels(px, 0, w, 0, y0, w, rows);
            for (int yy = 0; yy < rows; yy++) {
                float fy = (y0 + yy + 0.5f) / cell - 0.5f;
                int gy0 = Math.max(0, Math.min(gh - 1, (int) Math.floor(fy))), gy1 = Math.min(gh - 1, gy0 + 1);
                float ty = Math.max(0, Math.min(1, fy - gy0));
                for (int x = 0; x < w; x++) {
                    float fx = (x + 0.5f) / cell - 0.5f;
                    int gx0 = Math.max(0, Math.min(gw - 1, (int) Math.floor(fx))), gx1 = Math.min(gw - 1, gx0 + 1);
                    float tx = Math.max(0, Math.min(1, fx - gx0));
                    float wv = (white[gy0 * gw + gx0] * (1 - tx) + white[gy0 * gw + gx1] * tx) * (1 - ty)
                            + (white[gy1 * gw + gx0] * (1 - tx) + white[gy1 * gw + gx1] * tx) * ty;
                    int gain = (int) (255f * 256f / wv); // ponto fixo 8.8
                    int c = px[yy * w + x];
                    int r = Math.min(255, (((c >> 16) & 255) * gain) >> 8);
                    int g = Math.min(255, (((c >> 8) & 255) * gain) >> 8);
                    int b = Math.min(255, ((c & 255) * gain) >> 8);
                    if (mode == DOCUMENT) {
                        px[yy * w + x] = 0xFF000000 | (lut[r] << 16) | (lut[g] << 8) | lut[b];
                    } else {
                        int l = lut[(r * 77 + g * 150 + b * 29) >> 8];
                        px[yy * w + x] = 0xFF000000 | (l << 16) | (l << 8) | l;
                    }
                }
            }
            out.setPixels(px, 0, w, 0, y0, w, rows);
        }
        return out;
    }

    /** Curva de contraste por filtro (entrada já normalizada pelo branco do papel). */
    private static int[] curve(int mode) {
        float lo = mode == BW ? 0.52f : mode == GRAY ? 0.10f : 0.12f;
        float hi = mode == BW ? 0.80f : mode == GRAY ? 0.90f : 0.88f;
        int[] lut = new int[256];
        for (int i = 0; i < 256; i++) {
            float t = (i / 255f - lo) / (hi - lo);
            t = Math.max(0, Math.min(1, t));
            if (mode == BW) t = t * t * (3 - 2 * t); // transição suave em vez de serrilhado
            lut[i] = Math.round(t * 255);
        }
        return lut;
    }

    private static float[] spread(float[] v, int w, int h) {
        float[] o = new float[v.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float m = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx >= 0 && xx < w && yy >= 0 && yy < h) m = Math.max(m, v[yy * w + xx]);
                    }
                }
                o[y * w + x] = m;
            }
        }
        return o;
    }

    private static float[] smooth(float[] v, int w, int h) {
        float[] o = new float[v.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float s = 0;
                int n = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx >= 0 && xx < w && yy >= 0 && yy < h) {
                            s += v[yy * w + xx];
                            n++;
                        }
                    }
                }
                o[y * w + x] = s / n;
            }
        }
        return o;
    }
}
