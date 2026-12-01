package br.pdfleitor.core;

import org.xmlpull.v1.XmlPullParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static br.pdfleitor.core.Util.attr;
import static br.pdfleitor.core.Util.ln;

/**
 * Lê apresentações PowerPoint (.pptx) com fidelidade: herança de estilos de
 * texto (mestre → layout → forma → parágrafo → texto), fontes e cores do tema
 * (com lumMod/lumOff/tint/shade), estilos de forma (fillRef/fontRef),
 * geometrias, rotação, recorte de imagens, fundos e elementos do mestre.
 */
public class PptxReader {

    private Map<String, byte[]> zip;
    private final Map<String, Integer> theme = new HashMap<String, Integer>();
    private String majorFont = "Calibri Light", minorFont = "Calibri";
    private long slideCx = 12192000L, slideCy = 6858000L;
    private Lvl[] defaultText = lvls();

    // ================================================================== estilos de texto parciais

    static final class Lvl {
        Float sz, marL, indent, spcBef, spcAft, lnSpc, spcBefPct;
        Boolean b, i, u, buNone, buAuto;
        Integer color, algn, buColor, anchor;
        String font, buChar, buFont;

        void over(Lvl o) {
            if (o == null) return;
            if (o.sz != null) sz = o.sz;
            if (o.marL != null) marL = o.marL;
            if (o.indent != null) indent = o.indent;
            if (o.spcBef != null) {
                spcBef = o.spcBef;
                spcBefPct = null;
            }
            if (o.spcBefPct != null) {
                spcBefPct = o.spcBefPct;
                spcBef = null;
            }
            if (o.spcAft != null) spcAft = o.spcAft;
            if (o.lnSpc != null) lnSpc = o.lnSpc;
            if (o.b != null) b = o.b;
            if (o.i != null) i = o.i;
            if (o.u != null) u = o.u;
            if (o.buNone != null) {
                buNone = o.buNone;
                if (o.buNone) {
                    buChar = null;
                    buAuto = null;
                }
            }
            if (o.buChar != null) {
                buChar = o.buChar;
                buNone = false;
                buAuto = null;
            }
            if (o.buAuto != null) {
                buAuto = o.buAuto;
                buNone = false;
            }
            if (o.buFont != null) buFont = o.buFont;
            if (o.buColor != null) buColor = o.buColor;
            if (o.color != null) color = o.color;
            if (o.algn != null) algn = o.algn;
            if (o.font != null) font = o.font;
        }
    }

    static Lvl[] lvls() {
        Lvl[] l = new Lvl[9];
        for (int i = 0; i < 9; i++) l[i] = new Lvl();
        return l;
    }

    static void over(Lvl[] a, Lvl[] b) {
        if (b == null) return;
        for (int i = 0; i < 9; i++) a[i].over(b[i]);
    }

    /** Estilos de um mestre/layout. */
    private static final class Master {
        Lvl[] title = lvls(), body = lvls(), other = lvls();
        final Map<String, Ph> ph = new HashMap<String, Ph>();
        int bg;
        Doc.Image bgImage;
        final List<Doc.Shape> decor = new ArrayList<Doc.Shape>();
        boolean showMasterSp = true;
    }

    private static final class Ph {
        long x, y, w, h;
        boolean hasPos;
        Lvl[] lst;
        Integer anchor;
        long insL = -1, insT = -1, insR = -1, insB = -1;
    }

    private final Map<String, Master> masters = new HashMap<String, Master>();

    // ================================================================== leitura

    public Doc read(byte[] data) throws Exception {
        zip = Util.unzip(data);
        String pres = "ppt/presentation.xml";
        byte[] presXml = zip.get(pres);
        if (presXml == null) throw new Exception("Apresentação PowerPoint inválida");
        loadTheme();
        Map<String, String> presRels = Util.rels(zip, pres);
        List<String> slidePaths = new ArrayList<String>();
        XmlPullParser p = Util.parser(presXml);
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("sldSz")) {
                slideCx = pl(attr(p, "cx"));
                slideCy = pl(attr(p, "cy"));
            } else if (n.equals("sldId")) {
                String path = presRels.get(Util.attrQ(p, "r:id"));
                if (path != null && zip.containsKey(path)) slidePaths.add(path);
            } else if (n.equals("defaultTextStyle")) {
                defaultText = parseLst(p);
            }
        }
        if (slideCx <= 0 || slideCy <= 0) {
            slideCx = 12192000L;
            slideCy = 6858000L;
        }
        if (slidePaths.isEmpty()) {
            for (int i = 1; i < 2000; i++) {
                String s = "ppt/slides/slide" + i + ".xml";
                if (zip.containsKey(s)) slidePaths.add(s);
            }
        }
        Doc doc = new Doc();
        doc.slides = new ArrayList<Doc.Slide>();
        doc.landscape = slideCx >= slideCy;
        for (String path : slidePaths) {
            try {
                Doc.Slide slide = readSlide(path);
                if (slide != null) doc.slides.add(slide);
            } catch (Exception e) {
                Doc.Slide blank = new Doc.Slide();
                blank.cx = slideCx;
                blank.cy = slideCy;
                doc.slides.add(blank);
            }
        }
        buildBlocks(doc);
        return doc;
    }

    static long pl(String v) {
        if (v == null) return 0;
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static float pf(String v, float def) {
        if (v == null) return def;
        try {
            return Float.parseFloat(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private void loadTheme() {
        theme.put("dk1", 0xFF000000);
        theme.put("lt1", 0xFFFFFFFF);
        theme.put("dk2", 0xFF44546A);
        theme.put("lt2", 0xFFE7E6E6);
        theme.put("accent1", 0xFF4472C4);
        theme.put("accent2", 0xFFED7D31);
        theme.put("accent3", 0xFFA5A5A5);
        theme.put("accent4", 0xFFFFC000);
        theme.put("accent5", 0xFF5B9BD5);
        theme.put("accent6", 0xFF70AD47);
        theme.put("hlink", 0xFF0563C1);
        theme.put("folHlink", 0xFF954F72);
        byte[] t = null;
        for (String k : zip.keySet()) {
            if (k.startsWith("ppt/theme/theme") && k.endsWith(".xml")) {
                t = zip.get(k);
                break;
            }
        }
        if (t == null) return;
        try {
            XmlPullParser p = Util.parser(t);
            int ev;
            String cur = null, fontSec = null;
            boolean inScheme = false;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.END_TAG && ln(p.getName()).equals("clrScheme")) inScheme = false;
                if (ev != XmlPullParser.START_TAG) continue;
                String n = ln(p.getName());
                if (n.equals("clrScheme")) inScheme = true;
                else if (inScheme && (n.equals("srgbClr") || n.equals("sysClr")) && cur != null) {
                    String v = n.equals("srgbClr") ? attr(p, "val") : attr(p, "lastClr");
                    int c = Util.parseColor(v);
                    if (c != 0) theme.put(cur, c);
                } else if (inScheme) cur = n;
                else if (n.equals("majorFont") || n.equals("minorFont")) fontSec = n;
                else if (n.equals("latin") && fontSec != null) {
                    String tf = attr(p, "typeface");
                    if (tf != null && tf.length() > 0) {
                        if (fontSec.equals("majorFont")) majorFont = tf;
                        else minorFont = tf;
                    }
                    fontSec = null;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private int scheme(String v) {
        if (v == null) return 0xFF000000;
        if (v.equals("tx1")) v = "dk1";
        else if (v.equals("bg1")) v = "lt1";
        else if (v.equals("tx2")) v = "dk2";
        else if (v.equals("bg2")) v = "lt2";
        Integer c = theme.get(v);
        return c == null ? 0xFF000000 : c;
    }

    private String font(String tf) {
        if (tf == null) return null;
        if (tf.startsWith("+mj")) return majorFont;
        if (tf.startsWith("+mn")) return minorFont;
        return tf;
    }

    /** Lê uma cor (srgbClr/schemeClr/sysClr/prstClr) com modificadores; consome o elemento. */
    private int readColor(XmlPullParser p, int phClr) throws Exception {
        String n = ln(p.getName());
        int base;
        if (n.equals("srgbClr")) base = Util.parseColor(attr(p, "val"));
        else if (n.equals("schemeClr")) base = "phClr".equals(attr(p, "val")) ? phClr : scheme(attr(p, "val"));
        else if (n.equals("sysClr")) base = Util.parseColor(attr(p, "lastClr") != null ? attr(p, "lastClr") : "000000");
        else if (n.equals("prstClr")) base = "white".equals(attr(p, "val")) ? 0xFFFFFFFF : "black".equals(attr(p, "val")) ? 0xFF000000 : 0xFF808080;
        else base = 0xFF000000;
        if (base == 0) base = 0xFF000000;
        float lumMod = 1, lumOff = 0;
        boolean hsl = false;
        int depth = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String m = ln(p.getName());
            float v = pf(attr(p, "val"), 100000) / 100000f;
            if (m.equals("lumMod")) {
                lumMod = v;
                hsl = true;
            } else if (m.equals("lumOff")) {
                lumOff = v;
                hsl = true;
            } else if (m.equals("tint")) base = tint(base, v);
            else if (m.equals("shade")) base = shade(base, v);
            else if (m.equals("alpha")) base = (base & 0xFFFFFF) | ((int) (255 * v) << 24);
        }
        if (hsl) base = lum(base, lumMod, lumOff);
        return base;
    }

    static int mix(int a, int b, float t) {
        t = Math.max(0, Math.min(1, t));
        int r = (int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
        return (a & 0xFF000000) | (r << 16) | (g << 8) | bl;
    }

    private static float toLin(int c) {
        float v = c / 255f;
        return v <= 0.04045f ? v / 12.92f : (float) Math.pow((v + 0.055f) / 1.055f, 2.4f);
    }

    private static int toSrgb(float v) {
        v = Math.max(0, Math.min(1, v));
        float s = v <= 0.0031308f ? v * 12.92f : (float) (1.055f * Math.pow(v, 1 / 2.4f) - 0.055f);
        return Math.round(s * 255);
    }

    /** tint do DrawingML: clareia no espaço RGB linear (como o Office). */
    static int tint(int c, float t) {
        int r = toSrgb(toLin((c >> 16) & 255) * t + (1 - t));
        int g = toSrgb(toLin((c >> 8) & 255) * t + (1 - t));
        int b = toSrgb(toLin(c & 255) * t + (1 - t));
        return (c & 0xFF000000) | (r << 16) | (g << 8) | b;
    }

    /** shade do DrawingML: escurece no espaço RGB linear. */
    static int shade(int c, float t) {
        int r = toSrgb(toLin((c >> 16) & 255) * t);
        int g = toSrgb(toLin((c >> 8) & 255) * t);
        int b = toSrgb(toLin(c & 255) * t);
        return (c & 0xFF000000) | (r << 16) | (g << 8) | b;
    }

    /** Aplica lumMod/lumOff no espaço HSL. */
    static int lum(int c, float mod, float off) {
        float r = ((c >> 16) & 255) / 255f, g = ((c >> 8) & 255) / 255f, b = (c & 255) / 255f;
        float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        float l = (max + min) / 2, h = 0, s = 0;
        if (max != min) {
            float d = max - min;
            s = l > 0.5f ? d / (2 - max - min) : d / (max + min);
            if (max == r) h = (g - b) / d + (g < b ? 6 : 0);
            else if (max == g) h = (b - r) / d + 2;
            else h = (r - g) / d + 4;
            h /= 6;
        }
        l = Math.max(0, Math.min(1, l * mod + off));
        float q = l < 0.5f ? l * (1 + s) : l + s - l * s, pp = 2 * l - q;
        float nr = s == 0 ? l : hue(pp, q, h + 1f / 3), ng = s == 0 ? l : hue(pp, q, h), nb = s == 0 ? l : hue(pp, q, h - 1f / 3);
        return (c & 0xFF000000) | (Math.round(nr * 255) << 16) | (Math.round(ng * 255) << 8) | Math.round(nb * 255);
    }

    private static float hue(float p, float q, float t) {
        if (t < 0) t += 1;
        if (t > 1) t -= 1;
        if (t < 1f / 6) return p + (q - p) * 6 * t;
        if (t < 1f / 2) return q;
        if (t < 2f / 3) return p + (q - p) * (2f / 3 - t) * 6;
        return p;
    }

    private static boolean isColor(String n) {
        return n.equals("srgbClr") || n.equals("schemeClr") || n.equals("sysClr") || n.equals("prstClr");
    }

    // ================================================================== listas de estilos

    /** Lê um elemento com lvl1pPr..lvl9pPr (txStyles/lstStyle/defaultTextStyle). */
    private Lvl[] parseLst(XmlPullParser p) throws Exception {
        Lvl[] out = lvls();
        int depth = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.matches("lvl[1-9]pPr")) {
                int i = n.charAt(3) - '1';
                out[i] = parsePPr(p);
            } else if (n.equals("defPPr")) {
                Lvl d = parsePPr(p);
                for (Lvl l : out) l.over(d);
            }
        }
        return out;
    }

    /** Lê a:pPr / lvlNpPr (atributos + filhos, incluindo defRPr). */
    private Lvl parsePPr(XmlPullParser p) throws Exception {
        Lvl l = new Lvl();
        String a = attr(p, "algn");
        if (a != null) l.algn = a.equals("ctr") ? Doc.ALIGN_CENTER : a.equals("r") ? Doc.ALIGN_RIGHT : a.equals("just") || a.equals("dist") ? Doc.ALIGN_JUSTIFY : Doc.ALIGN_LEFT;
        if (attr(p, "marL") != null) l.marL = pl(attr(p, "marL")) / 12700f;
        if (attr(p, "indent") != null) l.indent = pl(attr(p, "indent")) / 12700f;
        int depth = p.getDepth();
        int ev;
        String sp = null;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev == XmlPullParser.END_TAG) {
                String n = ln(p.getName());
                if (n.equals("spcBef") || n.equals("spcAft") || n.equals("lnSpc")) sp = null;
                continue;
            }
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("spcBef") || n.equals("spcAft") || n.equals("lnSpc")) sp = n;
            else if (n.equals("spcPts") && sp != null) {
                float v = pf(attr(p, "val"), 0) / 100f;
                if (sp.equals("spcBef")) l.spcBef = v;
                else if (sp.equals("spcAft")) l.spcAft = v;
            } else if (n.equals("spcPct") && sp != null) {
                float v = pf(attr(p, "val"), 100000) / 100000f;
                if (sp.equals("lnSpc")) l.lnSpc = v;
                else if (sp.equals("spcBef")) l.spcBefPct = v;
            } else if (n.equals("buNone")) l.buNone = true;
            else if (n.equals("buChar")) l.buChar = attr(p, "char");
            else if (n.equals("buAutoNum")) l.buAuto = true;
            else if (n.equals("buFont")) l.buFont = attr(p, "typeface");
            else if (n.equals("buClr")) {
                int d = p.getDepth();
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.END_TAG && p.getDepth() == d) break;
                    if (ev == XmlPullParser.START_TAG && isColor(ln(p.getName()))) l.buColor = readColor(p, 0xFF000000);
                }
            } else if (n.equals("defRPr")) {
                l.over(parseRPr(p));
            }
        }
        return l;
    }

    /** Lê a:rPr / defRPr / endParaRPr (só propriedades de texto). */
    private Lvl parseRPr(XmlPullParser p) throws Exception {
        Lvl l = new Lvl();
        String sz = attr(p, "sz");
        if (sz != null) l.sz = pf(sz, 1800) / 100f;
        String b = attr(p, "b"), i = attr(p, "i"), u = attr(p, "u");
        if (b != null) l.b = b.equals("1") || b.equals("true");
        if (i != null) l.i = i.equals("1") || i.equals("true");
        if (u != null) l.u = !u.equals("none");
        int depth = p.getDepth();
        int ev;
        boolean inLn = false, inHl = false;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev == XmlPullParser.END_TAG) {
                String n = ln(p.getName());
                if (n.equals("ln")) inLn = false;
                if (n.equals("highlight")) inHl = false;
                continue;
            }
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("ln")) inLn = true;
            else if (n.equals("highlight")) inHl = true;
            else if (isColor(n) && !inLn && !inHl && l.color == null) l.color = readColor(p, 0xFF000000);
            else if (n.equals("latin")) l.font = font(attr(p, "typeface"));
        }
        return l;
    }

    // ================================================================== mestre e layout

    private Master master(String path) {
        if (masters.containsKey(path)) return masters.get(path);
        Master m = new Master();
        masters.put(path, m);
        byte[] xml = zip.get(path);
        if (xml == null) return m;
        try {
            Map<String, String> rels = Util.rels(zip, path);
            boolean isLayout = path.contains("slideLayouts/");
            if (isLayout) {
                // herda do mestre
                for (String t : rels.values()) {
                    if (t.contains("slideMasters/")) {
                        Master base = master(t);
                        m.title = copy(base.title);
                        m.body = copy(base.body);
                        m.other = copy(base.other);
                        m.bg = base.bg;
                        m.bgImage = base.bgImage;
                        for (Map.Entry<String, Ph> e : base.ph.entrySet()) m.ph.put(e.getKey() + "@m", e.getValue());
                        m.decor.addAll(base.decor);
                    }
                }
            }
            XmlPullParser p = Util.parser(xml);
            int ev;
            List<Doc.Shape> ownDecor = new ArrayList<Doc.Shape>();
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev != XmlPullParser.START_TAG) continue;
                String n = ln(p.getName());
                if (n.equals("sldLayout") && "0".equals(attr(p, "showMasterSp"))) m.showMasterSp = false;
                else if (n.equals("bg")) readBg(p, rels, m);
                else if (n.equals("titleStyle")) over(m.title, parseLst(p));
                else if (n.equals("bodyStyle")) over(m.body, parseLst(p));
                else if (n.equals("otherStyle")) over(m.other, parseLst(p));
                else if (n.equals("sp") || n.equals("pic") || n.equals("cxnSp")) {
                    Object[] r = n.equals("pic") ? new Object[]{readPicture(p, rels, new Xf()), null}
                            : readShapeRaw(p, rels, null, new Xf());
                    if (r == null) continue;
                    if (r[1] instanceof String[]) {
                        // placeholder: guarda posição e estilos
                        String[] key = (String[]) r[1];
                        Ph ph = (Ph) r[2];
                        if (key[0] != null) m.ph.put("type:" + key[0], ph);
                        if (key[1] != null) m.ph.put("idx:" + key[1], ph);
                    } else if (r[0] != null) ownDecor.add((Doc.Shape) r[0]);
                }
            }
            if (!m.showMasterSp) m.decor.clear();
            m.decor.addAll(ownDecor);
        } catch (Exception ignored) {
        }
        return m;
    }

    private static Lvl[] copy(Lvl[] a) {
        Lvl[] o = lvls();
        over(o, a);
        return o;
    }

    private void readBg(XmlPullParser p, Map<String, String> rels, Master m) throws Exception {
        int depth = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (isColor(n)) {
                int c = readColor(p, 0xFFFFFFFF);
                if (m.bg == 0 || m.bgImage == null) m.bg = c;
                m.bgImage = null;
                return;
            } else if (n.equals("blip")) {
                String path = rels.get(Util.attrQ(p, "r:embed"));
                Doc.Image img = path != null ? Util.image(zip.get(path)) : null;
                if (img != null) m.bgImage = img;
            }
        }
    }

    // ================================================================== slide

    private static class Xf {
        double ox, oy, chx, chy, sx = 1, sy = 1;

        long tx(long x) {
            return (long) (ox + (x - chx) * sx);
        }

        long ty(long y) {
            return (long) (oy + (y - chy) * sy);
        }
    }

    private Master currentLayout;

    private Doc.Slide readSlide(String path) throws Exception {
        byte[] xml = zip.get(path);
        Map<String, String> rels = Util.rels(zip, path);
        String layoutPath = null;
        for (String target : rels.values()) if (target.contains("slideLayouts/")) layoutPath = target;
        Master layout = layoutPath != null ? master(layoutPath) : new Master();
        currentLayout = layout;
        Doc.Slide slide = new Doc.Slide();
        slide.cx = slideCx;
        slide.cy = slideCy;
        slide.background = layout.bg != 0 ? layout.bg : 0xFFFFFFFF;
        slide.bgImage = layout.bgImage;
        boolean showMaster = true;
        XmlPullParser p = Util.parser(xml);
        int ev;
        List<Xf> stack = new ArrayList<Xf>();
        stack.add(new Xf());
        List<Doc.Shape> own = new ArrayList<Doc.Shape>();
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String n = ln(p.getName());
                if (n.equals("sld")) {
                    if ("0".equals(attr(p, "show"))) return null;
                    if ("0".equals(attr(p, "showMasterSp"))) showMaster = false;
                } else if (n.equals("bg")) {
                    Master tmp = new Master();
                    readBg(p, rels, tmp);
                    if (tmp.bgImage != null) {
                        slide.bgImage = tmp.bgImage;
                    } else if (tmp.bg != 0) {
                        slide.background = tmp.bg;
                        slide.bgImage = null;
                    }
                } else if (n.equals("grpSp")) {
                    stack.add(readGroupXf(p, stack.get(stack.size() - 1)));
                } else if (n.equals("sp") || n.equals("cxnSp")) {
                    Object[] r = readShapeRaw(p, rels, layout, stack.get(stack.size() - 1));
                    if (r != null && r[0] != null) own.add((Doc.Shape) r[0]);
                } else if (n.equals("pic")) {
                    Doc.Shape s = readPicture(p, rels, stack.get(stack.size() - 1));
                    if (s != null) own.add(s);
                } else if (n.equals("graphicFrame")) {
                    Doc.Shape s = readFrame(p, stack.get(stack.size() - 1));
                    if (s != null) own.add(s);
                } else if (n.equals("Fallback")) {
                    DocxReader.skip(p);
                }
            } else if (ev == XmlPullParser.END_TAG && ln(p.getName()).equals("grpSp")) {
                if (stack.size() > 1) stack.remove(stack.size() - 1);
            }
        }
        if (showMaster) slide.shapes.addAll(layout.decor);
        slide.shapes.addAll(own);
        return slide;
    }

    private Xf readGroupXf(XmlPullParser p, Xf parent) throws Exception {
        Xf xf = new Xf();
        xf.ox = parent.ox;
        xf.oy = parent.oy;
        xf.chx = parent.chx;
        xf.chy = parent.chy;
        xf.sx = parent.sx;
        xf.sy = parent.sy;
        int depth = p.getDepth();
        long offX = 0, offY = 0, extX = 0, extY = 0, chX = 0, chY = 0, chW = 0, chH = 0;
        boolean got = false;
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && ln(p.getName()).equals("grpSpPr") && p.getDepth() == depth + 1) break;
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("off")) {
                offX = pl(attr(p, "x"));
                offY = pl(attr(p, "y"));
                got = true;
            } else if (n.equals("ext")) {
                extX = pl(attr(p, "cx"));
                extY = pl(attr(p, "cy"));
            } else if (n.equals("chOff")) {
                chX = pl(attr(p, "x"));
                chY = pl(attr(p, "y"));
            } else if (n.equals("chExt")) {
                chW = pl(attr(p, "cx"));
                chH = pl(attr(p, "cy"));
            }
        }
        if (got) {
            double sx = chW > 0 ? (double) extX / chW : 1;
            double sy = chH > 0 ? (double) extY / chH : 1;
            xf.ox = parent.tx(offX);
            xf.oy = parent.ty(offY);
            xf.chx = chX;
            xf.chy = chY;
            xf.sx = parent.sx * sx;
            xf.sy = parent.sy * sy;
        }
        return xf;
    }

    /** Parágrafo bruto: propriedades parciais + runs parciais. */
    private static final class RawPara {
        int lvl;
        Lvl pPr = new Lvl();
        Lvl end;
        final List<Object[]> runs = new ArrayList<Object[]>(); // {Lvl rPr, String text}
    }

    /**
     * Lê p:sp. Devolve {Shape ou null, String[]{type, idx} se placeholder, Ph}.
     * layout == null: lendo mestre/layout (placeholders viram Ph).
     */
    private Object[] readShapeRaw(XmlPullParser p, Map<String, String> rels, Master layout, Xf xf) throws Exception {
        int depth = p.getDepth();
        Doc.Shape s = new Doc.Shape();
        boolean hasXfrm = false, isPh = false;
        String phType = null, phIdx = null;
        Lvl[] lst = null;
        Integer anchor = null;
        boolean fillSet = false, noFill = false, lineSet = false, noLine = false;
        int styleFill = 0, styleLine = 0, styleFont = 0;
        boolean hasStyleFill = false, hasStyleLine = false, hasStyleFont = false;
        List<RawPara> paras = new ArrayList<RawPara>();
        RawPara cur = null;
        Lvl run = null;
        String text = null;
        int ev;
        String ctx = null; // spPr | ln | style | tx
        boolean bodyInsetsSet = false;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG) {
                if (p.getDepth() == depth) break;
                String n = ln(p.getName());
                if (n.equals("spPr") || n.equals("style") || n.equals("txBody")) ctx = null;
                else if (n.equals("ln") && "ln".equals(ctx)) ctx = "spPr";
                else if (n.equals("p") && cur != null) {
                    paras.add(cur);
                    cur = null;
                } else if ((n.equals("r") || n.equals("fld")) && cur != null && run != null) {
                    cur.runs.add(new Object[]{run, text == null ? "" : text});
                    run = null;
                    text = null;
                }
                continue;
            }
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("ph")) {
                isPh = true;
                phType = attr(p, "type");
                phIdx = attr(p, "idx");
                if (phType == null) phType = "body";
            } else if (n.equals("spPr")) {
                ctx = "spPr";
            } else if (n.equals("style")) {
                ctx = "style";
            } else if (n.equals("txBody")) {
                ctx = "tx";
            } else if ("spPr".equals(ctx) || "ln".equals(ctx)) {
                if (n.equals("xfrm")) {
                    s.rot = pf(attr(p, "rot"), 0) / 60000f;
                    s.flipH = "1".equals(attr(p, "flipH"));
                    s.flipV = "1".equals(attr(p, "flipV"));
                } else if (n.equals("off") && !hasXfrm) {
                    s.x = pl(attr(p, "x"));
                    s.y = pl(attr(p, "y"));
                    hasXfrm = true;
                } else if (n.equals("ext") && attr(p, "cx") != null && s.w == 0) {
                    s.w = pl(attr(p, "cx"));
                    s.h = pl(attr(p, "cy"));
                } else if (n.equals("prstGeom")) {
                    s.geom = attr(p, "prst") == null ? "rect" : attr(p, "prst");
                    s.ellipse = "ellipse".equals(s.geom);
                } else if (n.equals("gd") && "adj".equals(attr(p, "name"))) {
                    String f = attr(p, "fmla");
                    if (f != null && f.startsWith("val ")) s.adj = pf(f.substring(4), 16667) / 100000f;
                } else if (n.equals("ln")) {
                    ctx = "ln";
                    String w = attr(p, "w");
                    if (w != null) s.lineW = pl(w) / 12700f;
                } else if (n.equals("noFill")) {
                    if ("ln".equals(ctx)) noLine = true;
                    else noFill = true;
                } else if (isColor(n)) {
                    int c = readColor(p, 0xFF000000);
                    if ("ln".equals(ctx)) {
                        s.line = c;
                        lineSet = true;
                    } else if (!fillSet) {
                        s.fill = c;
                        fillSet = true;
                    }
                } else if (n.equals("blipFill")) {
                    // forma preenchida com imagem
                }
            } else if ("style".equals(ctx)) {
                if (n.equals("lnRef") || n.equals("fillRef") || n.equals("fontRef")) {
                    String which = n;
                    int d = p.getDepth();
                    boolean noIdx = "0".equals(attr(p, "idx"));
                    while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                        if (ev == XmlPullParser.END_TAG && p.getDepth() == d) break;
                        if (ev == XmlPullParser.START_TAG && isColor(ln(p.getName()))) {
                            int c = readColor(p, 0xFF000000);
                            if (which.equals("lnRef") && !noIdx) {
                                styleLine = c;
                                hasStyleLine = true;
                            } else if (which.equals("fillRef") && !noIdx) {
                                styleFill = c;
                                hasStyleFill = true;
                            } else if (which.equals("fontRef")) {
                                styleFont = c;
                                hasStyleFont = true;
                            }
                        }
                    }
                }
            } else if ("tx".equals(ctx)) {
                if (n.equals("bodyPr")) {
                    String a = attr(p, "anchor");
                    if (a != null) anchor = a.equals("ctr") ? 1 : a.equals("b") ? 2 : 0;
                    if (attr(p, "lIns") != null) s.insL = pl(attr(p, "lIns"));
                    if (attr(p, "tIns") != null) s.insT = pl(attr(p, "tIns"));
                    if (attr(p, "rIns") != null) s.insR = pl(attr(p, "rIns"));
                    if (attr(p, "bIns") != null) s.insB = pl(attr(p, "bIns"));
                    bodyInsetsSet = attr(p, "lIns") != null || attr(p, "tIns") != null;
                    s.wrap = !"none".equals(attr(p, "wrap"));
                } else if (n.equals("normAutofit")) {
                    s.fontScale = pf(attr(p, "fontScale"), 100000) / 100000f;
                    s.lnSpcReduction = pf(attr(p, "lnSpcReduction"), 0) / 100000f;
                } else if (n.equals("lstStyle")) {
                    lst = parseLst(p);
                } else if (n.equals("p")) {
                    cur = new RawPara();
                } else if (n.equals("pPr") && cur != null) {
                    cur.lvl = (int) pf(attr(p, "lvl"), 0);
                    cur.pPr = parsePPr(p);
                } else if ((n.equals("r") || n.equals("fld")) && cur != null) {
                    run = new Lvl();
                    text = "";
                } else if (n.equals("rPr") && run != null) {
                    run.over(parseRPr(p));
                } else if (n.equals("t") && cur != null) {
                    String t = p.nextText();
                    if (run != null) text = (text == null ? "" : text) + t;
                    else cur.runs.add(new Object[]{new Lvl(), t});
                } else if (n.equals("br") && cur != null) {
                    cur.runs.add(new Object[]{new Lvl(), "\n"});
                } else if (n.equals("endParaRPr") && cur != null) {
                    cur.end = parseRPr(p);
                }
            }
        }

        // estilos de forma (tema)
        if (!fillSet && !noFill && hasStyleFill) s.fill = styleFill;
        if (noFill) s.fill = 0;
        if (!lineSet && !noLine && hasStyleLine) s.line = styleLine;
        if (noLine) s.line = 0;

        // ---- mestre/layout: placeholder vira referência de posição e estilo
        if (layout == null) {
            if (isPh) {
                Ph ph = new Ph();
                ph.x = s.x;
                ph.y = s.y;
                ph.w = s.w;
                ph.h = s.h;
                ph.hasPos = hasXfrm;
                ph.lst = lst;
                ph.anchor = anchor;
                if (bodyInsetsSet) {
                    ph.insL = s.insL;
                    ph.insT = s.insT;
                    ph.insR = s.insR;
                    ph.insB = s.insB;
                }
                return new Object[]{null, new String[]{phType, phIdx}, ph};
            }
            // forma decorativa do mestre/layout: resolve como texto "other"
        }

        // ---- cadeia de estilos de texto
        boolean isTitle = isPh && (phType.equals("title") || phType.equals("ctrTitle"));
        Lvl[] base;
        Master m = layout != null ? layout : new Master();
        if (isTitle) base = copy(m.title);
        else if (isPh && !phType.equals("dt") && !phType.equals("ftr") && !phType.equals("sldNum")) base = copy(m.body);
        else if (isPh) base = copy(m.other);
        else base = copy(defaultText);
        Ph phM = null, phL = null;
        if (isPh) {
            if (phIdx != null) phL = m.ph.get("idx:" + phIdx);
            if (phL == null) phL = m.ph.get("type:" + phType);
            if (phL == null && phType.equals("ctrTitle")) phL = m.ph.get("type:title");
            if (phL == null && phType.equals("subTitle")) phL = m.ph.get("type:body");
            phM = m.ph.get("type:" + (isTitle ? "title" : phType) + "@m");
            if (phM == null && !isTitle) phM = m.ph.get("type:body@m");
            if (phM != null) over(base, phM.lst);
            if (phL != null && phL != phM) over(base, phL.lst);
        }
        if (hasStyleFont) {
            // a cor do estilo da forma (fontRef) vale sobre os estilos padrão, mas não sobre o lstStyle/texto
            for (Lvl l : base) l.color = styleFont;
        }
        over(base, lst);
        if (isPh && (phType.equals("dt") || phType.equals("ftr") || phType.equals("sldNum"))) {
            // datas/rodapés vazios do layout não aparecem no slide
            boolean empty = true;
            for (RawPara rp : paras) for (Object[] r : rp.runs) if (((String) r[1]).trim().length() > 0) empty = false;
            if (empty) return null;
        }
        // posição herdada
        if (!hasXfrm && isPh) {
            Ph src = phL != null && phL.hasPos ? phL : phM != null && phM.hasPos ? phM : null;
            if (src != null) {
                s.x = src.x;
                s.y = src.y;
                s.w = src.w;
                s.h = src.h;
                hasXfrm = true;
            }
        }
        if (anchor == null && isPh) {
            if (phL != null && phL.anchor != null) anchor = phL.anchor;
            else if (phM != null && phM.anchor != null) anchor = phM.anchor;
        }
        if (isPh && !bodyInsetsSet) {
            Ph src = phL != null && phL.insL >= 0 ? phL : phM != null && phM.insL >= 0 ? phM : null;
            if (src != null) {
                s.insL = src.insL;
                s.insT = src.insT;
                s.insR = src.insR;
                s.insB = src.insB;
            }
        }
        s.anchor = anchor != null ? anchor : (isTitle ? 1 : 0);
        s.isTitle = isTitle;
        if (!hasXfrm) {
            s.x = slideCx / 12;
            s.w = slideCx * 10 / 12;
            if (isTitle) {
                s.y = slideCy / 20;
                s.h = slideCy / 6;
            } else {
                s.y = slideCy / 4;
                s.h = slideCy * 2 / 3;
            }
        } else {
            s.x = xf.tx(s.x);
            s.y = xf.ty(s.y);
            s.w = (long) (s.w * xf.sx);
            s.h = (long) (s.h * xf.sy);
        }

        // ---- resolve parágrafos
        int defColor = hasStyleFont ? styleFont : 0;
        int autoNum = 0;
        for (RawPara rp : paras) {
            Lvl eff = new Lvl();
            int lv = Math.max(0, Math.min(8, rp.lvl));
            eff.over(base[lv]);
            eff.over(rp.pPr);
            Doc.Para para = new Doc.Para();
            para.align = eff.algn != null ? eff.algn : Doc.ALIGN_LEFT;
            para.listLevel = lv;
            para.marL = eff.marL != null ? eff.marL : 0;
            para.indent = eff.indent != null ? eff.indent : 0;
            para.lineSpacing = eff.lnSpc != null ? eff.lnSpc : 0;
            para.spaceAfter = eff.spcAft != null ? eff.spcAft : 0;
            float baseSize = eff.sz != null ? eff.sz : 18;
            para.spaceBefore = eff.spcBef != null ? eff.spcBef : eff.spcBefPct != null ? eff.spcBefPct * baseSize * 1.2f : 0;
            boolean hasText = false;
            for (Object[] r : rp.runs) {
                Lvl rl = new Lvl();
                rl.over(eff);
                rl.over((Lvl) r[0]);
                String t = (String) r[1];
                if (t.length() > 0 && !t.equals("\n")) hasText = true;
                Doc.Run run2 = new Doc.Run(t);
                run2.size = rl.sz != null ? rl.sz : 18;
                run2.bold = Boolean.TRUE.equals(rl.b);
                run2.italic = Boolean.TRUE.equals(rl.i);
                run2.underline = Boolean.TRUE.equals(rl.u);
                run2.color = rl.color != null ? rl.color : defColor != 0 ? defColor : 0xFF000000;
                run2.font = rl.font != null ? rl.font : minorFont;
                if (rl.font == null && isTitle) run2.font = majorFont;
                para.runs.add(run2);
            }
            if (rp.runs.isEmpty()) {
                Lvl rl = new Lvl();
                rl.over(eff);
                rl.over(rp.end);
                Doc.Run r = new Doc.Run("");
                r.size = rl.sz != null ? rl.sz : baseSize;
                r.font = rl.font != null ? rl.font : minorFont;
                para.runs.add(r);
            }
            if (hasText && !Boolean.TRUE.equals(eff.buNone)) {
                if (eff.buChar != null) {
                    para.list = Doc.LIST_BULLET;
                    para.bullet = eff.buChar;
                    para.bulletFont = eff.buFont;
                    para.bulletColor = eff.buColor != null ? eff.buColor : 0;
                    autoNum = 0;
                } else if (Boolean.TRUE.equals(eff.buAuto)) {
                    para.list = Doc.LIST_NUMBER;
                    para.listIndex = ++autoNum;
                    para.bullet = autoNum + ".";
                }
            }
            DocxReader.mergeRunsKeepFont(para);
            s.paras.add(para);
        }
        while (!s.paras.isEmpty() && s.paras.get(s.paras.size() - 1).isBlank() && s.paras.size() > 1) s.paras.remove(s.paras.size() - 1);
        boolean emptyText = true;
        for (Doc.Para pa : s.paras) if (!pa.isBlank()) emptyText = false;
        if (emptyText) {
            s.paras.clear();
            if (isPh && s.fill == 0 && s.line == 0) return null; // placeholder vazio não aparece
        }
        if (s.paras.isEmpty() && s.fill == 0 && s.line == 0) return null;
        return new Object[]{s, null, null};
    }

    private Doc.Shape readPicture(XmlPullParser p, Map<String, String> rels, Xf xf) throws Exception {
        int depth = p.getDepth();
        Doc.Shape s = new Doc.Shape();
        s.kind = Doc.Shape.PICTURE;
        boolean has = false, isPh = false;
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("ph")) isPh = true;
            else if (n.equals("blip")) {
                String rid = Util.attrQ(p, "r:embed");
                String path = rid == null ? null : rels.get(rid);
                if (path != null) s.image = Util.image(zip.get(path));
            } else if (n.equals("srcRect")) {
                s.cropL = pf(attr(p, "l"), 0) / 100000f;
                s.cropT = pf(attr(p, "t"), 0) / 100000f;
                s.cropR = pf(attr(p, "r"), 0) / 100000f;
                s.cropB = pf(attr(p, "b"), 0) / 100000f;
            } else if (n.equals("xfrm")) {
                s.rot = pf(attr(p, "rot"), 0) / 60000f;
                s.flipH = "1".equals(attr(p, "flipH"));
                s.flipV = "1".equals(attr(p, "flipV"));
            } else if (n.equals("off") && !has) {
                s.x = pl(attr(p, "x"));
                s.y = pl(attr(p, "y"));
                has = true;
            } else if (n.equals("ext") && s.w == 0 && attr(p, "cx") != null) {
                s.w = pl(attr(p, "cx"));
                s.h = pl(attr(p, "cy"));
            } else if (n.equals("prstGeom")) {
                s.geom = attr(p, "prst") == null ? "rect" : attr(p, "prst");
            }
        }
        if (s.image == null) return null;
        if (!has || s.w == 0) {
            if (isPh && currentLayout != null) {
                // posição do placeholder de imagem
                for (Map.Entry<String, Ph> e : currentLayout.ph.entrySet()) {
                    if (e.getKey().startsWith("type:pic") && e.getValue().hasPos) {
                        Ph ph = e.getValue();
                        s.x = ph.x;
                        s.y = ph.y;
                        s.w = ph.w;
                        s.h = ph.h;
                        return s;
                    }
                }
            }
            s.w = slideCx / 2;
            s.h = s.image.width > 0 ? s.w * s.image.height / s.image.width : slideCy / 2;
            s.x = (slideCx - s.w) / 2;
            s.y = (slideCy - s.h) / 2;
        } else {
            s.x = xf.tx(s.x);
            s.y = xf.ty(s.y);
            s.w = (long) (s.w * xf.sx);
            s.h = (long) (s.h * xf.sy);
        }
        return s;
    }

    private Doc.Shape readFrame(XmlPullParser p, Xf xf) throws Exception {
        int depth = p.getDepth();
        Doc.Shape s = new Doc.Shape();
        s.kind = Doc.Shape.TABLE;
        Doc.Table t = new Doc.Table();
        List<Long> cols = new ArrayList<Long>(), rowsH = new ArrayList<Long>();
        List<List<Integer>> fills = new ArrayList<List<Integer>>(), colors = new ArrayList<List<Integer>>();
        List<List<Float>> sizes = new ArrayList<List<Float>>();
        List<List<Boolean>> bolds = new ArrayList<List<Boolean>>();
        List<String> row = null;
        StringBuilder cell = null;
        int cellFill = 0, cellColor = 0;
        float cellSize = 0;
        boolean cellBold = false, inTcPr = false, inRPr = false, firstRow = false, bandRow = false;
        boolean has = false;
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG) {
                if (p.getDepth() == depth) break;
                String n = ln(p.getName());
                if (n.equals("tc") && cell != null && row != null) {
                    String v = cell.toString();
                    while (v.endsWith("\n")) v = v.substring(0, v.length() - 1);
                    row.add(v);
                    fills.get(fills.size() - 1).add(cellFill);
                    colors.get(colors.size() - 1).add(cellColor);
                    sizes.get(sizes.size() - 1).add(cellSize);
                    bolds.get(bolds.size() - 1).add(cellBold);
                    cell = null;
                } else if (n.equals("tr") && row != null) {
                    t.rows.add(row);
                    row = null;
                } else if (n.equals("p") && cell != null) {
                    cell.append('\n');
                } else if (n.equals("tcPr")) inTcPr = false;
                else if (n.equals("rPr")) inRPr = false;
                continue;
            }
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("off") && !has) {
                s.x = pl(attr(p, "x"));
                s.y = pl(attr(p, "y"));
                has = true;
            } else if (n.equals("ext") && s.w == 0 && attr(p, "cx") != null) {
                s.w = pl(attr(p, "cx"));
                s.h = pl(attr(p, "cy"));
            } else if (n.equals("tblPr")) {
                firstRow = "1".equals(attr(p, "firstRow"));
                bandRow = "1".equals(attr(p, "bandRow"));
            } else if (n.equals("gridCol")) {
                cols.add(pl(attr(p, "w")));
            } else if (n.equals("tr")) {
                row = new ArrayList<String>();
                rowsH.add(pl(attr(p, "h")));
                fills.add(new ArrayList<Integer>());
                colors.add(new ArrayList<Integer>());
                sizes.add(new ArrayList<Float>());
                bolds.add(new ArrayList<Boolean>());
            } else if (n.equals("tc")) {
                cell = new StringBuilder();
                cellFill = 0;
                cellColor = 0;
                cellSize = 0;
                cellBold = false;
            } else if (n.equals("tcPr")) {
                inTcPr = true;
            } else if (n.equals("rPr") && cell != null) {
                inRPr = true;
                if (attr(p, "sz") != null) cellSize = pf(attr(p, "sz"), 1800) / 100f;
                if ("1".equals(attr(p, "b"))) cellBold = true;
            } else if (isColor(n) && cell != null) {
                int c = readColor(p, 0xFF000000);
                if (inTcPr && cellFill == 0) cellFill = c;
                else if (inRPr && cellColor == 0) cellColor = c;
            } else if (n.equals("lnL") || n.equals("lnR") || n.equals("lnT") || n.equals("lnB")) {
                DocxReader.skip(p);
            } else if (n.equals("t") && cell != null) {
                cell.append(p.nextText());
            }
        }
        if (t.rows.isEmpty()) return null;
        t.header = firstRow;
        int nr = t.rows.size(), nc = Math.max(cols.size(), t.columnCount());
        s.colW = new long[cols.size()];
        for (int i = 0; i < cols.size(); i++) s.colW[i] = cols.get(i);
        s.rowH = new long[rowsH.size()];
        for (int i = 0; i < rowsH.size(); i++) s.rowH[i] = rowsH.get(i);
        // estilo de tabela padrão do PowerPoint (Médio 2 — Ênfase 1) quando não há cores explícitas
        int accent = scheme("accent1");
        s.cellFill = new int[nr][nc];
        s.cellColor = new int[nr][nc];
        s.cellBold = new boolean[nr][nc];
        s.cellSize = new float[nr][nc];
        for (int r = 0; r < nr; r++) {
            for (int c = 0; c < nc; c++) {
                boolean hdr = firstRow && r == 0;
                int dataRow = firstRow ? r - 1 : r;
                int deff = hdr ? accent : bandRow && dataRow % 2 == 0 ? tint(accent, 0.4f) : tint(accent, 0.2f);
                Integer f = c < fills.get(r).size() ? fills.get(r).get(c) : null;
                Integer col = c < colors.get(r).size() ? colors.get(r).get(c) : null;
                s.cellFill[r][c] = f != null && f != 0 ? f : deff;
                s.cellColor[r][c] = col != null && col != 0 ? col : hdr ? 0xFFFFFFFF : 0xFF000000;
                s.cellBold[r][c] = hdr || (c < bolds.get(r).size() && bolds.get(r).get(c));
                Float sz = c < sizes.get(r).size() ? sizes.get(r).get(c) : null;
                s.cellSize[r][c] = sz != null && sz > 0 ? sz : 18;
            }
        }
        s.table = t;
        s.x = xf.tx(s.x);
        s.y = xf.ty(s.y);
        s.w = (long) (s.w * xf.sx);
        s.h = (long) (s.h * xf.sy);
        return s;
    }

    // ================================================================== blocos (para Word/HTML/etc.)

    private void buildBlocks(Doc doc) {
        boolean first = true;
        int n = 0;
        for (Doc.Slide slide : doc.slides) {
            n++;
            if (!first) doc.add(new Doc.PageBreak());
            first = false;
            List<Doc.Shape> shapes = new ArrayList<Doc.Shape>(slide.shapes);
            Collections.sort(shapes, new Comparator<Doc.Shape>() {
                @Override
                public int compare(Doc.Shape a, Doc.Shape b) {
                    if (a.isTitle != b.isTitle) return a.isTitle ? -1 : 1;
                    long dy = a.y - b.y;
                    if (Math.abs(dy) > 200000) return dy < 0 ? -1 : 1;
                    return a.x < b.x ? -1 : (a.x > b.x ? 1 : 0);
                }
            });
            boolean titled = false;
            for (Doc.Shape s : shapes) {
                if (s.kind == Doc.Shape.PICTURE && s.image != null) {
                    Doc.Image img = s.image;
                    img.widthPt = s.w / 12700f;
                    doc.add(img);
                } else if (s.kind == Doc.Shape.TABLE && s.table != null) {
                    doc.add(s.table);
                } else if (s.isTitle && !titled) {
                    StringBuilder sb = new StringBuilder();
                    for (Doc.Para pa : s.paras) {
                        if (sb.length() > 0) sb.append(' ');
                        sb.append(pa.text().replace('\n', ' '));
                    }
                    if (sb.toString().trim().length() > 0) {
                        doc.add(new Doc.Heading(2, sb.toString().trim()));
                        titled = true;
                        if (doc.title.equals("Documento")) doc.title = sb.toString().trim();
                    }
                } else {
                    for (Doc.Para pa : s.paras) {
                        if (pa.isBlank()) continue;
                        Doc.Para copy = new Doc.Para();
                        copy.align = pa.align == Doc.ALIGN_CENTER ? Doc.ALIGN_CENTER : Doc.ALIGN_LEFT;
                        copy.list = pa.list;
                        copy.listLevel = pa.listLevel;
                        copy.listIndex = pa.listIndex;
                        for (Doc.Run r : pa.runs) {
                            Doc.Run c = r.copyStyle(r.text);
                            c.size = 0;
                            c.font = null;
                            if ((c.color & 0xFFFFFF) == 0xFFFFFF || c.color == 0xFF000000) c.color = 0;
                            copy.runs.add(c);
                        }
                        doc.add(copy);
                    }
                }
            }
            if (!titled && shapes.isEmpty()) doc.add(new Doc.Para("(Slide " + n + ")"));
        }
    }
}
