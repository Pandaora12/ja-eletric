package br.pdfleitor.core.cad;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Lista de desenho de uma planta: segmentos de reta agrupados por camada e
 * cor, áreas preenchidas e textos, já com blocos expandidos, cores e camadas
 * herdadas. Coordenadas em float relativas a (ox, oy) para manter precisão.
 */
public final class CadScene {

    /** Cor "de primeiro plano" (ACI 7): branca em fundo escuro, preta em fundo claro. */
    public static final int FG = 0x01000000;

    public double ox, oy;
    /** Enquadramento inicial (robusto a elementos perdidos longe) em coordenadas locais. */
    public float fitMinX, fitMinY, fitMaxX, fitMaxY;
    public final List<String> layerNames = new ArrayList<String>();
    public boolean[] layerOn;
    public final List<Batch> batches = new ArrayList<Batch>();
    public final List<Fill> fills = new ArrayList<Fill>();
    public final List<Label> texts = new ArrayList<Label>();
    public int entityCount;
    public boolean truncated;

    public static final class Batch {
        public int layer, color;
        public float[] segs = new float[256];
        public int n; // floats usados

        void add(float x1, float y1, float x2, float y2) {
            if (n + 4 > segs.length) segs = Arrays.copyOf(segs, segs.length * 2);
            segs[n++] = x1;
            segs[n++] = y1;
            segs[n++] = x2;
            segs[n++] = y2;
        }
    }

    public static final class Fill {
        public int layer, color, alpha = 255;
        public final List<float[]> loops = new ArrayList<float[]>();
    }

    public static final class Label {
        public int layer, color;
        public String text;
        public float x, y, h, rot, wf = 1, rectW, fitW;
        public boolean mirror, mtext;
        public int ha, va; // ha: 0 esq, 1 centro, 2 dir; va: 0 linha de base, 1 base, 2 meio, 3 topo
    }

    // ================================================================== construção

    private final Cad cad;
    private final Map<Object, Integer> layerIdx = new HashMap<Object, Integer>();
    private final Map<Long, Batch> batchMap = new HashMap<Long, Batch>();
    private long floats;
    /** Caixa da entidade de nível superior em desenho. */
    private float bx0, by0, bx1, by1;

    private void grow(float x, float y) {
        if (x < bx0) bx0 = x;
        if (x > bx1) bx1 = x;
        if (y < by0) by0 = y;
        if (y > by1) by1 = y;
    }
    private static final long MAX_FLOATS = 12000000L;

    private CadScene(Cad cad) {
        this.cad = cad;
    }

    public static CadScene build(Cad cad) {
        CadScene s = new CadScene(cad);
        List<Cad.Ent> root = !cad.model.isEmpty() ? cad.model : cad.paper;
        // origem: centro aproximado dos pontos de inserção/primeiros pontos
        double[] o = roughCenter(root);
        s.ox = o[0];
        s.oy = o[1];
        double[] m = {1, 0, 0, 1, -s.ox, -s.oy};
        List<float[]> boxes = new ArrayList<float[]>();
        for (Cad.Ent e : root) {
            s.bx0 = s.by0 = Float.MAX_VALUE;
            s.bx1 = s.by1 = -Float.MAX_VALUE;
            s.draw(e, m, -1, 7, 0, 0);
            if (s.bx1 >= s.bx0) boxes.add(new float[]{s.bx0, s.by0, s.bx1, s.by1});
        }
        s.fit(boxes);
        s.layerOn = new boolean[s.layerNames.size()];
        Arrays.fill(s.layerOn, true);
        return s;
    }

    private static double[] roughCenter(List<Cad.Ent> l) {
        List<Double> xs = new ArrayList<Double>(), ys = new ArrayList<Double>();
        for (Cad.Ent e : l) {
            double[] p = anchor(e);
            if (p != null && !Double.isNaN(p[0]) && !Double.isInfinite(p[0])) {
                xs.add(p[0]);
                ys.add(p[1]);
            }
        }
        if (xs.isEmpty()) return new double[]{0, 0};
        java.util.Collections.sort(xs);
        java.util.Collections.sort(ys);
        return new double[]{xs.get(xs.size() / 2), ys.get(ys.size() / 2)};
    }

    private static double[] anchor(Cad.Ent e) {
        if (e instanceof Cad.Line) return new double[]{((Cad.Line) e).x1, ((Cad.Line) e).y1};
        if (e instanceof Cad.Circle) return new double[]{((Cad.Circle) e).cx, ((Cad.Circle) e).cy};
        if (e instanceof Cad.Arc) return new double[]{((Cad.Arc) e).cx, ((Cad.Arc) e).cy};
        if (e instanceof Cad.Insert && !((Cad.Insert) e).dimension) return new double[]{((Cad.Insert) e).x, ((Cad.Insert) e).y};
        if (e instanceof Cad.Poly && ((Cad.Poly) e).xy.length >= 2) return new double[]{((Cad.Poly) e).xy[0], ((Cad.Poly) e).xy[1]};
        if (e instanceof Cad.Text) return new double[]{((Cad.Text) e).x, ((Cad.Text) e).y};
        return null;
    }

    private int layerIndex(Cad.Ent e, int inheritedLayer) {
        Cad.Layer l = cad.layerOf(e);
        if (l == null || (inheritedLayer >= 0 && "0".equals(l.name))) {
            if (inheritedLayer >= 0) return inheritedLayer;
            if (l == null) return idx("0", null);
        }
        return idx(l.name, l);
    }

    private int idx(String name, Cad.Layer l) {
        String key = name.toUpperCase();
        Integer i = layerIdx.get(key);
        if (i != null) return i;
        layerNames.add(name);
        layerIdx.put(key, layerNames.size() - 1);
        return layerNames.size() - 1;
    }

    private boolean layerHidden(Cad.Ent e) {
        Cad.Layer l = cad.layerOf(e);
        return l != null && (!l.on || l.frozen);
    }

    /** Cor ARGB efetiva. inherited = cor do bloco (para BYBLOCK). */
    private int colorOf(Cad.Ent e, int layer, int inheritedAci, int inheritedRgb) {
        if (e.color == -1 && e.rgb != 0) return 0xFF000000 | e.rgb;
        int c = e.color;
        if (c == 0) { // do bloco
            if (inheritedRgb != 0) return 0xFF000000 | inheritedRgb;
            c = inheritedAci;
        }
        if (c == 256 || c < 0) { // da camada
            Cad.Layer l = layerByIndex(layer);
            if (l != null) {
                if (l.rgb != 0) return 0xFF000000 | l.rgb;
                c = l.color;
            } else c = 7;
        }
        if (c == 7 || c == 0 || c == 256) return FG;
        return 0xFF000000 | Cad.aci(c);
    }

    private Cad.Layer layerByIndex(int i) {
        if (i < 0 || i >= layerNames.size()) return null;
        return cad.layersByName.get(layerNames.get(i).toUpperCase());
    }

    private Batch batch(int layer, int color) {
        long key = ((long) layer << 32) | (color & 0xFFFFFFFFL);
        Batch b = batchMap.get(key);
        if (b == null) {
            b = new Batch();
            b.layer = layer;
            b.color = color;
            batchMap.put(key, b);
            batches.add(b);
        }
        return b;
    }

    // ------------------------------------------------------------------ transformações

    private static double[] mul(double[] a, double[] b) {
        return new double[]{
                a[0] * b[0] + a[2] * b[1], a[1] * b[0] + a[3] * b[1],
                a[0] * b[2] + a[2] * b[3], a[1] * b[2] + a[3] * b[3],
                a[0] * b[4] + a[2] * b[5] + a[4], a[1] * b[4] + a[3] * b[5] + a[5]};
    }

    /** Matriz OCS → WCS (projetada no plano XY) pelo algoritmo do eixo arbitrário. */
    private static double[] ocs(Cad.Ent e) {
        double nx = e.nx, ny = e.ny, nz = e.nz;
        double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1e-12 || (Math.abs(nx) < 1e-9 && Math.abs(ny) < 1e-9 && nz > 0)) return null;
        nx /= len;
        ny /= len;
        nz /= len;
        double ax, ay, az;
        if (Math.abs(nx) < 1.0 / 64 && Math.abs(ny) < 1.0 / 64) {
            // Wy × N
            ax = nz;
            ay = 0;
            az = -nx;
        } else {
            // Wz × N
            ax = -ny;
            ay = nx;
            az = 0;
        }
        double al = Math.sqrt(ax * ax + ay * ay + az * az);
        ax /= al;
        ay /= al;
        az /= al;
        // Ay = N × Ax
        double bx = ny * az - nz * ay, by = nz * ax - nx * az;
        return new double[]{ax, ay, bx, by, 0, 0};
    }

    private static double[] withOcs(double[] m, Cad.Ent e) {
        double[] o = ocs(e);
        return o == null ? m : mul(m, o);
    }

    // ------------------------------------------------------------------ desenho

    private void draw(Cad.Ent e, double[] m, int inhLayer, int inhAci, int inhRgb, int depth) {
        if (e.invisible || truncated) return;
        if (depth == 0 && layerHidden(e)) return;
        if (depth > 0 && layerHidden(e)) {
            Cad.Layer l = cad.layerOf(e);
            if (l != null && !"0".equals(l.name)) return;
        }
        entityCount++;
        int layer = layerIndex(e, inhLayer);
        int color = colorOf(e, layer, inhAci, inhRgb);
        if (e instanceof Cad.Insert) {
            insert((Cad.Insert) e, m, layer, color, depth);
            return;
        }
        if (e instanceof Cad.Multi) {
            int rgb = color == FG ? 0 : (color & 0xFFFFFF);
            for (Cad.Ent k : ((Cad.Multi) e).parts) {
                k.layer = e.layer;
                k.layerName = e.layerName;
                draw(k, m, layer, 7, rgb, depth + 1);
            }
            return;
        }
        if (e instanceof Cad.Line) {
            Cad.Line l = (Cad.Line) e;
            seg(m, layer, color, l.x1, l.y1, l.x2, l.y2);
        } else if (e instanceof Cad.Circle) {
            Cad.Circle c = (Cad.Circle) e;
            List<Double> pts = new ArrayList<Double>();
            Curves.arcPoints(pts, c.cx, c.cy, c.r, c.r, 0, 0, Math.PI * 2, true);
            poly(withOcs(m, e), layer, color, toArray(pts), false);
        } else if (e instanceof Cad.Arc) {
            Cad.Arc a = (Cad.Arc) e;
            List<Double> pts = new ArrayList<Double>();
            Curves.arcPoints(pts, a.cx, a.cy, a.r, a.r, 0, a.a0, a.a1, true);
            poly(withOcs(m, e), layer, color, toArray(pts), false);
        } else if (e instanceof Cad.Ellipse) {
            Cad.Ellipse el = (Cad.Ellipse) e;
            double r = Math.hypot(el.mx, el.my);
            List<Double> pts = new ArrayList<Double>();
            double t0 = el.t0, t1 = el.t1;
            if (Math.abs(t1 - t0) < 1e-9) t1 = t0 + Math.PI * 2;
            Curves.arcPoints(pts, el.cx, el.cy, r, r * el.ratio, Math.atan2(el.my, el.mx), t0, t1, true);
            poly(m, layer, color, toArray(pts), false);
        } else if (e instanceof Cad.Poly) {
            Cad.Poly p = (Cad.Poly) e;
            double[] mm = p.wcs ? m : withOcs(m, e);
            double[] xy = p.bulge != null ? Curves.bulgePoly(p.xy, p.bulge, p.closed) : p.xy;
            boolean closed = p.closed && p.bulge == null;
            if (p.width > 0 && !p.wcs) wide(mm, layer, color, xy, closed, p.width);
            else poly(mm, layer, color, xy, closed);
        } else if (e instanceof Cad.Solid) {
            Cad.Solid s = (Cad.Solid) e;
            double[] mm = withOcs(m, e);
            Fill f = new Fill();
            f.layer = layer;
            f.color = color;
            double[] q = {s.xy[0], s.xy[1], s.xy[2], s.xy[3], s.xy[6], s.xy[7], s.xy[4], s.xy[5]};
            f.loops.add(transform(mm, q));
            for (int i = 0; i < 8; i += 2) grow(f.loops.get(0)[i], f.loops.get(0)[i + 1]);
            fills.add(f);
        } else if (e instanceof Cad.Hatch) {
            hatch((Cad.Hatch) e, withOcs(m, e), layer, color);
        } else if (e instanceof Cad.Text) {
            text((Cad.Text) e, m, layer, color);
        } else if (e instanceof Cad.Point) {
            Cad.Point p = (Cad.Point) e;
            double[] a = pt(m, p.x, p.y);
            float d = 0.0001f;
            batch(layer, color).add((float) a[0] - d, (float) a[1], (float) a[0] + d, (float) a[1]);
        }
    }

    private void insert(Cad.Insert in, double[] m, int layer, int color, int depth) {
        Cad.Block b = cad.blockOf(in);
        if (b != null && depth < 16 && !b.xref) {
            // filhos com cor "do bloco" herdam a cor efetiva do INSERT
            int rgb = color == FG ? 0 : (color & 0xFFFFFF);
            if (in.dimension) {
                for (Cad.Ent k : b.ents) draw(k, m, layer, 7, rgb, depth + 1);
            } else {
                int count = Math.min(in.cols * in.rows, 4000);
                for (int r = 0; r < in.rows && count > 0; r++) {
                    for (int c = 0; c < in.cols && count-- > 0; c++) {
                        double cr = Math.cos(in.rot), sr = Math.sin(in.rot);
                        double ix = in.x + (c * in.colSp * cr - r * in.rowSp * sr);
                        double iy = in.y + (c * in.colSp * sr + r * in.rowSp * cr);
                        // ins + R·S·(p − base)
                        double[] t = {cr * in.sx, sr * in.sx, -sr * in.sy, cr * in.sy, 0, 0};
                        double bx = b.bx, by = b.by;
                        t[4] = ix - (t[0] * bx + t[2] * by);
                        t[5] = iy - (t[1] * bx + t[3] * by);
                        double[] mm = mul(withOcs(m, in), t);
                        for (Cad.Ent k : b.ents) draw(k, mm, layer, 7, rgb, depth + 1);
                    }
                }
            }
        }
        // atributos: já estão na posição final (no sistema de quem contém o INSERT)
        for (Cad.Ent a : in.attribs) draw(a, m, -1, 7, 0, depth == 0 ? 0 : depth);
    }

    private static double[] toArray(List<Double> l) {
        double[] r = new double[l.size()];
        for (int i = 0; i < r.length; i++) r[i] = l.get(i);
        return r;
    }

    private static double[] pt(double[] m, double x, double y) {
        return new double[]{m[0] * x + m[2] * y + m[4], m[1] * x + m[3] * y + m[5]};
    }

    private static float[] transform(double[] m, double[] xy) {
        float[] out = new float[xy.length];
        for (int i = 0; i + 1 < xy.length; i += 2) {
            out[i] = (float) (m[0] * xy[i] + m[2] * xy[i + 1] + m[4]);
            out[i + 1] = (float) (m[1] * xy[i] + m[3] * xy[i + 1] + m[5]);
        }
        return out;
    }

    private void seg(double[] m, int layer, int color, double x1, double y1, double x2, double y2) {
        if (floats > MAX_FLOATS) {
            truncated = true;
            return;
        }
        double[] a = pt(m, x1, y1), b = pt(m, x2, y2);
        batch(layer, color).add((float) a[0], (float) a[1], (float) b[0], (float) b[1]);
        grow((float) a[0], (float) a[1]);
        grow((float) b[0], (float) b[1]);
        floats += 4;
    }

    private void poly(double[] m, int layer, int color, double[] xy, boolean closed) {
        int n = xy.length / 2;
        if (n < 2) return;
        if (floats > MAX_FLOATS) {
            truncated = true;
            return;
        }
        Batch b = batch(layer, color);
        float[] t = transform(m, xy);
        for (int i = 0; i + 1 < n; i++) b.add(t[i * 2], t[i * 2 + 1], t[i * 2 + 2], t[i * 2 + 3]);
        for (int i = 0; i < n; i++) grow(t[i * 2], t[i * 2 + 1]);
        if (closed && n > 2) b.add(t[(n - 1) * 2], t[(n - 1) * 2 + 1], t[0], t[1]);
        floats += n * 4L;
    }

    /** Polilinha com espessura: cada trecho vira um quadrilátero preenchido. */
    private void wide(double[] m, int layer, int color, double[] xy, boolean closed, double w) {
        int n = xy.length / 2;
        int segs = closed ? n : n - 1;
        Fill f = new Fill();
        f.layer = layer;
        f.color = color;
        double h = w / 2;
        for (int i = 0; i < segs; i++) {
            int j = (i + 1) % n;
            double x0 = xy[i * 2], y0 = xy[i * 2 + 1], x1 = xy[j * 2], y1 = xy[j * 2 + 1];
            double dx = x1 - x0, dy = y1 - y0, len = Math.hypot(dx, dy);
            if (len < 1e-12) continue;
            double nx = -dy / len * h, ny = dx / len * h;
            f.loops.add(transform(m, new double[]{x0 + nx, y0 + ny, x1 + nx, y1 + ny, x1 - nx, y1 - ny, x0 - nx, y0 - ny}));
        }
        if (!f.loops.isEmpty()) fills.add(f);
        poly(m, layer, color, xy, closed);
    }

    private void text(Cad.Text t, double[] m, int layer, int color) {
        if (t.text == null || t.text.trim().isEmpty()) return;
        double[] mm = t.mtext ? m : withOcs(m, t);
        Label l = new Label();
        l.layer = layer;
        l.color = color;
        l.text = t.text;
        l.mtext = t.mtext;
        double px = t.x, py = t.y;
        int ha = 0, va = 0;
        if (t.mtext) {
            int at = t.attach < 1 || t.attach > 9 ? 1 : t.attach;
            ha = (at - 1) % 3;
            va = at <= 3 ? 3 : at <= 6 ? 2 : 1;
        } else {
            ha = t.ha;
            va = t.va;
            if (ha == 3 || ha == 5) { // alinhado / ajustado entre os dois pontos
                double dx = t.ax - t.x, dy = t.ay - t.y;
                l.fitW = (float) Math.hypot(dx, dy);
                ha = 0;
                va = 0;
            } else if (ha == 4) { // meio
                ha = 1;
                va = 2;
                px = t.ax;
                py = t.ay;
            } else if (ha != 0 || va != 0) {
                px = t.ax;
                py = t.ay;
            }
        }
        double[] p = pt(mm, px, py);
        double cr = Math.cos(t.rot), sr = Math.sin(t.rot);
        // direção e altura transformadas
        double ux = mm[0] * cr + mm[2] * sr, uy = mm[1] * cr + mm[3] * sr;
        double vx = -mm[0] * sr + mm[2] * cr, vy = -mm[1] * sr + mm[3] * cr;
        double su = Math.hypot(ux, uy), sv = Math.hypot(vx, vy);
        double det = mm[0] * mm[3] - mm[1] * mm[2];
        l.x = (float) p[0];
        l.y = (float) p[1];
        l.rot = (float) Math.atan2(uy, ux);
        l.h = (float) (t.h * sv);
        l.wf = (float) (t.wf * (sv > 0 ? su / sv : 1));
        l.rectW = (float) (t.rectW * su);
        l.fitW *= su;
        l.mirror = det < 0;
        l.ha = ha;
        l.va = va;
        if (l.h > 0 && !Float.isNaN(l.x)) {
            texts.add(l);
            grow(l.x, l.y);
        }
    }

    // ------------------------------------------------------------------ hachuras

    private void hatch(Cad.Hatch h, double[] m, int layer, int color) {
        if (h.loops.isEmpty()) return;
        if (h.solid) {
            Fill f = new Fill();
            f.layer = layer;
            f.color = color;
            for (double[] loop : h.loops) f.loops.add(transform(m, loop));
            for (float[] lp : f.loops) for (int i = 0; i + 1 < lp.length; i += 2) grow(lp[i], lp[i + 1]);
            fills.add(f);
            return;
        }
        // linhas do padrão recortadas pelo contorno (par/ímpar), no sistema da hachura
        double minX = 1e300, minY = 1e300, maxX = -1e300, maxY = -1e300;
        for (double[] loop : h.loops) {
            for (int i = 0; i + 1 < loop.length; i += 2) {
                minX = Math.min(minX, loop[i]);
                maxX = Math.max(maxX, loop[i]);
                minY = Math.min(minY, loop[i + 1]);
                maxY = Math.max(maxY, loop[i + 1]);
            }
        }
        int budget = 60000;
        for (double[] pl : h.pattern) {
            double ang = pl[0], bx = pl[1], by = pl[2], ox = pl[3], oy = pl[4];
            double ux = Math.cos(ang), uy = Math.sin(ang), nx = -uy, ny = ux;
            double step = ox * nx + oy * ny; // distância entre linhas paralelas
            if (Math.abs(step) < 1e-9) continue;
            double d0 = bx * nx + by * ny;
            double lo = 1e300, hi = -1e300;
            double[][] corners = {{minX, minY}, {maxX, minY}, {minX, maxY}, {maxX, maxY}};
            for (double[] c : corners) {
                double d = c[0] * nx + c[1] * ny;
                lo = Math.min(lo, d);
                hi = Math.max(hi, d);
            }
            long k0 = (long) Math.floor((lo - d0) / step), k1 = (long) Math.ceil((hi - d0) / step);
            if (k0 > k1) {
                long t = k0;
                k0 = k1;
                k1 = t;
            }
            long count = k1 - k0 + 1;
            long stride = Math.max(1, count / 1500); // padrões muito densos: amostra
            int nd = pl.length - 5;
            double period = 0;
            for (int i = 0; i < nd; i++) period += Math.abs(pl[5 + i]);
            for (long k = k0; k <= k1 && budget > 0; k += stride) {
                double sx = bx + ox * k, sy = by + oy * k; // ponto de origem da linha k
                List<Double> ts = new ArrayList<Double>();
                for (double[] loop : h.loops) {
                    int n = loop.length / 2;
                    for (int i = 0; i < n; i++) {
                        int j = (i + 1) % n;
                        double ax = loop[i * 2], ay = loop[i * 2 + 1], cx = loop[j * 2], cy = loop[j * 2 + 1];
                        double da = (ax - sx) * nx + (ay - sy) * ny, dc = (cx - sx) * nx + (cy - sy) * ny;
                        if ((da > 0) == (dc > 0) || da == dc) continue;
                        double f = da / (da - dc);
                        double ix = ax + (cx - ax) * f, iy = ay + (cy - ay) * f;
                        ts.add((ix - sx) * ux + (iy - sy) * uy);
                    }
                }
                if (ts.size() < 2) continue;
                java.util.Collections.sort(ts);
                for (int i = 0; i + 1 < ts.size(); i += 2) {
                    double t0 = ts.get(i), t1 = ts.get(i + 1);
                    if (nd == 0 || period < 1e-12) {
                        seg(m, layer, color, sx + ux * t0, sy + uy * t0, sx + ux * t1, sy + uy * t1);
                        budget--;
                        continue;
                    }
                    double start = Math.floor(t0 / period) * period;
                    int guard = 0;
                    for (double base = start; base < t1 && guard < 4000; base += period) {
                        double pos = base;
                        for (int di = 0; di < nd && guard++ < 4000; di++) {
                            double len = pl[5 + di];
                            double a = pos, b = pos + Math.abs(len);
                            if (len >= 0) {
                                double s0 = Math.max(a, t0), s1 = Math.min(b == a ? a + period * 0.002 : b, t1);
                                if (s1 > s0) {
                                    seg(m, layer, color, sx + ux * s0, sy + uy * s0, sx + ux * s1, sy + uy * s1);
                                    budget--;
                                }
                            }
                            pos = b;
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ enquadramento

    /**
     * Enquadramento inicial: o "miolo" do desenho pelas entidades (cada uma
     * conta igual), ignorando elementos isolados muito distantes ou gigantes.
     */
    private void fit(List<float[]> boxes) {
        if (boxes.isEmpty()) {
            fitMinX = fitMinY = -1;
            fitMaxX = fitMaxY = 1;
            return;
        }
        int n = boxes.size();
        float[] cx = new float[n], cy = new float[n];
        for (int i = 0; i < n; i++) {
            float[] b = boxes.get(i);
            cx[i] = (b[0] + b[2]) / 2;
            cy[i] = (b[1] + b[3]) / 2;
        }
        float[] sx = cx.clone(), sy = cy.clone();
        Arrays.sort(sx);
        Arrays.sort(sy);
        float qx0 = sx[(int) (n * 0.05)], qx1 = sx[Math.max(0, Math.min(n - 1, (int) Math.ceil(n * 0.95) - 1))];
        float qy0 = sy[(int) (n * 0.05)], qy1 = sy[Math.max(0, Math.min(n - 1, (int) Math.ceil(n * 0.95) - 1))];
        float size = Math.max(Math.max(qx1 - qx0, qy1 - qy0), 1e-6f);
        float ex0 = qx0 - size, ex1 = qx1 + size, ey0 = qy0 - size, ey1 = qy1 + size;
        float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            float[] b = boxes.get(i);
            boolean near = cx[i] >= ex0 && cx[i] <= ex1 && cy[i] >= ey0 && cy[i] <= ey1;
            boolean huge = (b[2] - b[0]) > size * 20 || (b[3] - b[1]) > size * 20;
            if (!near || huge) continue;
            x0 = Math.min(x0, b[0]);
            y0 = Math.min(y0, b[1]);
            x1 = Math.max(x1, b[2]);
            y1 = Math.max(y1, b[3]);
        }
        if (x1 < x0) {
            x0 = qx0;
            x1 = qx1;
            y0 = qy0;
            y1 = qy1;
        }
        if (x1 - x0 < 1e-6) {
            x0 -= 1;
            x1 += 1;
        }
        if (y1 - y0 < 1e-6) {
            y0 -= 1;
            y1 += 1;
        }
        float mx = (x1 - x0) * 0.03f, my = (y1 - y0) * 0.03f;
        fitMinX = x0 - mx;
        fitMinY = y0 - my;
        fitMaxX = x1 + mx;
        fitMaxY = y1 + my;
    }
}
