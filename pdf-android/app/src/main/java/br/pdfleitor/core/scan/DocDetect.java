package br.pdfleitor.core.scan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Encontra a folha de papel numa foto: devolve os 4 cantos do documento.
 * Trabalha numa versão reduzida da imagem (lado maior ~400 px) e combina três
 * estratégias — região mais clara, região diferente da cor das bordas da foto
 * e região cercada por contornos — escolhendo a que mais se parece com um
 * quadrilátero.
 */
public final class DocDetect {

    private DocDetect() {
    }

    /**
     * @param argb pixels ARGB da imagem reduzida
     * @return 8 valores {x,y} normalizados (0..1) na ordem: superior-esquerdo,
     * superior-direito, inferior-direito, inferior-esquerdo; ou null se nada confiável
     */
    public static float[] detect(int[] argb, int w, int h) {
        if (w < 16 || h < 16) return null;
        int n = w * h;
        int[] r = new int[n], g = new int[n], b = new int[n], lum = new int[n];
        for (int i = 0; i < n; i++) {
            int c = argb[i];
            r[i] = (c >> 16) & 255;
            g[i] = (c >> 8) & 255;
            b[i] = c & 255;
            lum[i] = (r[i] * 77 + g[i] * 150 + b[i] * 29) >> 8;
        }
        lum = blur(lum, w, h);
        r = blur(r, w, h);
        g = blur(g, w, h);
        b = blur(b, w, h);

        List<boolean[]> masks = new ArrayList<boolean[]>();
        // A) papel mais claro que o fundo
        int t = otsu(lum);
        boolean[] bright = new boolean[n];
        for (int i = 0; i < n; i++) bright[i] = lum[i] > t;
        masks.add(bright);
        // B) diferente da cor predominante nas bordas da foto (mesa, chão)
        int[] bg = borderColor(r, g, b, w, h);
        int[] dist = new int[n];
        for (int i = 0; i < n; i++) {
            int d = Math.abs(r[i] - bg[0]) + Math.abs(g[i] - bg[1]) + Math.abs(b[i] - bg[2]);
            dist[i] = Math.min(255, d / 2);
        }
        int td = otsu(dist);
        boolean[] differ = new boolean[n];
        for (int i = 0; i < n; i++) differ[i] = dist[i] > td;
        masks.add(differ);
        // C) região fechada por contornos
        masks.add(enclosed(lum, w, h));

        float[] best = null;
        double bestScore = 0;
        for (boolean[] m : masks) {
            double[] score = new double[1];
            float[] q = quadOf(m, w, h, score);
            if (q != null && score[0] > bestScore) {
                bestScore = score[0];
                best = q;
            }
        }
        if (best == null) return null;
        for (int i = 0; i < 8; i += 2) {
            best[i] = Math.max(0f, Math.min(1f, best[i] / (w - 1)));
            best[i + 1] = Math.max(0f, Math.min(1f, best[i + 1] / (h - 1)));
        }
        return best;
    }

    // ------------------------------------------------------------------ imagem

    private static int[] blur(int[] src, int w, int h) {
        int[] tmp = new int[src.length], out = new int[src.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int s = 0, c = 0;
                for (int k = -2; k <= 2; k++) {
                    int xx = x + k;
                    if (xx < 0 || xx >= w) continue;
                    s += src[y * w + xx];
                    c++;
                }
                tmp[y * w + x] = s / c;
            }
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int s = 0, c = 0;
                for (int k = -2; k <= 2; k++) {
                    int yy = y + k;
                    if (yy < 0 || yy >= h) continue;
                    s += tmp[yy * w + x];
                    c++;
                }
                out[y * w + x] = s / c;
            }
        }
        return out;
    }

    private static int otsu(int[] v) {
        int[] hist = new int[256];
        for (int x : v) hist[Math.max(0, Math.min(255, x))]++;
        long total = v.length, sum = 0;
        for (int i = 0; i < 256; i++) sum += (long) i * hist[i];
        long sumB = 0, wB = 0;
        double max = -1;
        int thr = 127;
        for (int i = 0; i < 256; i++) {
            wB += hist[i];
            if (wB == 0) continue;
            long wF = total - wB;
            if (wF == 0) break;
            sumB += (long) i * hist[i];
            double mB = (double) sumB / wB, mF = (double) (sum - sumB) / wF;
            double between = (double) wB * wF * (mB - mF) * (mB - mF);
            if (between > max) {
                max = between;
                thr = i;
            }
        }
        return thr;
    }

    /** Cor mediana de uma moldura fina nas bordas da imagem. */
    private static int[] borderColor(int[] r, int[] g, int[] b, int w, int h) {
        int m = Math.max(2, Math.min(w, h) / 30);
        int cap = 2 * m * (w + h);
        int[] rs = new int[cap], gs = new int[cap], bs = new int[cap];
        int k = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (x >= m && x < w - m && y >= m && y < h - m) continue;
                if (k >= cap) break;
                int i = y * w + x;
                rs[k] = r[i];
                gs[k] = g[i];
                bs[k] = b[i];
                k++;
            }
        }
        rs = Arrays.copyOf(rs, k);
        gs = Arrays.copyOf(gs, k);
        bs = Arrays.copyOf(bs, k);
        Arrays.sort(rs);
        Arrays.sort(gs);
        Arrays.sort(bs);
        return new int[]{rs[k / 2], gs[k / 2], bs[k / 2]};
    }

    /** Pixels que NÃO são alcançados a partir das bordas sem atravessar um contorno. */
    private static boolean[] enclosed(int[] lum, int w, int h) {
        int n = w * h;
        int[] mag = new int[n];
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                int i = y * w + x;
                int gx = lum[i - w + 1] + 2 * lum[i + 1] + lum[i + w + 1] - lum[i - w - 1] - 2 * lum[i - 1] - lum[i + w - 1];
                int gy = lum[i + w - 1] + 2 * lum[i + w] + lum[i + w + 1] - lum[i - w - 1] - 2 * lum[i - w] - lum[i - w + 1];
                mag[i] = Math.min(255, (Math.abs(gx) + Math.abs(gy)) / 4);
            }
        }
        // limiar: os ~12% de gradiente mais forte
        int[] hist = new int[256];
        for (int v : mag) hist[v]++;
        int target = (int) (n * 0.12), acc = 0, thr = 255;
        for (int i = 255; i >= 0; i--) {
            acc += hist[i];
            if (acc >= target) {
                thr = Math.max(8, i);
                break;
            }
        }
        boolean[] edge = new boolean[n];
        for (int i = 0; i < n; i++) edge[i] = mag[i] >= thr;
        // engrossa os contornos para fechar pequenas falhas
        boolean[] thick = new boolean[n];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (!edge[y * w + x]) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx >= 0 && xx < w && yy >= 0 && yy < h) thick[yy * w + xx] = true;
                    }
                }
            }
        }
        boolean[] outside = new boolean[n];
        int[] stack = new int[n];
        int sp = 0;
        for (int x = 0; x < w; x++) {
            stack[sp++] = x;
            stack[sp++] = (h - 1) * w + x;
        }
        for (int y = 1; y < h - 1; y++) {
            stack[sp++] = y * w;
            stack[sp++] = y * w + w - 1;
        }
        // as bordas da foto contam como fundo mesmo que haja contorno nelas
        while (sp > 0) {
            int i = stack[--sp];
            if (outside[i]) continue;
            int x = i % w, y = i / w;
            boolean border = x == 0 || y == 0 || x == w - 1 || y == h - 1;
            if (thick[i] && !border) continue;
            outside[i] = true;
            if (thick[i]) continue;
            if (x > 0) stack[sp++] = i - 1;
            if (x < w - 1) stack[sp++] = i + 1;
            if (y > 0) stack[sp++] = i - w;
            if (y < h - 1) stack[sp++] = i + w;
            if (sp > n - 8) sp = n - 8;
        }
        boolean[] in = new boolean[n];
        for (int i = 0; i < n; i++) in[i] = !outside[i];
        return in;
    }

    // ------------------------------------------------------------------ geometria

    /** Maior componente da máscara → casco convexo → quadrilátero de maior área. */
    private static float[] quadOf(boolean[] mask, int w, int h, double[] scoreOut) {
        int n = w * h;
        int[] label = new int[n];
        int[] stack = new int[n];
        int bestLabel = 0, bestSize = 0, cur = 0;
        for (int s = 0; s < n; s++) {
            if (!mask[s] || label[s] != 0) continue;
            cur++;
            int size = 0, sp = 0;
            stack[sp++] = s;
            label[s] = cur;
            while (sp > 0) {
                int i = stack[--sp];
                size++;
                int x = i % w, y = i / w;
                if (x > 0 && mask[i - 1] && label[i - 1] == 0) {
                    label[i - 1] = cur;
                    stack[sp++] = i - 1;
                }
                if (x < w - 1 && mask[i + 1] && label[i + 1] == 0) {
                    label[i + 1] = cur;
                    stack[sp++] = i + 1;
                }
                if (y > 0 && mask[i - w] && label[i - w] == 0) {
                    label[i - w] = cur;
                    stack[sp++] = i - w;
                }
                if (y < h - 1 && mask[i + w] && label[i + w] == 0) {
                    label[i + w] = cur;
                    stack[sp++] = i + w;
                }
            }
            if (size > bestSize) {
                bestSize = size;
                bestLabel = cur;
            }
        }
        if (bestSize < n * 0.10) return null;
        // pontos de contorno do componente
        List<int[]> pts = new ArrayList<int[]>();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (label[i] != bestLabel) continue;
                boolean edge = x == 0 || y == 0 || x == w - 1 || y == h - 1 || label[i - 1] != bestLabel
                        || label[i + 1] != bestLabel || label[i - w] != bestLabel || label[i + w] != bestLabel;
                if (edge) pts.add(new int[]{x, y});
            }
        }
        List<int[]> hull = hull(pts);
        if (hull.size() < 4) return null;
        // simplifica o casco removendo os vértices que menos contribuem
        while (hull.size() > 14) {
            int worst = -1;
            double min = Double.MAX_VALUE;
            int m = hull.size();
            for (int i = 0; i < m; i++) {
                double a = Math.abs(cross(hull.get((i + m - 1) % m), hull.get(i), hull.get((i + 1) % m)));
                if (a < min) {
                    min = a;
                    worst = i;
                }
            }
            hull.remove(worst);
        }
        int m = hull.size();
        double bestArea = 0;
        int[] bq = null;
        for (int a = 0; a < m - 3; a++) {
            for (int b = a + 1; b < m - 2; b++) {
                for (int c = b + 1; c < m - 1; c++) {
                    for (int d = c + 1; d < m; d++) {
                        double ar = area(hull.get(a), hull.get(b), hull.get(c), hull.get(d));
                        if (ar > bestArea) {
                            bestArea = ar;
                            bq = new int[]{a, b, c, d};
                        }
                    }
                }
            }
        }
        if (bq == null) return null;
        double frac = bestArea / n;
        if (frac < 0.10) return null;
        // quão "cheio" o quadrilátero está pela região (1 = perfeito)
        double fill = bestSize / Math.max(1.0, bestArea);
        if (fill < 0.78 || fill > 1.25) return null;
        float[] q = new float[8];
        for (int i = 0; i < 4; i++) {
            q[i * 2] = hull.get(bq[i])[0];
            q[i * 2 + 1] = hull.get(bq[i])[1];
        }
        q = order(q);
        if (!sane(q)) return null;
        // prefere regiões que não sejam a foto inteira e bem preenchidas
        double touch = frac > 0.97 ? 0.5 : 1.0;
        scoreOut[0] = (1.0 - Math.abs(1.0 - fill)) * touch * (0.6 + 0.4 * Math.min(1.0, frac / 0.4));
        return q;
    }

    private static double cross(int[] o, int[] a, int[] b) {
        return (double) (a[0] - o[0]) * (b[1] - o[1]) - (double) (a[1] - o[1]) * (b[0] - o[0]);
    }

    private static double area(int[] a, int[] b, int[] c, int[] d) {
        return Math.abs((double) a[0] * b[1] - (double) b[0] * a[1] + (double) b[0] * c[1] - (double) c[0] * b[1]
                + (double) c[0] * d[1] - (double) d[0] * c[1] + (double) d[0] * a[1] - (double) a[0] * d[1]) / 2;
    }

    /** Casco convexo (cadeia monótona de Andrew), em ordem anti-horária. */
    private static List<int[]> hull(List<int[]> pts) {
        int[][] p = pts.toArray(new int[0][]);
        Arrays.sort(p, new java.util.Comparator<int[]>() {
            @Override
            public int compare(int[] a, int[] b) {
                return a[0] != b[0] ? a[0] - b[0] : a[1] - b[1];
            }
        });
        int n = p.length;
        if (n < 3) return new ArrayList<int[]>(Arrays.asList(p));
        int[][] hl = new int[2 * n][];
        int k = 0;
        for (int i = 0; i < n; i++) {
            while (k >= 2 && cross(hl[k - 2], hl[k - 1], p[i]) <= 0) k--;
            hl[k++] = p[i];
        }
        for (int i = n - 2, t = k + 1; i >= 0; i--) {
            while (k >= t && cross(hl[k - 2], hl[k - 1], p[i]) <= 0) k--;
            hl[k++] = p[i];
        }
        List<int[]> out = new ArrayList<int[]>();
        for (int i = 0; i < k - 1; i++) out.add(hl[i]);
        return out;
    }

    /** Ordena: superior-esquerdo, superior-direito, inferior-direito, inferior-esquerdo. */
    public static float[] order(float[] q) {
        float cx = 0, cy = 0;
        for (int i = 0; i < 4; i++) {
            cx += q[i * 2] / 4;
            cy += q[i * 2 + 1] / 4;
        }
        final float fx = cx, fy = cy;
        Integer[] idx = {0, 1, 2, 3};
        final float[] qq = q;
        Arrays.sort(idx, new java.util.Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                double aa = Math.atan2(qq[a * 2 + 1] - fy, qq[a * 2] - fx), ab = Math.atan2(qq[b * 2 + 1] - fy, qq[b * 2] - fx);
                return Double.compare(aa, ab);
            }
        });
        // em ordem horária na tela (y para baixo); começa no de menor x+y
        int start = 0;
        float min = Float.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            float s = q[idx[i] * 2] + q[idx[i] * 2 + 1];
            if (s < min) {
                min = s;
                start = i;
            }
        }
        float[] out = new float[8];
        for (int i = 0; i < 4; i++) {
            int j = idx[(start + i) % 4];
            out[i * 2] = q[j * 2];
            out[i * 2 + 1] = q[j * 2 + 1];
        }
        return out;
    }

    /** Ângulos internos razoáveis (entre 35° e 145°). */
    private static boolean sane(float[] q) {
        for (int i = 0; i < 4; i++) {
            int p = (i + 3) % 4, nx = (i + 1) % 4;
            double ax = q[p * 2] - q[i * 2], ay = q[p * 2 + 1] - q[i * 2 + 1];
            double bx = q[nx * 2] - q[i * 2], by = q[nx * 2 + 1] - q[i * 2 + 1];
            double la = Math.hypot(ax, ay), lb = Math.hypot(bx, by);
            if (la < 4 || lb < 4) return false;
            double ang = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, (ax * bx + ay * by) / (la * lb)))));
            if (ang < 35 || ang > 145) return false;
        }
        return true;
    }
}
