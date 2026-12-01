package br.pdfleitor.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Reconstrói um documento editável a partir das linhas, imagens e traços
 * vetoriais de um PDF, preservando a aparência: tamanho da página e margens,
 * fontes, tamanhos, cores, negrito/itálico, sobrescrito, alinhamento, recuos,
 * espaçamentos e entrelinha; tabelas a partir das linhas de grade (larguras,
 * alturas, células mescladas, sombreamento e bordas); linhas horizontais e
 * imagens na posição em que aparecem.
 */
public final class PdfLayout {

    private PdfLayout() {
    }

    /** Geometria comum a todas as páginas (pt). */
    public static final class Geo {
        public double pageW = 595.3, pageH = 841.9, mL = 72, mR = 72, mT = 72, mB = 72;
    }

    static double single(String font) {
        if (font == null) return 1.17;
        String f = font.toLowerCase();
        if (f.startsWith("calibri") || f.startsWith("carlito")) return 1.22;
        if (f.startsWith("cambria") || f.startsWith("caladea")) return 1.17;
        return 1.15;
    }

    private static double asc(double lineH) {
        return lineH * 0.78;
    }

    /** Geometria de cada página: páginas do mesmo tamanho compartilham margens. */
    public static Geo[] geometries(List<double[]> boxes, List<List<PdfText.Line>> pages, List<List<PdfText.Img>> images) {
        Geo[] out = new Geo[boxes.size()];
        for (int i = 0; i < boxes.size(); i++) {
            if (out[i] != null) continue;
            double[] b = boxes.get(i);
            List<double[]> bs = new ArrayList<double[]>();
            List<List<PdfText.Line>> ps = new ArrayList<List<PdfText.Line>>();
            List<List<PdfText.Img>> is = new ArrayList<List<PdfText.Img>>();
            List<Integer> idx = new ArrayList<Integer>();
            for (int j = i; j < boxes.size(); j++) {
                double[] c = boxes.get(j);
                if (Math.abs(c[2] - c[0] - (b[2] - b[0])) < 2 && Math.abs(c[3] - c[1] - (b[3] - b[1])) < 2 && c[4] == b[4]) {
                    bs.add(c);
                    ps.add(j < pages.size() ? pages.get(j) : new ArrayList<PdfText.Line>());
                    is.add(images != null && j < images.size() ? images.get(j) : null);
                    idx.add(j);
                }
            }
            Geo g = geometry(bs, ps, is);
            for (int j : idx) out[j] = g;
        }
        return out;
    }

    /** Calcula página e margens a partir do conteúdo das páginas dadas. */
    public static Geo geometry(List<double[]> boxes, List<List<PdfText.Line>> pages, List<List<PdfText.Img>> images) {
        Geo g = new Geo();
        if (boxes.isEmpty()) return g;
        double[] b0 = boxes.get(0);
        boolean rot = b0[4] == 90 || b0[4] == 270 || b0[4] == -90 || b0[4] == -270;
        g.pageW = rot ? b0[3] - b0[1] : b0[2] - b0[0];
        g.pageH = rot ? b0[2] - b0[0] : b0[3] - b0[1];
        double l = 1e9, r = 1e9, t = 1e9, bt = 1e9;
        for (int i = 0; i < pages.size() && i < boxes.size(); i++) {
            double[] b = boxes.get(i);
            if (b[4] != 0) continue;
            for (PdfText.Line ln : pages.get(i)) {
                l = Math.min(l, ln.x - b[0]);
                r = Math.min(r, b[2] - ln.endX);
                double lh = ln.size * single(font(ln));
                t = Math.min(t, b[3] - ln.y - asc(lh));
                bt = Math.min(bt, ln.y - (lh - asc(lh)) - b[1]);
            }
            if (images != null && i < images.size() && images.get(i) != null) {
                for (PdfText.Img im : images.get(i)) {
                    if (im.w > (b[2] - b[0]) * 0.9) continue; // imagem de fundo
                    l = Math.min(l, im.x - b[0]);
                    r = Math.min(r, b[2] - im.x - im.w);
                    t = Math.min(t, b[3] - im.y - im.h);
                    bt = Math.min(bt, im.y - b[1]);
                }
            }
        }
        if (l < 1e8) {
            g.mL = clamp(l, 14, 220);
            g.mR = clamp(r, 14, 220);
            g.mT = clamp(t, 14, 220);
            // folga no rodapé: se o Word gastar um pouco mais de altura, o texto não pula de página
            g.mB = Math.max(2, clamp(bt, 0, 220) * 0.45);
        }
        return g;
    }

    /**
     * Página "de design" (fundo colorido, formas com curvas, muitas áreas de cor)
     * que não pode ser reconstruída como texto sem perder a aparência.
     */
    public static boolean isGraphic(double[] box, List<double[]> fills, List<double[]> curves) {
        double pageArea = Math.max(1, (box[2] - box[0]) * (box[3] - box[1]));
        if (fills != null) {
            for (double[] f : fills) {
                int col = (int) f[4] | 0xFF000000;
                if (col == 0xFFFFFFFF) continue;
                if ((f[2] - f[0]) * (f[3] - f[1]) > pageArea * 0.2) return true;
            }
        }
        double ca = 0;
        if (curves != null) for (double[] c : curves) ca += (c[2] - c[0]) * (c[3] - c[1]);
        return ca > pageArea * 0.06;
    }

    /**
     * A página tem elementos gráficos que não viram texto/tabela no Word
     * (logo vetorial, faixas e caixas coloridas, marca d'água)? Então o fundo
     * da página é preservado como imagem atrás do texto editável.
     */
    public static boolean needsBackground(double[] box, List<PdfText.Line> lines, List<double[]> rawSegs,
                                          List<double[]> fills, List<double[]> curves) {
        double pageArea = Math.max(1, (box[2] - box[0]) * (box[3] - box[1]));
        double ca = 0;
        if (curves != null) for (double[] c : curves) ca += Math.max(0, (c[2] - c[0]) * (c[3] - c[1]));
        if (ca > pageArea * 0.003) return true;
        if (fills == null || fills.isEmpty()) return false;
        List<Seg> leftover = new ArrayList<Seg>();
        List<Grid> gs = grids(segments(rawSegs), box[2] - box[0], box[3] - box[1], leftover);
        gs.addAll(fillGrids(fills, gs, box));
        double decor = 0;
        for (double[] f : fills) {
            int col = (int) f[4] | 0xFF000000;
            if (col == 0xFFFFFFFF) continue;
            double w = f[2] - f[0], h = f[3] - f[1];
            if (w <= 2.5 || h <= 2.5) continue;
            double cx = (f[0] + f[2]) / 2, cy = (f[1] + f[3]) / 2;
            boolean inTable = false;
            for (Grid g : gs) {
                if (cx >= g.xs[0] - 1 && cx <= g.xs[g.xs.length - 1] + 1 && cy <= g.ys[0] + 1 && cy >= g.ys[g.ys.length - 1] - 1) {
                    inTable = true;
                    break;
                }
            }
            if (inTable) continue;
            // realce de texto (faixa da altura de uma linha atrás do texto) não conta
            boolean highlight = false;
            if (lines != null && h < 30) {
                for (PdfText.Line ln : lines) {
                    if (ln.y >= f[1] - 1 && ln.y <= f[3] && ln.x < f[2] && ln.endX > f[0] && h < ln.size * 2.2) {
                        highlight = true;
                        break;
                    }
                }
            }
            if (!highlight) decor += w * h;
        }
        return decor > pageArea * 0.015;
    }

    static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static String font(PdfText.Line ln) {
        for (PdfText.Span s : ln.spans) if (s.font != null && s.text.trim().length() > 0) return s.font;
        return null;
    }

    // ================================================================== traços

    private static final class Seg {
        boolean h; // horizontal: y = p, x de a1 a a2; vertical: x = p, y de a1 a a2
        double p, a1, a2, w;
        int color;
        int group = -1;
    }

    private static List<Seg> segments(List<double[]> raw) {
        List<Seg> out = new ArrayList<Seg>();
        if (raw == null) return out;
        for (double[] r : raw) {
            if (((int) r[5] | 0xFF000000) == 0xFFFFFFFF) continue; // traço branco: invisível no papel
            double dx = Math.abs(r[2] - r[0]), dy = Math.abs(r[3] - r[1]);
            Seg s = new Seg();
            if (dy <= 0.8 && dx >= 3) {
                s.h = true;
                s.p = (r[1] + r[3]) / 2;
                s.a1 = Math.min(r[0], r[2]);
                s.a2 = Math.max(r[0], r[2]);
            } else if (dx <= 0.8 && dy >= 3) {
                s.p = (r[0] + r[2]) / 2;
                s.a1 = Math.min(r[1], r[3]);
                s.a2 = Math.max(r[1], r[3]);
            } else continue;
            s.w = r[4];
            s.color = (int) r[5];
            out.add(s);
        }
        // une segmentos colineares que se tocam
        Collections.sort(out, new Comparator<Seg>() {
            @Override
            public int compare(Seg a, Seg b) {
                if (a.h != b.h) return a.h ? -1 : 1;
                if (Math.abs(a.p - b.p) > 0.8) return Double.compare(a.p, b.p);
                return Double.compare(a.a1, b.a1);
            }
        });
        List<Seg> merged = new ArrayList<Seg>();
        for (Seg s : out) {
            Seg last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (last != null && last.h == s.h && Math.abs(last.p - s.p) <= 0.8 && s.a1 <= last.a2 + 1.5) {
                last.a2 = Math.max(last.a2, s.a2);
                last.w = Math.max(last.w, s.w);
            } else merged.add(s);
        }
        return merged;
    }

    private static boolean touches(Seg h, Seg v) {
        return v.p >= h.a1 - 2 && v.p <= h.a2 + 2 && h.p >= v.a1 - 2 && h.p <= v.a2 + 2;
    }

    // ================================================================== tabelas

    private static final class Grid {
        double[] xs, ys; // xs crescente, ys decrescente (topo primeiro)
        boolean[] virtX, virtY; // fronteiras vindas só de áreas preenchidas (sem traço)
        List<Seg> hs = new ArrayList<Seg>(), vs = new ArrayList<Seg>();
        Doc.Table table;
        double top, bottom; // distância do topo da página
        @SuppressWarnings("unchecked")
        List<PdfText.Line>[][] lines;
    }

    private static double[] snap(List<Double> v, boolean desc) {
        Collections.sort(v);
        List<Double> out = new ArrayList<Double>();
        for (double d : v) {
            if (!out.isEmpty() && d - out.get(out.size() - 1) < 2.5) continue;
            out.add(d);
        }
        double[] a = new double[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(desc ? out.size() - 1 - i : i);
        return a;
    }

    private static List<Grid> grids(List<Seg> segs, double pageW, double pageH, List<Seg> leftover) {
        List<Seg> hs = new ArrayList<Seg>(), vs = new ArrayList<Seg>();
        for (Seg s : segs) (s.h ? hs : vs).add(s);
        // agrupa traços que se cruzam (union-find simples)
        int n = segs.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;
        for (int i = 0; i < n; i++) {
            Seg a = segs.get(i);
            if (!a.h) continue;
            for (int j = 0; j < n; j++) {
                Seg b = segs.get(j);
                if (b.h || !touches(a, b)) continue;
                int ra = find(parent, i), rb = find(parent, j);
                if (ra != rb) parent[ra] = rb;
            }
        }
        List<Grid> out = new ArrayList<Grid>();
        boolean[] used = new boolean[n];
        for (int i = 0; i < n; i++) {
            if (used[i]) continue;
            int root = find(parent, i);
            Grid g = new Grid();
            List<Integer> members = new ArrayList<Integer>();
            for (int j = 0; j < n; j++) {
                if (find(parent, j) == root) {
                    used[j] = true;
                    members.add(j);
                    Seg s = segs.get(j);
                    (s.h ? g.hs : g.vs).add(s);
                }
            }
            if (g.hs.size() < 2 || g.vs.size() < 2) {
                for (int j : members) leftover.add(segs.get(j));
                continue;
            }
            List<Double> xv = new ArrayList<Double>(), yv = new ArrayList<Double>();
            for (Seg s : g.vs) xv.add(s.p);
            for (Seg s : g.hs) yv.add(s.p);
            g.xs = snap(xv, false);
            g.ys = snap(yv, true);
            double w = g.xs[g.xs.length - 1] - g.xs[0], h = g.ys[0] - g.ys[g.ys.length - 1];
            if (g.xs.length < 2 || g.ys.length < 2 || w < 20 || h < 8 || (w > pageW * 0.92 && h > pageH * 0.85)) {
                for (int j : members) leftover.add(segs.get(j));
                continue;
            }
            out.add(g);
        }
        return out;
    }

    private static int find(int[] p, int i) {
        while (p[i] != i) {
            p[i] = p[p[i]];
            i = p[i];
        }
        return i;
    }

    /** Acrescenta à grade as bordas das áreas preenchidas internas (linhas zebradas sem traço). */
    private static void addFillEdges(Grid g, List<double[]> fills) {
        int nx = g.xs.length, ny = g.ys.length;
        g.virtX = new boolean[nx];
        g.virtY = new boolean[ny];
        if (fills == null || fills.isEmpty()) return;
        double x0 = g.xs[0], x1 = g.xs[nx - 1], yb = g.ys[ny - 1], yt = g.ys[0];
        List<Double> xv = new ArrayList<Double>(), yv = new ArrayList<Double>();
        for (double v : g.xs) xv.add(v);
        for (double v : g.ys) yv.add(v);
        int added = 0;
        for (double[] f : fills) {
            if (f[0] < x0 - 2 || f[2] > x1 + 2 || f[1] < yb - 2 || f[3] > yt + 2) continue;
            if (f[2] - f[0] < 4 || f[3] - f[1] < 4) continue;
            xv.add(f[0]);
            xv.add(f[2]);
            yv.add(f[1]);
            yv.add(f[3]);
            added++;
        }
        if (added == 0) return;
        double[] oldX = g.xs, oldY = g.ys;
        g.xs = snapKeep(xv, oldX, false);
        g.ys = snapKeep(yv, oldY, true);
        g.virtX = new boolean[g.xs.length];
        g.virtY = new boolean[g.ys.length];
        for (int i = 0; i < g.xs.length; i++) g.virtX[i] = !near(oldX, g.xs[i]);
        for (int i = 0; i < g.ys.length; i++) g.virtY[i] = !near(oldY, g.ys[i]);
    }

    private static boolean near(double[] a, double v) {
        for (double d : a) if (Math.abs(d - v) <= 2) return true;
        return false;
    }

    /** Como snap, mas preferindo as coordenadas dos traços reais. */
    private static double[] snapKeep(List<Double> v, double[] real, boolean desc) {
        List<Double> all = new ArrayList<Double>();
        for (double d : real) all.add(d);
        for (double d : v) if (!near(real, d)) all.add(d);
        return snap(all, desc);
    }

    private static Seg hasV(Grid g, int c, double y) {
        for (Seg s : g.vs) if (Math.abs(s.p - g.xs[c]) <= 2 && y >= s.a1 - 1 && y <= s.a2 + 1) return s;
        return null;
    }

    private static Seg hasH(Grid g, int r, double x) {
        for (Seg s : g.hs) if (Math.abs(s.p - g.ys[r]) <= 2 && x >= s.a1 - 1 && x <= s.a2 + 1) return s;
        return null;
    }

    /** Monta a estrutura da tabela (mesclagens, bordas, sombreamento). */
    @SuppressWarnings("unchecked")
    private static void buildTable(Grid g, List<double[]> fills, List<PdfText.Line> lines) {
        int rows = g.ys.length - 1, cols = g.xs.length - 1;
        Doc.Table t = new Doc.Table();
        t.colW = new float[cols];
        t.rowH = new float[rows];
        for (int c = 0; c < cols; c++) t.colW[c] = (float) (g.xs[c + 1] - g.xs[c]);
        for (int r = 0; r < rows; r++) t.rowH[r] = (float) (g.ys[r] - g.ys[r + 1]);
        t.span = new int[rows][cols];
        t.vMerge = new int[rows][cols];
        t.fill = new int[rows][cols];
        t.vAlign = new int[rows][cols];
        t.bColor = new int[rows][cols][4];
        t.bWidth = new float[rows][cols][4];
        t.cells = new List[rows][cols];
        g.lines = new List[rows][cols];
        for (int r = 0; r < rows; r++) {
            double ym = (g.ys[r] + g.ys[r + 1]) / 2;
            int c = 0;
            while (c < cols) {
                int s = 1;
                while (c + s < cols && hasV(g, c + s, ym) == null && !g.virtX[c + s] && !textBoundary(g, lines, r, c + s)) s++;
                t.span[r][c] = s;
                c += s;
            }
        }
        for (int r = 1; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                int s = t.span[r][c];
                if (s == 0) continue;
                double xm = (g.xs[c] + g.xs[c + s]) / 2;
                int above = origin(t, r - 1, c);
                if (hasH(g, r, xm) == null && !g.virtY[r] && above >= 0 && t.span[above][c] == s) {
                    t.vMerge[r][c] = 2;
                    if (t.vMerge[above][c] == 0) t.vMerge[above][c] = 1;
                }
            }
        }
        for (int r = 0; r < rows; r++) {
            double ym = (g.ys[r] + g.ys[r + 1]) / 2;
            for (int c = 0; c < cols; c++) {
                int s = t.span[r][c];
                if (s == 0) continue;
                double xm = (g.xs[c] + g.xs[c + s]) / 2;
                Seg[] b = {hasH(g, r, xm), hasV(g, c, ym), hasH(g, r + 1, xm), hasV(g, c + s, ym)};
                for (int k = 0; k < 4; k++) {
                    if (b[k] != null) {
                        t.bColor[r][c][k] = b[k].color | 0xFF000000;
                        t.bWidth[r][c][k] = (float) b[k].w;
                    }
                }
                // sombreamento: o menor retângulo preenchido que contém o centro da célula
                double best = 1e18;
                if (fills != null) {
                    for (double[] f : fills) {
                        int col = (int) f[4] | 0xFF000000;
                        if (xm >= f[0] && xm <= f[2] && ym >= f[1] && ym <= f[3]) {
                            double area = (f[2] - f[0]) * (f[3] - f[1]);
                            if (area < best) {
                                best = area;
                                t.fill[r][c] = col == 0xFFFFFFFF ? 0 : col; // faixa branca = sem sombreamento
                            }
                        }
                    }
                }
            }
        }
        // linhas de texto (para outros formatos)
        for (int r = 0; r < rows; r++) {
            List<String> row = new ArrayList<String>();
            for (int c = 0; c < cols; c++) row.add("");
            t.rows.add(row);
        }
        g.table = t;
    }

    /**
     * Linhas sem traço vertical: há divisão de coluna se algum texto da linha
     * começa naquela coluna e nenhum texto atravessa a fronteira.
     */
    private static boolean textBoundary(Grid g, List<PdfText.Line> lines, int r, int k) {
        double top = g.ys[r], bot = g.ys[r + 1], xb = g.xs[k], xn = k + 1 < g.xs.length ? g.xs[k + 1] : xb;
        boolean starts = false;
        for (PdfText.Line ln : lines) {
            if (ln.y > top || ln.y < bot) continue;
            for (PdfText.Span sp : ln.spans) {
                if (sp.text.trim().isEmpty()) continue;
                if (sp.x < xb - 1 && sp.endX > xb + 1) return false;
                if (sp.x >= xb - 0.5 && sp.x < xn) starts = true;
            }
        }
        return starts;
    }

    /** Tabelas desenhadas só com células coloridas (sem linhas): retângulos preenchidos lado a lado. */
    private static List<Grid> fillGrids(List<double[]> fills, List<Grid> existing, double[] box) {
        List<Grid> out = new ArrayList<Grid>();
        if (fills == null || fills.size() < 4) return out;
        double pageArea = (box[2] - box[0]) * (box[3] - box[1]);
        List<double[]> fs = new ArrayList<double[]>();
        for (double[] f : fills) {
            int col = (int) f[4] | 0xFF000000;
            if (col == 0xFFFFFFFF) continue;
            double w = f[2] - f[0], h = f[3] - f[1];
            if (w < 6 || h < 6 || w * h > pageArea * 0.25) continue;
            boolean inside = false;
            for (Grid g : existing) {
                double cx = (f[0] + f[2]) / 2, cy = (f[1] + f[3]) / 2;
                if (cx >= g.xs[0] && cx <= g.xs[g.xs.length - 1] && cy <= g.ys[0] && cy >= g.ys[g.ys.length - 1]) inside = true;
            }
            if (!inside) fs.add(f);
        }
        int n = fs.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                double[] a = fs.get(i), b = fs.get(j);
                boolean touch = a[0] <= b[2] + 3 && b[0] <= a[2] + 3 && a[1] <= b[3] + 3 && b[1] <= a[3] + 3;
                if (touch) {
                    int ra = find(parent, i), rb = find(parent, j);
                    if (ra != rb) parent[ra] = rb;
                }
            }
        }
        boolean[] used = new boolean[n];
        for (int i = 0; i < n; i++) {
            if (used[i]) continue;
            int root = find(parent, i);
            List<Double> xv = new ArrayList<Double>(), yv = new ArrayList<Double>();
            int count = 0;
            for (int j = 0; j < n; j++) {
                if (find(parent, j) != root) continue;
                used[j] = true;
                double[] f = fs.get(j);
                xv.add(f[0]);
                xv.add(f[2]);
                yv.add(f[1]);
                yv.add(f[3]);
                count++;
            }
            if (count < 4) continue;
            Grid g = new Grid();
            g.xs = snap(xv, false);
            g.ys = snap(yv, true);
            // remove fronteiras duplas (as pequenas frestas brancas entre células)
            g.xs = dropGaps(g.xs, false);
            g.ys = dropGaps(g.ys, true);
            if (g.xs.length < 3 || g.ys.length < 3) continue;
            g.virtX = new boolean[g.xs.length];
            g.virtY = new boolean[g.ys.length];
            java.util.Arrays.fill(g.virtX, true);
            java.util.Arrays.fill(g.virtY, true);
            out.add(g);
        }
        return out;
    }

    /** Une fronteiras separadas por frestas finas (< 4 pt). */
    private static double[] dropGaps(double[] a, boolean desc) {
        List<Double> o = new ArrayList<Double>();
        for (int i = 0; i < a.length; i++) {
            if (!o.isEmpty() && Math.abs(a[i] - o.get(o.size() - 1)) < 4) {
                o.set(o.size() - 1, (o.get(o.size() - 1) + a[i]) / 2);
            } else o.add(a[i]);
        }
        double[] r = new double[o.size()];
        for (int i = 0; i < r.length; i++) r[i] = o.get(i);
        return r;
    }

    /** Uma tabela de verdade tem texto em boa parte das células. */
    private static boolean occupied(Grid g, List<PdfText.Line> lines) {
        int rows = g.ys.length - 1, cols = g.xs.length - 1;
        if (rows * cols <= 4) return true;
        boolean[][] hit = new boolean[rows][cols];
        int n = 0;
        for (PdfText.Line ln : lines) {
            int r = -1;
            for (int k = 0; k < rows; k++) if (ln.y <= g.ys[k] + 0.5 && ln.y > g.ys[k + 1]) r = k;
            if (r < 0) continue;
            for (PdfText.Span sp : ln.spans) {
                double mid = (sp.x + Math.max(sp.x, sp.endX)) / 2;
                for (int c = 0; c < cols; c++) {
                    if (mid >= g.xs[c] && mid < g.xs[c + 1] && !hit[r][c]) {
                        hit[r][c] = true;
                        n++;
                    }
                }
            }
        }
        // linhas sem divisões verticais contam pela linha inteira
        return n >= Math.max(2, rows * cols * 0.25) || n >= rows * 0.8 && cols <= 3;
    }

    /** Coluna/linha de origem da célula que cobre (r, c). */
    private static int origin(Doc.Table t, int r, int c) {
        while (r >= 0 && t.vMerge[r][originCol(t, r, c)] == 2) r--;
        return r;
    }

    private static int originCol(Doc.Table t, int r, int c) {
        while (c > 0 && t.span[r][c] == 0) c--;
        return c;
    }

    /** Distribui os trechos de texto que caem dentro da grade; devolve as linhas que sobram fora. */
    private static List<PdfText.Line> assign(Grid g, List<PdfText.Line> lines) {
        List<PdfText.Line> rest = new ArrayList<PdfText.Line>();
        double x0 = g.xs[0], x1 = g.xs[g.xs.length - 1], yTop = g.ys[0], yBot = g.ys[g.ys.length - 1];
        Doc.Table t = g.table;
        for (PdfText.Line ln : lines) {
            if (ln.y > yTop || ln.y < yBot || ln.endX < x0 || ln.x > x1) {
                rest.add(ln);
                continue;
            }
            int r = -1;
            for (int k = 0; k < g.ys.length - 1; k++) if (ln.y <= g.ys[k] + 0.5 && ln.y > g.ys[k + 1]) r = k;
            if (r < 0) {
                rest.add(ln);
                continue;
            }
            PdfText.Line outside = null;
            PdfText.Line[] parts = new PdfText.Line[g.xs.length - 1];
            for (PdfText.Span sp : ln.spans) {
                double mid = (sp.x + Math.max(sp.x, sp.endX)) / 2;
                int c = -1;
                for (int k = 0; k < g.xs.length - 1; k++) if (mid >= g.xs[k] && mid < g.xs[k + 1]) c = k;
                if (c < 0) {
                    if (outside == null) outside = sub(ln);
                    add(outside, sp);
                    continue;
                }
                int oc = originCol(t, r, c);
                int or = origin(t, r, oc);
                oc = originCol(t, or, oc);
                if (parts[oc] == null) {
                    parts[oc] = sub(ln);
                    if (g.lines[or][oc] == null) g.lines[or][oc] = new ArrayList<PdfText.Line>();
                    g.lines[or][oc].add(parts[oc]);
                }
                add(parts[oc], sp);
            }
            for (PdfText.Line p : parts) if (p != null) finish(p);
            if (outside != null) {
                finish(outside);
                rest.add(outside);
            }
        }
        return rest;
    }

    private static PdfText.Line sub(PdfText.Line ln) {
        PdfText.Line l = new PdfText.Line();
        l.y = ln.y;
        l.bold = ln.bold;
        l.x = 1e9;
        l.endX = -1e9;
        return l;
    }

    private static void add(PdfText.Line l, PdfText.Span sp) {
        l.spans.add(sp);
        l.x = Math.min(l.x, sp.x);
        l.endX = Math.max(l.endX, sp.endX);
        l.size = Math.max(l.size, sp.size);
    }

    private static void finish(PdfText.Line l) {
        if (!l.spans.isEmpty()) {
            PdfText.Span a = l.spans.get(0), b = l.spans.get(l.spans.size() - 1);
            a.text = a.text.replaceFirst("^\\s+", "");
            b.text = b.text.replaceFirst("\\s+$", "");
        }
        StringBuilder sb = new StringBuilder();
        int bold = 0, chars = 0;
        for (PdfText.Span s : l.spans) {
            sb.append(s.text);
            int n = s.text.trim().length();
            chars += n;
            if (s.bold) bold += n;
        }
        l.text = sb.toString();
        l.bold = chars > 0 && bold * 10 >= chars * 6;
    }

    // ================================================================== blocos

    private static final class Item {
        double top; // distância do topo da página
        List<PdfText.Line> lines;
        PdfText.Img img;
        Doc.Table table;
        double tableBottom;
        Grid grid;
        Seg rule;
    }

    /** Página sem traços vetoriais (compatibilidade). */
    public static List<Doc.Block> page(List<PdfText.Line> lines, List<PdfText.Img> imgs, double[] box, Geo g, double body) {
        return page(lines, imgs, null, null, box, g, body);
    }

    /**
     * Blocos de uma página. box = {x0, y0, x1, y1, rot}; body = tamanho de
     * fonte predominante do documento.
     */
    public static List<Doc.Block> page(List<PdfText.Line> lines, List<PdfText.Img> imgs, List<double[]> rawSegs,
                                       List<double[]> fills, double[] box, Geo g, double body) {
        return page(lines, imgs, rawSegs, fills, box, g, body, false);
    }

    /**
     * textOnly: o fundo da página (gráficos) já está numa imagem atrás; aqui
     * entram só textos e a estrutura das tabelas (sem bordas/sombreamento).
     */
    public static List<Doc.Block> page(List<PdfText.Line> lines, List<PdfText.Img> imgs, List<double[]> rawSegs,
                                       List<double[]> fills, double[] box, Geo g, double body, boolean textOnly) {
        if (textOnly) imgs = null;
        double pageTop = box[3], x0 = box[0];
        double L = x0 + g.mL, R = box[2] - g.mR;
        boolean rotated = box[4] != 0;
        if (rotated) {
            // páginas giradas: as coordenadas já vêm transformadas; usa o próprio texto como referência
            double minX = 1e9, maxX = -1e9, maxY = -1e9;
            for (PdfText.Line ln : lines) {
                minX = Math.min(minX, ln.x);
                maxX = Math.max(maxX, ln.endX);
                maxY = Math.max(maxY, ln.y + ln.size);
            }
            if (minX < 1e8) {
                L = minX;
                R = maxX;
                pageTop = maxY + g.mT;
            }
        }
        List<Item> items = new ArrayList<Item>();
        // ---- tabelas desenhadas com linhas
        List<Seg> leftover = new ArrayList<Seg>();
        List<Grid> grids = rotated ? new ArrayList<Grid>() : grids(segments(rawSegs), box[2] - box[0], box[3] - box[1], leftover);
        if (!rotated) grids.addAll(fillGrids(fills, grids, box));
        for (int gi = 0; gi < grids.size(); gi++) {
            Grid gr = grids.get(gi);
            if (!occupied(gr, lines)) {
                // grade sem texto (desenho listrado, moldura de imagem): não é tabela
                leftover.addAll(gr.hs);
                leftover.addAll(gr.vs);
                grids.remove(gi--);
                continue;
            }
            if (gr.virtX == null) addFillEdges(gr, fills);
            buildTable(gr, fills, lines);
            lines = assign(gr, lines);
            Item it = new Item();
            it.grid = gr;
            it.table = gr.table;
            it.top = pageTop - gr.ys[0];
            it.tableBottom = pageTop - gr.ys[gr.ys.length - 1];
            items.add(it);
        }
        // ---- sublinhados e realces desenhados como traços/áreas sob o texto
        decorate(lines, leftover, fills, grids);
        // ---- linhas horizontais soltas (fios, sublinhados de cabeçalho)
        for (Seg s : textOnly ? new ArrayList<Seg>() : leftover) {
            if (!s.h || s.a2 - s.a1 < (R - L) * 0.25) continue;
            Item it = new Item();
            it.rule = s;
            it.top = pageTop - s.p;
            items.add(it);
        }
        // ---- agrupa linhas em parágrafos e tabelas de texto alinhado
        items.addAll(groupLines(lines, L, R, body, pageTop, true));
        // ---- imagens
        if (imgs != null) {
            for (PdfText.Img im : imgs) {
                if (im.data == null) continue;
                Item it = new Item();
                it.img = im;
                it.top = pageTop - (im.y + im.h);
                items.add(it);
            }
        }
        Collections.sort(items, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                return Double.compare(a.top, b.top);
            }
        });
        // ---- converte em blocos com espaçamentos exatos
        List<Doc.Block> out = new ArrayList<Doc.Block>();
        double cursor = g.mT; // fim do bloco anterior, medido do topo da página
        for (Item it : items) {
            if (it.grid != null) {
                Doc.Table t = it.table;
                fillCells(it.grid, pageTop, body);
                if (textOnly) {
                    // bordas e cores já aparecem na imagem de fundo
                    for (int r = 0; r < t.rowH.length; r++) {
                        for (int c = 0; c < t.colW.length; c++) {
                            t.fill[r][c] = 0;
                            java.util.Arrays.fill(t.bColor[r][c], 0);
                        }
                    }
                }
                t.spaceBefore = (float) Math.max(0, it.top - cursor);
                t.indent = (float) (it.grid.xs[0] - L);
                out.add(t);
                cursor = Math.max(cursor, it.tableBottom);
                continue;
            }
            if (it.table != null) {
                it.table.trim();
                if (!it.table.rows.isEmpty()) {
                    if (it.top - cursor > 4) out.add(spacer(it.top - cursor));
                    out.add(it.table);
                }
                cursor = Math.max(cursor, it.tableBottom);
                continue;
            }
            if (it.rule != null) {
                Seg s = it.rule;
                Doc.Para p = new Doc.Para();
                p.explicit = true;
                p.lineSpacing = 1;
                Doc.Run r = new Doc.Run("");
                r.size = 1;
                p.runs.add(r);
                double h = 1.17;
                p.spaceBefore = (float) Math.max(0, it.top - cursor - h);
                p.marL = (float) Math.max(0, s.a1 - L);
                p.marR = (float) Math.max(0, R - s.a2);
                p.borderBottom = s.color | 0xFF000000;
                p.borderWidth = (float) s.w;
                if (out.isEmpty() || onlyFloats(out)) {
                    if (p.spaceBefore > 0.5f) out.add(spacer(p.spaceBefore));
                    p.spaceBefore = 0;
                }
                out.add(p);
                cursor = Math.max(cursor, it.top + s.w);
                continue;
            }
            if (it.img != null) {
                PdfText.Img im = it.img;
                Doc.Image img = Util.image(im.data);
                if (img == null) continue;
                // imagem flutuante na posição exata: não ocupa espaço no fluxo do texto
                img.explicit = true;
                img.floating = true;
                img.widthPt = (float) im.w;
                img.heightPt = (float) im.h;
                img.absX = (float) (im.x - x0);
                img.absY = (float) (pageTop - (im.y + im.h));
                img.behind = true; // nunca cobre o texto
                out.add(img);
                continue;
            }
            Doc.Para p = paragraph(it.lines, L, R, body);
            cursor = place(p, it.lines, pageTop, cursor);
            if (onlyFloats(out)) {
                // primeiro parágrafo da página: o espaço antes vira um espaçador de altura exata
                if (p.spaceBefore > 0.5f) out.add(spacer(p.spaceBefore));
                p.spaceBefore = 0;
            }
            out.add(p);
        }
        return out;
    }

    /** Marca trechos sublinhados (traço logo abaixo da linha de base) e realçados (área preenchida atrás). */
    private static void decorate(List<PdfText.Line> lines, List<Seg> leftover, List<double[]> fills, List<Grid> grids) {
        for (PdfText.Line ln : lines) {
            for (PdfText.Span sp : ln.spans) {
                if (sp.text.trim().isEmpty()) continue;
                double x0 = sp.x, x1 = Math.max(sp.x, sp.endX);
                for (int i = 0; i < leftover.size(); i++) {
                    Seg s = leftover.get(i);
                    if (!s.h) continue;
                    double below = ln.y - s.p;
                    if (below < -0.5 || below > sp.size * 0.35) continue;
                    if (s.a1 > x1 - 1 || s.a2 < x0 + 1) continue;
                    if (s.a2 - s.a1 > (x1 - x0) * 3 + 20) continue; // fio longo, não sublinhado
                    sp.underline = true;
                    leftover.remove(i);
                    i--;
                }
                if (fills == null) continue;
                for (double[] f : fills) {
                    int col = (int) f[4] | 0xFF000000;
                    if (col == 0xFFFFFFFF) continue;
                    double h = f[3] - f[1];
                    if (h > sp.size * 2.2 || h < sp.size * 0.6) continue; // só faixas da altura do texto
                    if (ln.y < f[1] - 1 || ln.y > f[3]) continue;
                    double cx = (x0 + x1) / 2;
                    if (cx < f[0] || cx > f[2]) continue;
                    boolean inTable = false;
                    for (Grid g : grids) {
                        if (cx >= g.xs[0] && cx <= g.xs[g.xs.length - 1] && ln.y <= g.ys[0] && ln.y >= g.ys[g.ys.length - 1]) inTable = true;
                    }
                    if (!inTable) sp.bg = col;
                }
            }
        }
    }

    private static boolean onlyFloats(List<Doc.Block> out) {
        for (Doc.Block b : out) if (!(b instanceof Doc.Image && ((Doc.Image) b).floating)) return false;
        return true;
    }

    /** Define o espaço antes do parágrafo e devolve o novo cursor (fim do parágrafo). */
    private static double place(Doc.Para p, List<PdfText.Line> lines, double pageTop, double cursor) {
        PdfText.Line first = lines.get(0), last = lines.get(lines.size() - 1);
        double lineH = first.size * single(font(first)) * p.lineSpacing;
        double firstTop = pageTop - first.y - asc(lineH);
        p.spaceBefore = (float) Math.max(0, firstTop - cursor);
        double lastH = last.size * single(font(last)) * p.lineSpacing;
        return Math.max(cursor, pageTop - last.y + (lastH - asc(lastH)));
    }

    /** Parágrafos de cada célula, posicionados a partir do topo da célula. */
    private static void fillCells(Grid g, double pageTop, double body) {
        Doc.Table t = g.table;
        int rows = t.rowH.length, cols = t.colW.length;
        // margem interna das células medida no próprio PDF
        double pad = 1e9;
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                List<PdfText.Line> ls = g.lines[r][c];
                if (ls == null) continue;
                for (PdfText.Line l : ls) pad = Math.min(pad, l.x - g.xs[c]);
            }
        }
        if (pad > 1e8) pad = 5.4;
        pad = clamp(pad, 1, 12);
        t.padL = t.padR = (float) pad;
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                List<PdfText.Line> ls = g.lines[r][c];
                if (ls == null || t.span[r][c] == 0) continue;
                Collections.sort(ls, new Comparator<PdfText.Line>() {
                    @Override
                    public int compare(PdfText.Line a, PdfText.Line b) {
                        return Double.compare(b.y, a.y);
                    }
                });
                int s = t.span[r][c];
                double L = g.xs[c] + pad, R = g.xs[c + s] - pad;
                int rEnd = r;
                while (rEnd + 1 < rows && t.vMerge[rEnd + 1][c] == 2) rEnd++;
                double cellTop = pageTop - g.ys[r], cellBottom = pageTop - g.ys[rEnd + 1];
                List<Item> its = groupLines(ls, L, R, body, pageTop, false);
                List<Doc.Para> ps = new ArrayList<Doc.Para>();
                double cursor = cellTop;
                double firstGap = -1, end = cellTop;
                for (Item it : its) {
                    if (it.lines == null) continue;
                    Doc.Para p = paragraph(it.lines, L, R, body, true);
                    double before = cursor;
                    cursor = place(p, it.lines, pageTop, cursor);
                    if (firstGap < 0) firstGap = p.spaceBefore + (before - cellTop);
                    end = cursor;
                    ps.add(p);
                }
                if (ps.isEmpty()) continue;
                double bottomGap = cellBottom - end;
                if (firstGap > 3 && Math.abs(firstGap - bottomGap) < Math.max(2.5, firstGap * 0.35)) {
                    // texto centralizado verticalmente na célula
                    t.vAlign[r][c] = 1;
                    ps.get(0).spaceBefore = 0;
                } else if (bottomGap < 2 && firstGap > 6) {
                    t.vAlign[r][c] = 2;
                    ps.get(0).spaceBefore = 0;
                }
                t.cells[r][c] = ps;
                StringBuilder sb = new StringBuilder();
                for (Doc.Para p : ps) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(p.text().trim());
                }
                t.rows.get(r).set(c, sb.toString());
            }
        }
        t.header = rows > 1 && t.fill[0][0] != 0 && t.fill[0][0] != (rows > 1 ? t.fill[1][0] : 0);
    }

    /** Agrupa linhas em parágrafos (e, se permitido, em tabelas de texto alinhado por espaços). */
    private static List<Item> groupLines(List<PdfText.Line> lines, double L, double R, double body, double pageTop, boolean textTables) {
        List<Item> items = new ArrayList<Item>();
        List<PdfText.Line> cur = null;
        Doc.Table table = null;
        Item tableItem = null;
        double pitch = 0;
        for (int i = 0; i < lines.size(); i++) {
            PdfText.Line ln = lines.get(i);
            if (ln.text == null || ln.text.trim().isEmpty() || ln.spans.isEmpty()) continue;
            String[] cells = ln.text.split(" {4,}");
            boolean tabular = textTables && cells.length >= 2 && (table != null
                    || (i + 1 < lines.size() && lines.get(i + 1).text.split(" {4,}").length >= 2));
            if (tabular) {
                cur = null;
                if (table == null) {
                    table = new Doc.Table();
                    table.header = ln.bold || ln.size > body * 1.05;
                    tableItem = new Item();
                    tableItem.table = table;
                    tableItem.top = pageTop - ln.y - asc(ln.size * single(font(ln)));
                    items.add(tableItem);
                }
                List<String> row = new ArrayList<String>();
                for (String c : cells) row.add(c.trim());
                table.rows.add(row);
                tableItem.tableBottom = pageTop - ln.y + ln.size * 0.35;
                continue;
            }
            table = null;
            boolean newPara = cur == null;
            if (!newPara) {
                PdfText.Line prev = cur.get(cur.size() - 1);
                PdfText.Line first = cur.get(0);
                double gap = prev.y - ln.y;
                double lead = Math.max(prev.size, ln.size) * 1.65;
                boolean sizeChange = Math.abs(ln.size - prev.size) > Math.max(1.0, body * 0.15);
                boolean bullet = ln.text.matches("^([•\\-–·▪◦●○■□*]|\\d{1,3}[.)]|[a-zA-Z][.)])\\s.*");
                boolean pitchChange = cur.size() >= 2 && Math.abs(gap - pitch) > pitch * 0.2;
                boolean prevCentered = isCentered(prev, L, R) && isCentered(first, L, R);
                double width = R - L;
                boolean prevShort = prevCentered
                        ? (prev.endX - prev.x) < width - Math.max(6 * prev.size, width * 0.15)
                        : prev.endX < R - Math.max(4 * prev.size, width * 0.12);
                boolean centerChange = isCentered(prev, L, R) != isCentered(ln, L, R)
                        && Math.abs(ln.x - first.x) > prev.size;
                boolean restIndent = cur.size() >= 2 && Math.abs(ln.x - cur.get(1).x) > prev.size;
                // quebra manual: a primeira palavra da próxima linha caberia na anterior
                boolean forced = !prevCentered && prev.endX + firstWordWidth(ln) + prev.size * 0.6 < R - prev.size * 0.3;
                if (forced && !prevShort) forced = true;
                if (gap > lead || gap < -body || sizeChange || bullet || prev.bold != ln.bold || pitchChange
                        || prevShort || centerChange || restIndent || forced) newPara = true;
                else if (cur.size() == 1) pitch = gap;
            }
            if (newPara) {
                cur = new ArrayList<PdfText.Line>();
                Item it = new Item();
                it.lines = cur;
                it.top = pageTop - ln.y - asc(ln.size * single(font(ln)));
                items.add(it);
                pitch = 0;
            }
            cur.add(ln);
        }
        return items;
    }

    /** Parágrafo vazio de altura exata (não é suprimido no topo da página como o espaço antes). */
    /** Largura estimada da primeira palavra de uma linha (pela média dos caracteres do trecho). */
    private static double firstWordWidth(PdfText.Line ln) {
        if (ln.spans.isEmpty()) return 0;
        PdfText.Span sp = ln.spans.get(0);
        String t = sp.text.trim();
        if (t.isEmpty()) return 0;
        double per = (Math.max(sp.endX, sp.x) - sp.x) / Math.max(1, sp.text.length());
        int sp0 = t.indexOf(' ');
        int len = sp0 < 0 ? t.length() : sp0;
        return per * len;
    }

    private static Doc.Para spacer(double h) {
        Doc.Para p = new Doc.Para();
        p.explicit = true;
        p.lineSpacing = 1;
        p.exactLine = (float) Math.max(1, h);
        Doc.Run r = new Doc.Run("");
        r.size = 1;
        p.runs.add(r);
        return p;
    }

    private static boolean isCentered(PdfText.Line ln, double L, double R) {
        double mid = (ln.x + ln.endX) / 2, c = (L + R) / 2;
        return Math.abs(mid - c) < Math.max(4, (R - L) * 0.025) && ln.x - L > ln.size * 1.5;
    }

    private static Doc.Para paragraph(List<PdfText.Line> lines, double L, double R, double body) {
        return paragraph(lines, L, R, body, false);
    }

    private static Doc.Para paragraph(List<PdfText.Line> lines, double L, double R, double body, boolean inCell) {
        PdfText.Line first = lines.get(0);
        int n = lines.size();
        // alinhamento (em células estreitas, 2 linhas não bastam para concluir que é justificado)
        boolean allCenter = true, allRight = true, justified = n >= (inCell ? 3 : 2);
        for (int i = 0; i < n; i++) {
            PdfText.Line ln = lines.get(i);
            if (!isCentered(ln, L, R)) allCenter = false;
            if (Math.abs(ln.endX - R) > Math.max(3, ln.size * 0.8) || ln.x - L < (R - L) * 0.25) allRight = false;
            if (i < n - 1 && Math.abs(ln.endX - R) > Math.max(3, ln.size * 1.0)) justified = false;
        }
        String text = joined(lines);
        double ratio = first.size / Math.max(1, body);
        Doc.Para p;
        if (ratio >= 1.25 && text.length() < 200) {
            p = new Doc.Heading(ratio >= 1.8 ? 1 : ratio >= 1.45 ? 2 : 3);
        } else p = new Doc.Para();
        p.explicit = true;
        p.align = allCenter ? Doc.ALIGN_CENTER : allRight ? Doc.ALIGN_RIGHT : justified ? Doc.ALIGN_JUSTIFY : Doc.ALIGN_LEFT;
        if (p.align == Doc.ALIGN_LEFT || p.align == Doc.ALIGN_JUSTIFY) {
            double rest = n >= 2 ? lines.get(1).x : first.x;
            for (int i = 2; i < n; i++) rest = Math.min(rest, lines.get(i).x);
            double marL = Math.max(0, rest - L);
            double ind = first.x - L - marL;
            if (Math.abs(ind) < 1.5) ind = 0;
            if (marL < 1.5) marL = 0;
            p.marL = (float) marL;
            p.indent = (float) ind;
            if (p.align == Doc.ALIGN_LEFT && n >= 2) {
                // parágrafo alinhado à esquerda que termina antes da margem: recuo à direita
                // para quebrar as linhas nos mesmos lugares do original
                double maxEnd = 0;
                for (PdfText.Line ln : lines) maxEnd = Math.max(maxEnd, ln.endX);
                double slack = R - maxEnd;
                if (slack > first.size * 1.5) p.marR = (float) (slack - first.size * 0.8);
            }
        }
        // marcador/número seguido de tabulação: recuo deslocado com o texto alinhado
        if ((p.align == Doc.ALIGN_LEFT || p.align == Doc.ALIGN_JUSTIFY) && first.spans.size() >= 2) {
            PdfText.Span b0 = first.spans.get(0), b1 = first.spans.get(1);
            String bt = b0.text.trim();
            if (b1.x - Math.max(b0.x, b0.endX) > first.size * 0.6 && bt.length() <= 4
                    && bt.matches("[•\\-–·▪◦●○■□*➢✓]|\\d{1,3}[.)]|[a-zA-Z][.)]")) {
                double textX = b1.x;
                boolean ok = true;
                for (int i = 1; i < n; i++) if (Math.abs(lines.get(i).x - textX) > first.size * 0.6) ok = false;
                if (ok && textX > first.x) {
                    p.marL = (float) Math.max(0, textX - L);
                    p.indent = (float) -(textX - first.x);
                    b0.text = bt;
                    b1.text = "\t" + b1.text.replaceFirst("^\\s+", "");
                }
            }
        }
        // entrelinha
        double sz = first.size;
        double sg = single(font(first));
        if (n >= 2) {
            double sum = 0;
            for (int i = 1; i < n; i++) sum += lines.get(i - 1).y - lines.get(i).y;
            double pitch = sum / (n - 1);
            p.lineSpacing = (float) clamp(pitch / (sz * sg), 0.75, 3);
            if (Math.abs(p.lineSpacing - 1) < 0.04) p.lineSpacing = 1;
        } else p.lineSpacing = 1;
        // textos lado a lado na mesma linha: tabulações nas posições exatas
        if (n == 1) {
            List<Float> tabs = new ArrayList<Float>();
            for (PdfText.Span sp : first.spans) {
                if (sp.text.startsWith("    ")) tabs.add((float) Math.max(0, sp.x - L));
            }
            if (!tabs.isEmpty()) {
                p.tabs = new float[tabs.size()];
                for (int i = 0; i < p.tabs.length; i++) p.tabs[i] = tabs.get(i);
                if (p.align != Doc.ALIGN_LEFT) {
                    // com colunas, a posição vem das tabulações (alinhado à esquerda a partir do 1º trecho)
                    p.align = Doc.ALIGN_LEFT;
                    p.marL = (float) Math.max(0, first.x - L);
                    p.indent = 0;
                }
            }
        }
        // trechos
        for (int i = 0; i < n; i++) {
            PdfText.Line ln = lines.get(i);
            List<PdfText.Span> spans = ln.spans;
            for (int k = 0; k < spans.size(); k++) {
                PdfText.Span s = spans.get(k);
                String t = s.text;
                if (k == spans.size() - 1 && i < n - 1) {
                    // emenda de linhas: hifenização some, senão um espaço
                    String next = lines.get(i + 1).text;
                    if (t.endsWith("-") && next.length() > 0 && Character.isLowerCase(next.charAt(0)))
                        t = t.substring(0, t.length() - 1);
                    else if (!t.endsWith(" ")) t = t + " ";
                }
                if (t.length() == 0) continue;
                Doc.Run r = new Doc.Run(t.replace("    ", "\t"));
                double size = s.size;
                if (s.vert != 0) size = Math.max(size, ln.size); // o Word reduz sozinho o sobrescrito
                r.size = (float) (Math.round(size * 2) / 2.0);
                r.vert = s.vert;
                r.bold = s.bold;
                r.italic = s.italic;
                r.font = s.font;
                r.color = s.color != 0 ? s.color : 0xFF000000;
                r.underline = s.underline;
                r.bg = s.bg;
                p.runs.add(r);
            }
        }
        if (p.runs.isEmpty()) p.runs.add(new Doc.Run(text));
        mergeRuns(p);
        return p;
    }

    private static void mergeRuns(Doc.Para p) {
        List<Doc.Run> merged = new ArrayList<Doc.Run>();
        for (Doc.Run r : p.runs) {
            if (!merged.isEmpty()) {
                Doc.Run last = merged.get(merged.size() - 1);
                if (last.bold == r.bold && last.italic == r.italic && last.underline == r.underline
                        && last.size == r.size && last.color == r.color && last.vert == r.vert && last.bg == r.bg
                        && (last.font == null ? r.font == null : last.font.equals(r.font))) {
                    last.text = last.text + r.text;
                    continue;
                }
            }
            merged.add(r);
        }
        p.runs.clear();
        p.runs.addAll(merged);
    }

    private static String joined(List<PdfText.Line> lines) {
        StringBuilder sb = new StringBuilder();
        for (PdfText.Line l : lines) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(l.text);
        }
        return sb.toString();
    }
}
