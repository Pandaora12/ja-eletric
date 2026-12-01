package br.pdfleitor.core.cad;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/** Leitor de DXF (texto ASCII) para o mesmo modelo de desenho do DWG. */
public final class DxfReader {

    private int[] codes;
    private String[] vals;
    private int n, p;
    private final Cad cad = new Cad();

    public static Cad read(byte[] data) throws Exception {
        return new DxfReader().parse(data);
    }

    private Cad parse(byte[] data) throws Exception {
        String s = decode(data);
        if (s.startsWith("AutoCAD Binary DXF")) throw new UnsupportedOperationException("DXF binário ainda não é suportado. Salve como DXF ASCII.");
        String[] lines = s.split("\r\n|\n|\r", -1);
        int m = lines.length / 2;
        codes = new int[m];
        vals = new String[m];
        for (int i = 0; i < m; i++) {
            try {
                codes[n] = Integer.parseInt(lines[i * 2].trim());
            } catch (NumberFormatException e) {
                continue;
            }
            vals[n++] = lines[i * 2 + 1];
        }
        cad.version = "DXF";
        while (p < n) {
            if (codes[p] == 0 && vals[p].trim().equals("SECTION")) {
                p++;
                String name = p < n && codes[p] == 2 ? vals[p].trim() : "";
                p++;
                if (name.equals("HEADER")) header();
                else if (name.equals("TABLES")) tables();
                else if (name.equals("BLOCKS")) blocks();
                else if (name.equals("ENTITIES")) entities(null);
                else skipSection();
            } else p++;
        }
        return cad;
    }

    private static String decode(byte[] d) {
        String u = new String(d, Charset.forName("UTF-8"));
        if (u.indexOf('�') >= 0) return new String(d, Charset.forName("windows-1252"));
        return u;
    }

    private boolean endSec() {
        return codes[p] == 0 && vals[p].trim().equals("ENDSEC");
    }

    private void skipSection() {
        while (p < n && !endSec()) p++;
    }

    private void header() {
        while (p < n && !endSec()) {
            if (codes[p] == 9 && vals[p].trim().equals("$ACADVER") && p + 1 < n) cad.version = vals[p + 1].trim();
            p++;
        }
    }

    private void tables() {
        while (p < n && !endSec()) {
            if (codes[p] == 0 && vals[p].trim().equals("LAYER")) {
                p++;
                Cad.Layer l = new Cad.Layer();
                while (p < n && codes[p] != 0) {
                    int c = codes[p];
                    String v = vals[p].trim();
                    if (c == 2) l.name = v;
                    else if (c == 62) {
                        int col = toInt(v);
                        if (col < 0) l.on = false;
                        l.color = Math.abs(col);
                    } else if (c == 420) l.rgb = 0xFF000000 | toInt(v);
                    else if (c == 70) l.frozen = (toInt(v) & 1) != 0;
                    p++;
                }
                cad.layersByName.put(l.name.toUpperCase(), l);
            } else p++;
        }
    }

    private void blocks() {
        while (p < n && !endSec()) {
            if (codes[p] == 0 && vals[p].trim().equals("BLOCK")) {
                p++;
                Cad.Block b = new Cad.Block();
                while (p < n && codes[p] != 0) {
                    int c = codes[p];
                    String v = vals[p].trim();
                    if (c == 2) b.name = v;
                    else if (c == 10) b.bx = toD(v);
                    else if (c == 20) b.by = toD(v);
                    else if (c == 70) b.xref = (toInt(v) & 4) != 0;
                    p++;
                }
                entities(b);
                cad.blocksByName.put(b.name.toUpperCase(), b);
            } else p++;
        }
    }

    /** Entidades até ENDSEC (ou ENDBLK se dentro de um bloco). */
    private void entities(Cad.Block block) {
        Cad.Poly openPoly = null;
        List<Double> polyPts = null, polyBulge = null;
        Cad.Insert openInsert = null;
        while (p < n) {
            if (codes[p] != 0) {
                p++;
                continue;
            }
            String type = vals[p].trim();
            if (type.equals("ENDSEC") || (block != null && type.equals("ENDBLK"))) {
                if (block != null) {
                    p++;
                    while (p < n && codes[p] != 0) p++;
                }
                return;
            }
            int start = ++p;
            while (p < n && codes[p] != 0) p++;
            int end = p;
            if (type.equals("VERTEX") && openPoly != null) {
                double x = 0, y = 0, b = 0;
                int fl = 0;
                for (int i = start; i < end; i++) {
                    if (codes[i] == 10) x = toD(vals[i]);
                    else if (codes[i] == 20) y = toD(vals[i]);
                    else if (codes[i] == 42) b = toD(vals[i]);
                    else if (codes[i] == 70) fl = toInt(vals[i].trim());
                }
                if ((fl & 128) == 0 && (fl & 16) == 0) {
                    polyPts.add(x);
                    polyPts.add(y);
                    polyBulge.add(b);
                }
                continue;
            }
            if (type.equals("ATTRIB") && openInsert != null) {
                Cad.Ent a = text(start, end, true);
                if (a != null) openInsert.attribs.add(a);
                continue;
            }
            if (type.equals("SEQEND")) {
                if (openPoly != null) {
                    openPoly.xy = new double[polyPts.size()];
                    for (int i = 0; i < polyPts.size(); i++) openPoly.xy[i] = polyPts.get(i);
                    boolean any = false;
                    double[] bl = new double[polyBulge.size()];
                    for (int i = 0; i < bl.length; i++) {
                        bl[i] = polyBulge.get(i);
                        if (bl[i] != 0) any = true;
                    }
                    openPoly.bulge = any ? bl : null;
                }
                openPoly = null;
                openInsert = null;
                continue;
            }
            openPoly = null;
            openInsert = null;
            Cad.Ent e = entity(type, start, end);
            if (e == null) continue;
            if (e instanceof Cad.Poly && type.equals("POLYLINE")) {
                openPoly = (Cad.Poly) e;
                polyPts = new ArrayList<Double>();
                polyBulge = new ArrayList<Double>();
            }
            if (e instanceof Cad.Insert && ((Cad.Insert) e).hasAttribs) openInsert = (Cad.Insert) e;
            if (block != null) block.ents.add(e);
            else if (e.entmode == 1) cad.paper.add(e);
            else cad.model.add(e);
        }
    }

    private static double toD(String s) {
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int toInt(String s) {
        try {
            return (int) Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return (int) toD(s);
        }
    }

    private void common(Cad.Ent e, int start, int end) {
        for (int i = start; i < end; i++) {
            int c = codes[i];
            String v = vals[i];
            if (c == 8) e.layerName = v.trim();
            else if (c == 62) e.color = toInt(v);
            else if (c == 420) {
                e.color = -1;
                e.rgb = 0xFF000000 | toInt(v);
            } else if (c == 60) e.invisible = toInt(v) == 1;
            else if (c == 67) e.entmode = toInt(v) == 1 ? 1 : 2;
            else if (c == 210) e.nx = toD(v);
            else if (c == 220) e.ny = toD(v);
            else if (c == 230) e.nz = toD(v);
        }
    }

    private double get(int start, int end, int code, double def) {
        for (int i = start; i < end; i++) if (codes[i] == code) return toD(vals[i]);
        return def;
    }

    private Cad.Ent entity(String type, int s, int e) {
        Cad.Ent r = null;
        if (type.equals("LINE")) {
            Cad.Line l = new Cad.Line();
            l.x1 = get(s, e, 10, 0);
            l.y1 = get(s, e, 20, 0);
            l.x2 = get(s, e, 11, 0);
            l.y2 = get(s, e, 21, 0);
            r = l;
        } else if (type.equals("CIRCLE")) {
            Cad.Circle c = new Cad.Circle();
            c.cx = get(s, e, 10, 0);
            c.cy = get(s, e, 20, 0);
            c.r = get(s, e, 40, 0);
            r = c;
        } else if (type.equals("ARC")) {
            Cad.Arc a = new Cad.Arc();
            a.cx = get(s, e, 10, 0);
            a.cy = get(s, e, 20, 0);
            a.r = get(s, e, 40, 0);
            a.a0 = Math.toRadians(get(s, e, 50, 0));
            a.a1 = Math.toRadians(get(s, e, 51, 360));
            r = a;
        } else if (type.equals("ELLIPSE")) {
            Cad.Ellipse el = new Cad.Ellipse();
            el.cx = get(s, e, 10, 0);
            el.cy = get(s, e, 20, 0);
            el.mx = get(s, e, 11, 1);
            el.my = get(s, e, 21, 0);
            el.ratio = get(s, e, 40, 1);
            el.t0 = get(s, e, 41, 0);
            el.t1 = get(s, e, 42, Math.PI * 2);
            r = el;
        } else if (type.equals("LWPOLYLINE")) {
            Cad.Poly pl = new Cad.Poly();
            List<Double> pts = new ArrayList<Double>(), bl = new ArrayList<Double>();
            boolean any = false;
            for (int i = s; i < e; i++) {
                int c = codes[i];
                if (c == 10) {
                    pts.add(toD(vals[i]));
                    bl.add(0.0);
                } else if (c == 20) pts.add(toD(vals[i]));
                else if (c == 42 && !bl.isEmpty()) {
                    double b = toD(vals[i]);
                    bl.set(bl.size() - 1, b);
                    if (b != 0) any = true;
                } else if (c == 70) pl.closed = (toInt(vals[i]) & 1) != 0;
                else if (c == 43) pl.width = toD(vals[i]);
                else if (c == 40 || c == 41) pl.width = Math.max(pl.width, toD(vals[i]));
            }
            pl.xy = new double[pts.size() - (pts.size() & 1)];
            for (int i = 0; i < pl.xy.length; i++) pl.xy[i] = pts.get(i);
            if (any) {
                pl.bulge = new double[bl.size()];
                for (int i = 0; i < bl.size(); i++) pl.bulge[i] = bl.get(i);
            }
            r = pl;
        } else if (type.equals("POLYLINE")) {
            int fl = (int) get(s, e, 70, 0);
            if ((fl & (16 | 64)) != 0) return null; // malhas
            Cad.Poly pl = new Cad.Poly();
            pl.closed = (fl & 1) != 0;
            pl.wcs = (fl & 8) != 0;
            pl.width = Math.max(get(s, e, 40, 0), get(s, e, 41, 0));
            r = pl;
        } else if (type.equals("TEXT")) {
            r = text(s, e, false);
            if (r == null) return null;
        } else if (type.equals("MTEXT")) {
            Cad.Text t = new Cad.Text();
            t.mtext = true;
            StringBuilder sb = new StringBuilder();
            String last = "";
            double dx = 1, dy = 0;
            boolean hasDir = false;
            for (int i = s; i < e; i++) {
                int c = codes[i];
                if (c == 3) sb.append(vals[i]);
                else if (c == 1) last = vals[i];
                else if (c == 10) t.x = toD(vals[i]);
                else if (c == 20) t.y = toD(vals[i]);
                else if (c == 40) t.h = toD(vals[i]);
                else if (c == 41) t.rectW = toD(vals[i]);
                else if (c == 71) t.attach = toInt(vals[i]);
                else if (c == 50) t.rot = Math.toRadians(toD(vals[i]));
                else if (c == 11) {
                    dx = toD(vals[i]);
                    hasDir = true;
                } else if (c == 21) dy = toD(vals[i]);
            }
            if (hasDir) t.rot = Math.atan2(dy, dx);
            t.text = Cad.plain(sb.append(last).toString(), true);
            r = t;
        } else if (type.equals("INSERT") || type.startsWith("DIMENSION") || type.equals("ACAD_TABLE")
                || type.equals("ARC_DIMENSION") || type.equals("LARGE_RADIAL_DIMENSION")) {
            Cad.Insert in = new Cad.Insert();
            in.blockName = "";
            for (int i = s; i < e; i++) if (codes[i] == 2) in.blockName = vals[i].trim();
            if (type.equals("INSERT") || type.equals("ACAD_TABLE")) {
                in.x = get(s, e, 10, 0);
                in.y = get(s, e, 20, 0);
                in.sx = get(s, e, 41, 1);
                in.sy = get(s, e, 42, 1);
                in.rot = Math.toRadians(get(s, e, 50, 0));
                in.cols = Math.max(1, (int) get(s, e, 70, 1));
                in.rows = Math.max(1, (int) get(s, e, 71, 1));
                in.colSp = get(s, e, 44, 0);
                in.rowSp = get(s, e, 45, 0);
                in.hasAttribs = get(s, e, 66, 0) == 1;
            } else in.dimension = true;
            r = in;
        } else if (type.equals("SOLID") || type.equals("TRACE")) {
            Cad.Solid so = new Cad.Solid();
            int[] cs = {10, 20, 11, 21, 12, 22, 13, 23};
            for (int k = 0; k < 8; k++) so.xy[k] = get(s, e, cs[k], 0);
            if (!has(s, e, 13)) {
                so.xy[6] = so.xy[4];
                so.xy[7] = so.xy[5];
            }
            r = so;
        } else if (type.equals("3DFACE")) {
            Cad.Poly pl = new Cad.Poly();
            pl.wcs = true;
            pl.closed = true;
            pl.xy = new double[]{get(s, e, 10, 0), get(s, e, 20, 0), get(s, e, 11, 0), get(s, e, 21, 0),
                    get(s, e, 12, 0), get(s, e, 22, 0), get(s, e, 13, 0), get(s, e, 23, 0)};
            r = pl;
        } else if (type.equals("POINT")) {
            Cad.Point pt = new Cad.Point();
            pt.x = get(s, e, 10, 0);
            pt.y = get(s, e, 20, 0);
            r = pt;
        } else if (type.equals("LEADER")) {
            Cad.Poly pl = new Cad.Poly();
            pl.wcs = true;
            List<Double> pts = new ArrayList<Double>();
            for (int i = s; i < e; i++) {
                if (codes[i] == 10) pts.add(toD(vals[i]));
                else if (codes[i] == 20) pts.add(toD(vals[i]));
            }
            pl.xy = new double[pts.size() - (pts.size() & 1)];
            for (int i = 0; i < pl.xy.length; i++) pl.xy[i] = pts.get(i);
            r = pl;
        } else if (type.equals("SPLINE")) {
            r = spline(s, e);
        } else if (type.equals("HATCH")) {
            r = hatch(s, e);
        }
        if (r != null) common(r, s, e);
        return r;
    }

    private boolean has(int s, int e, int code) {
        for (int i = s; i < e; i++) if (codes[i] == code) return true;
        return false;
    }

    private Cad.Text text(int s, int e, boolean attrib) {
        Cad.Text t = new Cad.Text();
        boolean hasAlign = false;
        for (int i = s; i < e; i++) {
            int c = codes[i];
            String v = vals[i];
            if (c == 1) t.text = Cad.plain(v, false);
            else if (c == 10) t.x = toD(v);
            else if (c == 20) t.y = toD(v);
            else if (c == 11) {
                t.ax = toD(v);
                hasAlign = true;
            } else if (c == 21) t.ay = toD(v);
            else if (c == 40) t.h = toD(v);
            else if (c == 41) t.wf = toD(v);
            else if (c == 50) t.rot = Math.toRadians(toD(v));
            else if (c == 72) t.ha = toInt(v);
            else if (c == (attrib ? 74 : 73)) t.va = toInt(v);
            else if (attrib && c == 70 && (toInt(v) & 1) != 0) return null;
        }
        if (!hasAlign) {
            t.ax = t.x;
            t.ay = t.y;
        }
        if (attrib) common(t, s, e);
        return t;
    }

    private Cad.Poly spline(int s, int e) {
        int deg = 3;
        boolean closed = false;
        List<Double> knots = new ArrayList<Double>(), cx = new ArrayList<Double>(), cy = new ArrayList<Double>(),
                w = new ArrayList<Double>(), fx = new ArrayList<Double>(), fy = new ArrayList<Double>();
        for (int i = s; i < e; i++) {
            int c = codes[i];
            String v = vals[i];
            if (c == 70) closed = (toInt(v) & 1) != 0;
            else if (c == 71) deg = toInt(v);
            else if (c == 40) knots.add(toD(v));
            else if (c == 41) w.add(toD(v));
            else if (c == 10) cx.add(toD(v));
            else if (c == 20) cy.add(toD(v));
            else if (c == 11) fx.add(toD(v));
            else if (c == 21) fy.add(toD(v));
        }
        Cad.Poly pl = new Cad.Poly();
        pl.wcs = true;
        if (!cx.isEmpty() && cx.size() == cy.size()) {
            double[] k = arr(knots), x = arr(cx), y = arr(cy), ww = w.size() == cx.size() ? arr(w) : null;
            pl.xy = Curves.bspline(deg, k, x, y, ww);
        } else if (fx.size() >= 2 && fx.size() == fy.size()) {
            double[] xy = new double[fx.size() * 2];
            for (int i = 0; i < fx.size(); i++) {
                xy[i * 2] = fx.get(i);
                xy[i * 2 + 1] = fy.get(i);
            }
            pl.xy = Curves.catmull(xy);
        } else return null;
        pl.closed = closed;
        return pl;
    }

    private static double[] arr(List<Double> l) {
        double[] r = new double[l.size()];
        for (int i = 0; i < r.length; i++) r[i] = l.get(i);
        return r;
    }

    // ------------------------------------------------------------------ hachura (leitura sequencial)

    private int hp, he;

    private boolean at(int code) {
        return hp < he && codes[hp] == code;
    }

    private double num() {
        return toD(vals[hp++]);
    }

    /** Avança até o próximo código pedido (sem passar de he). */
    private boolean seek(int code) {
        while (hp < he && codes[hp] != code) hp++;
        return hp < he;
    }

    private Cad.Hatch hatch(int s, int e) {
        Cad.Hatch h = new Cad.Hatch();
        hp = s;
        he = e;
        h.solid = get(s, e, 70, 0) == 1;
        if (!seek(91)) return h;
        int np = (int) num();
        for (int pi = 0; pi < np; pi++) {
            if (!seek(92)) break;
            int flag = (int) num();
            List<Double> pts = new ArrayList<Double>();
            if ((flag & 2) != 0) {
                boolean bulges = false;
                if (at(72)) bulges = num() != 0;
                if (at(73)) num();
                if (!seek(93)) break;
                int nv = (int) num();
                double[] xy = new double[nv * 2], bl = new double[nv];
                for (int k = 0; k < nv; k++) {
                    if (!seek(10)) break;
                    xy[k * 2] = num();
                    if (at(20)) xy[k * 2 + 1] = num();
                    if (bulges && at(42)) bl[k] = num();
                }
                double[] f = Curves.bulgePoly(xy, bulges ? bl : null, true);
                for (double v : f) pts.add(v);
            } else {
                if (!seek(93)) break;
                int ns = (int) num();
                for (int k = 0; k < ns; k++) {
                    if (!seek(72)) break;
                    int t = (int) num();
                    if (t == 1) {
                        double x1 = val(10), y1 = val(20), x2 = val(11), y2 = val(21);
                        pts.add(x1);
                        pts.add(y1);
                        pts.add(x2);
                        pts.add(y2);
                    } else if (t == 2) {
                        double cx = val(10), cy = val(20), r = val(40), a0 = Math.toRadians(val(50)), a1 = Math.toRadians(val(51));
                        boolean ccw = val(73) != 0;
                        Curves.arcPoints(pts, cx, cy, r, r, 0, a0, a1, ccw);
                    } else if (t == 3) {
                        double cx = val(10), cy = val(20), ex = val(11), ey = val(21), ratio = val(40);
                        double a0 = Math.toRadians(val(50)), a1 = Math.toRadians(val(51));
                        boolean ccw = val(73) != 0;
                        double r = Math.hypot(ex, ey);
                        Curves.arcPoints(pts, cx, cy, r, r * ratio, Math.atan2(ey, ex), a0, a1, ccw);
                    } else if (t == 4) {
                        int deg = (int) val(94);
                        if (at(73)) num();
                        if (at(74)) num();
                        int nk = (int) val(95), nc = (int) val(96);
                        double[] knots = new double[Math.max(0, nk)];
                        for (int q = 0; q < nk; q++) knots[q] = val(40);
                        double[] cx = new double[Math.max(0, nc)], cy = new double[Math.max(0, nc)];
                        for (int q = 0; q < nc; q++) {
                            cx[q] = val(10);
                            cy[q] = val(20);
                        }
                        double[] xy = Curves.bspline(deg, knots, cx, cy, null);
                        for (double v : xy) pts.add(v);
                    }
                }
            }
            double[] loop = arr(pts);
            if (loop.length >= 6) h.loops.add(loop);
        }
        if (!h.solid && seek(78)) {
            int nl = (int) num();
            for (int i = 0; i < nl; i++) {
                if (!seek(53)) break;
                double ang = Math.toRadians(num());
                double x0 = val(43), y0 = val(44), dx = val(45), dy = val(46);
                int nd = at(79) ? (int) num() : 0;
                double[] line = new double[5 + Math.min(64, Math.max(0, nd))];
                line[0] = ang;
                line[1] = x0;
                line[2] = y0;
                line[3] = dx;
                line[4] = dy;
                for (int k = 0; k < nd; k++) {
                    double v = at(49) ? num() : 0;
                    if (k < 64) line[5 + k] = v;
                }
                h.pattern.add(line);
            }
        }
        return h;
    }

    /** Lê o valor do código esperado na posição atual (ou o próximo com esse código). */
    private double val(int code) {
        if (!at(code)) {
            int save = hp;
            // procura logo à frente (até 3 pares), sem atravessar outra aresta
            for (int i = 0; i < 3 && hp < he; i++) {
                hp++;
                if (at(code)) return num();
            }
            hp = save;
            return 0;
        }
        return num();
    }
}
