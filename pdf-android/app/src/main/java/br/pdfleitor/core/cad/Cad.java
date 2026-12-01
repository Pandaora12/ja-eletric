package br.pdfleitor.core.cad;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Modelo de um desenho CAD (DWG/DXF) já decodificado: entidades em 2D,
 * camadas, blocos. Coordenadas em unidades do desenho (WCS).
 */
public class Cad {

    public String version = "";
    public final List<Ent> model = new ArrayList<Ent>();
    public final List<Ent> paper = new ArrayList<Ent>();
    /** Blocos por handle (DWG) ou por nome em maiúsculas (DXF). */
    public final Map<Long, Block> blocks = new HashMap<Long, Block>();
    public final Map<String, Block> blocksByName = new HashMap<String, Block>();
    public final Map<Long, Layer> layers = new HashMap<Long, Layer>();
    public final Map<String, Layer> layersByName = new HashMap<String, Layer>();
    /** Entidades que pertencem a outra (atributos de um INSERT, vértices de POLYLINE). */
    public final Map<Long, List<Ent>> owned = new HashMap<Long, List<Ent>>();
    public int skipped;

    // ------------------------------------------------------------------ tabelas

    public static class Layer {
        public String name = "0";
        public int color = 7; // ACI
        public int rgb;       // 0 = usar ACI
        public boolean on = true, frozen;
        /** Visível pelo usuário (painel de camadas). */
        public boolean shown = true;
    }

    public static class Block {
        public String name = "";
        public double bx, by;
        public long handle;
        public boolean xref;
        public final List<Ent> ents = new ArrayList<Ent>();
    }

    public Layer layerOf(Ent e) {
        Layer l = e.layer != 0 ? layers.get(e.layer) : null;
        if (l == null && e.layerName != null) l = layersByName.get(e.layerName.toUpperCase());
        return l;
    }

    public Block blockOf(Insert i) {
        Block b = i.block != 0 ? blocks.get(i.block) : null;
        if (b == null && i.blockName != null) b = blocksByName.get(i.blockName.toUpperCase());
        return b;
    }

    // ------------------------------------------------------------------ entidades

    public abstract static class Ent {
        public long handle, owner, layer, next;
        public String layerName;
        public int entmode = 2;
        /** ACI: 256 = da camada, 0 = do bloco, 1..255 cor; -1 = rgb. */
        public int color = 256;
        public int rgb;
        public boolean invisible;
        /** Normal (extrusão) do sistema de coordenadas do objeto. */
        public double nx, ny, nz = 1;
    }

    public static final class Line extends Ent {
        public double x1, y1, x2, y2;
    }

    public static final class Circle extends Ent {
        public double cx, cy, r;
    }

    public static final class Arc extends Ent {
        public double cx, cy, r, a0, a1; // radianos, sentido anti-horário em OCS
    }

    public static final class Ellipse extends Ent {
        public double cx, cy, mx, my, ratio = 1, t0, t1 = Math.PI * 2;
    }

    /** Polilinha 2D (LWPOLYLINE, POLYLINE 2D/3D, LEADER, SPLINE já aproximada). */
    public static final class Poly extends Ent {
        public double[] xy = new double[0];
        public double[] bulge; // pode ser null
        public boolean closed;
        public double width;
        /** Pontos em WCS (sem OCS), ex.: polilinha 3D, spline. */
        public boolean wcs;
    }

    public static final class Solid extends Ent {
        public double[] xy = new double[8];
    }

    public static final class Point extends Ent {
        public double x, y;
    }

    public static final class Text extends Ent {
        public double x, y, ax, ay, h = 2.5, rot, wf = 1, rectW;
        public int ha, va, attach; // TEXT: alinhamentos; MTEXT: anexo 1..9
        public boolean mtext;
        public String text = "";
    }

    public static final class Insert extends Ent {
        public long block;
        public String blockName;
        public double x, y, sx = 1, sy = 1, rot;
        public int cols = 1, rows = 1;
        public double colSp, rowSp;
        public boolean hasAttribs;
        public final List<Long> attribHandles = new ArrayList<Long>();
        public final List<Ent> attribs = new ArrayList<Ent>();
        /** Cota: o bloco anônimo é desenhado no próprio sistema do desenho. */
        public boolean dimension;
    }

    /** Entidade composta (ex.: MULTILEADER = linhas + seta + texto). */
    public static final class Multi extends Ent {
        public final List<Ent> parts = new ArrayList<Ent>();
    }

    public static final class Hatch extends Ent {
        public final List<double[]> loops = new ArrayList<double[]>(); // polígonos fechados (OCS)
        public boolean solid;
        /** Linhas do padrão: {ângulo, x0, y0, dx, dy, traços...}. */
        public final List<double[]> pattern = new ArrayList<double[]>();
    }

    public void add(Ent e) {
        if (e.entmode == 2) model.add(e);
        else if (e.entmode == 1) paper.add(e);
        else {
            List<Ent> l = owned.get(e.owner);
            if (l == null) {
                l = new ArrayList<Ent>();
                owned.put(e.owner, l);
            }
            l.add(e);
        }
    }

    // ------------------------------------------------------------------ cores

    private static final int[] ACI = new int[256];

    static {
        int[] base = {0x000000, 0xFF0000, 0xFFFF00, 0x00FF00, 0x00FFFF, 0x0000FF, 0xFF00FF, 0xFFFFFF, 0x808080, 0xC0C0C0};
        for (int i = 0; i < 10; i++) ACI[i] = base[i];
        int[] v = {255, 204, 153, 127, 76};
        for (int i = 10; i < 250; i++) {
            int h = (i - 10) / 10 * 15, j = (i - 10) % 10;
            double[] c = hue(h);
            int val = v[j / 2];
            boolean pastel = (j & 1) == 1;
            int r = (int) Math.floor(val * (pastel ? 0.5 + 0.5 * c[0] : c[0]));
            int g = (int) Math.floor(val * (pastel ? 0.5 + 0.5 * c[1] : c[1]));
            int b = (int) Math.floor(val * (pastel ? 0.5 + 0.5 * c[2] : c[2]));
            ACI[i] = (r << 16) | (g << 8) | b;
        }
        int[] grays = {0x333333, 0x505050, 0x696969, 0x828282, 0xBEBEBE, 0xFFFFFF};
        for (int i = 0; i < 6; i++) ACI[250 + i] = grays[i];
    }

    private static double[] hue(double h) {
        if (h < 60) return new double[]{1, h / 60, 0};
        if (h < 120) return new double[]{1 - (h - 60) / 60, 1, 0};
        if (h < 180) return new double[]{0, 1, (h - 120) / 60};
        if (h < 240) return new double[]{0, 1 - (h - 180) / 60, 1};
        if (h < 300) return new double[]{(h - 240) / 60, 0, 1};
        return new double[]{1, 0, 1 - (h - 300) / 60};
    }

    /** RGB (0xRRGGBB) de uma cor ACI. */
    public static int aci(int i) {
        if (i < 0) i = -i;
        if (i > 255) i = 7;
        return ACI[i];
    }

    // ------------------------------------------------------------------ texto

    /** Remove os códigos de formatação de MTEXT e converte %%c, %%d, %%p. */
    public static String plain(String s, boolean mtext) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < n && s.charAt(i + 1) == '%') {
                char k = Character.toLowerCase(s.charAt(i + 2));
                if (k == 'c') {
                    sb.append('Ø');
                    i += 2;
                    continue;
                } else if (k == 'd') {
                    sb.append('°');
                    i += 2;
                    continue;
                } else if (k == 'p') {
                    sb.append('±');
                    i += 2;
                    continue;
                } else if (k == '%') {
                    sb.append('%');
                    i += 2;
                    continue;
                } else if (k == 'u' || k == 'o' || k == 'k') {
                    i += 2;
                    continue;
                } else if (Character.isDigit(k) && i + 4 < n) {
                    try {
                        sb.append((char) Integer.parseInt(s.substring(i + 2, i + 5)));
                        i += 4;
                        continue;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            if (c == '\\' && i + 6 < n && (s.charAt(i + 1) == 'U' || s.charAt(i + 1) == 'u') && s.charAt(i + 2) == '+') {
                try {
                    sb.append((char) Integer.parseInt(s.substring(i + 3, i + 7), 16));
                    i += 6;
                    continue;
                } catch (NumberFormatException ignored) {
                }
            }
            if (!mtext) {
                sb.append(c);
                continue;
            }
            if (c == '{' || c == '}') continue;
            if (c == '\\' && i + 1 < n) {
                char k = s.charAt(i + 1);
                switch (k) {
                    case 'P':
                    case 'X':
                        sb.append('\n');
                        i++;
                        continue;
                    case '~':
                        sb.append(' ');
                        i++;
                        continue;
                    case '\\':
                    case '{':
                    case '}':
                        sb.append(k);
                        i++;
                        continue;
                    case 'L':
                    case 'l':
                    case 'O':
                    case 'o':
                    case 'K':
                    case 'k':
                        i++;
                        continue;
                    case 'U':
                        if (i + 6 < n && s.charAt(i + 2) == '+') {
                            try {
                                sb.append((char) Integer.parseInt(s.substring(i + 3, i + 7), 16));
                                i += 6;
                                continue;
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        i++;
                        continue;
                    case 'S': {
                        int end = s.indexOf(';', i);
                        if (end < 0) end = n;
                        String st = s.substring(i + 2, end).replace('^', '/').replace('#', '/');
                        sb.append(st);
                        i = end;
                        continue;
                    }
                    default: {
                        // \f..; \H..; \C..; \T..; \Q..; \W..; \A..; \p..; etc.
                        if (Character.isLetter(k)) {
                            int end = s.indexOf(';', i);
                            if (end < 0) end = i + 1;
                            i = end;
                            continue;
                        }
                        sb.append(c);
                        continue;
                    }
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
