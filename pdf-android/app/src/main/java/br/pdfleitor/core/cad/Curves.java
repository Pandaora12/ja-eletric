package br.pdfleitor.core.cad;

import java.util.List;

/** Aproximação de curvas (arcos, bulges, B-splines) por segmentos de reta. */
final class Curves {

    private Curves() {
    }

    /** Número de segmentos para um arco de ângulo a (rad). */
    static int steps(double a) {
        return Math.max(2, Math.min(256, (int) Math.ceil(Math.abs(a) / (Math.PI / 36))));
    }

    /** Pontos de um arco elíptico (rx, ry, rotação rot) de a0 até a1. */
    static void arcPoints(List<Double> out, double cx, double cy, double rx, double ry, double rot,
                          double a0, double a1, boolean ccw) {
        // ângulos sempre gravados no sentido anti-horário; no horário o arco real é o espelhado (-a0 → -a1)
        double sweep = a1 - a0;
        while (sweep <= 0) sweep += Math.PI * 2;
        if (sweep > Math.PI * 2 + 1e-9) sweep = Math.PI * 2;
        double start = ccw ? a0 : -a0, dir = ccw ? 1 : -1;
        int n = steps(sweep);
        double cr = Math.cos(rot), sr = Math.sin(rot);
        for (int i = 0; i <= n; i++) {
            double a = start + dir * sweep * i / n;
            double px = rx * Math.cos(a), py = ry * Math.sin(a);
            double x = cx + px * cr - py * sr, y = cy + px * sr + py * cr;
            int m = out.size();
            if (m >= 2 && Math.abs(out.get(m - 2) - x) < 1e-9 && Math.abs(out.get(m - 1) - y) < 1e-9) continue;
            out.add(x);
            out.add(y);
        }
    }

    /** Polilinha com bulges (arcos entre vértices). */
    static double[] bulgePoly(double[] xy, double[] bulge, boolean closed) {
        int n = xy.length / 2;
        if (n == 0) return xy;
        java.util.ArrayList<Double> out = new java.util.ArrayList<Double>(n * 2);
        int segs = closed ? n : n - 1;
        out.add(xy[0]);
        out.add(xy[1]);
        for (int i = 0; i < segs; i++) {
            int j = (i + 1) % n;
            double x0 = xy[i * 2], y0 = xy[i * 2 + 1], x1 = xy[j * 2], y1 = xy[j * 2 + 1];
            double b = bulge != null && i < bulge.length ? bulge[i] : 0;
            if (Math.abs(b) > 1e-9) {
                double dx = x1 - x0, dy = y1 - y0, chord = Math.hypot(dx, dy);
                if (chord > 1e-12) {
                    // bulge = tan(θ/4); centro à esquerda da corda quando b > 0 (anti-horário)
                    double theta = 4 * Math.atan(b);
                    double r = chord * (1 + b * b) / (4 * Math.abs(b));
                    double off = chord * (1 - b * b) / (4 * b);
                    double mx = (x0 + x1) / 2, my = (y0 + y1) / 2;
                    double nx = -dy / chord, ny = dx / chord;
                    double cx = mx + nx * off, cy = my + ny * off;
                    double a0 = Math.atan2(y0 - cy, x0 - cx);
                    int st = steps(theta);
                    for (int k = 1; k <= st; k++) {
                        double a = a0 + theta * k / st;
                        out.add(cx + r * Math.cos(a));
                        out.add(cy + r * Math.sin(a));
                    }
                    continue;
                }
            }
            out.add(x1);
            out.add(y1);
        }
        double[] r = new double[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    /** Avalia uma B-spline (NURBS se w != null) em pontos uniformes do parâmetro. */
    static double[] bspline(int p, double[] knots, double[] cx, double[] cy, double[] w) {
        int n = cx.length;
        if (n == 0) return new double[0];
        if (p < 1 || knots.length != n + p + 1) {
            double[] r = new double[n * 2];
            for (int i = 0; i < n; i++) {
                r[i * 2] = cx[i];
                r[i * 2 + 1] = cy[i];
            }
            return r;
        }
        double u0 = knots[p], u1 = knots[n];
        int samples = Math.min(2000, Math.max(16, n * 12));
        double[] out = new double[(samples + 1) * 2];
        double[] N = new double[p + 1], left = new double[p + 1], right = new double[p + 1];
        for (int s = 0; s <= samples; s++) {
            double u = u0 + (u1 - u0) * s / samples;
            int span = p;
            if (u >= u1) span = n - 1;
            else while (span < n - 1 && knots[span + 1] <= u) span++;
            // funções de base (Cox–de Boor)
            N[0] = 1;
            for (int j = 1; j <= p; j++) {
                left[j] = u - knots[span + 1 - j];
                right[j] = knots[span + j] - u;
                double saved = 0;
                for (int r = 0; r < j; r++) {
                    double den = right[r + 1] + left[j - r];
                    double t = den == 0 ? 0 : N[r] / den;
                    N[r] = saved + right[r + 1] * t;
                    saved = left[j - r] * t;
                }
                N[j] = saved;
            }
            double x = 0, y = 0, ws = 0;
            for (int j = 0; j <= p; j++) {
                int i = span - p + j;
                if (i < 0 || i >= n) continue;
                double wt = w != null ? w[i] : 1;
                x += N[j] * wt * cx[i];
                y += N[j] * wt * cy[i];
                ws += N[j] * wt;
            }
            if (ws != 0) {
                x /= ws;
                y /= ws;
            }
            out[s * 2] = x;
            out[s * 2 + 1] = y;
        }
        return out;
    }

    /** Curva suave passando pelos pontos (Catmull-Rom). */
    static double[] catmull(double[] xy) {
        int n = xy.length / 2;
        if (n < 3) return xy;
        int per = 8;
        double[] out = new double[((n - 1) * per + 1) * 2];
        int k = 0;
        for (int i = 0; i < n - 1; i++) {
            int i0 = Math.max(0, i - 1), i2 = i + 1, i3 = Math.min(n - 1, i + 2);
            for (int s = 0; s < per; s++) {
                double t = (double) s / per, t2 = t * t, t3 = t2 * t;
                for (int c = 0; c < 2; c++) {
                    double p0 = xy[i0 * 2 + c], p1 = xy[i * 2 + c], p2 = xy[i2 * 2 + c], p3 = xy[i3 * 2 + c];
                    out[k * 2 + c] = 0.5 * (2 * p1 + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (-p0 + 3 * p1 - 3 * p2 + p3) * t3);
                }
                k++;
            }
        }
        out[k * 2] = xy[(n - 1) * 2];
        out[k * 2 + 1] = xy[(n - 1) * 2 + 1];
        return out;
    }
}
