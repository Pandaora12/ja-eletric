package br.pdfleitor.core.rich;

import org.xmlpull.v1.XmlPullParser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import br.pdfleitor.core.Util;

import static br.pdfleitor.core.Util.attr;
import static br.pdfleitor.core.Util.ln;

/**
 * Lê um .docx preservando o layout: estilos (com herança), padrões do
 * documento, tema, numeração, seções, cabeçalhos/rodapés, tabelas com estilos
 * condicionais, imagens e caixas de texto.
 */
public class DocxParser {

    // ================================================================== propriedades parciais

    /** Propriedades de parágrafo parciais (null = não definido). */
    static final class PP {
        Integer jc, lineRule, shd, ilvl;
        Float before, after, line, indL, indR, indFirst;
        Boolean beforeAuto, afterAuto, keepNext, keepLines, pageBreakBefore, widow, contextual;
        RDoc.Border bTop, bBottom, bLeft, bRight;
        List<RDoc.Tab> tabs;
        List<Float> clearTabs;
        String numId, styleId;
        RP mark;

        void over(PP o) {
            if (o == null) return;
            if (o.jc != null) jc = o.jc;
            if (o.lineRule != null) lineRule = o.lineRule;
            if (o.line != null) line = o.line;
            if (o.shd != null) shd = o.shd;
            if (o.ilvl != null) ilvl = o.ilvl;
            if (o.before != null) before = o.before;
            if (o.after != null) after = o.after;
            if (o.beforeAuto != null) beforeAuto = o.beforeAuto;
            if (o.afterAuto != null) afterAuto = o.afterAuto;
            if (o.indL != null) indL = o.indL;
            if (o.indR != null) indR = o.indR;
            if (o.indFirst != null) indFirst = o.indFirst;
            if (o.keepNext != null) keepNext = o.keepNext;
            if (o.keepLines != null) keepLines = o.keepLines;
            if (o.pageBreakBefore != null) pageBreakBefore = o.pageBreakBefore;
            if (o.widow != null) widow = o.widow;
            if (o.contextual != null) contextual = o.contextual;
            if (o.bTop != null) bTop = o.bTop;
            if (o.bBottom != null) bBottom = o.bBottom;
            if (o.bLeft != null) bLeft = o.bLeft;
            if (o.bRight != null) bRight = o.bRight;
            if (o.numId != null) numId = o.numId;
            if (o.tabs != null || o.clearTabs != null) {
                List<RDoc.Tab> merged = new ArrayList<RDoc.Tab>();
                if (tabs != null) merged.addAll(tabs);
                if (o.clearTabs != null) {
                    for (Float c : o.clearTabs) {
                        for (int i = merged.size() - 1; i >= 0; i--)
                            if (Math.abs(merged.get(i).pos - c) < 0.5f) merged.remove(i);
                    }
                }
                if (o.tabs != null) merged.addAll(o.tabs);
                tabs = merged;
            }
        }
    }

    /** Propriedades de texto parciais. */
    static final class RP {
        String font, fontTheme, rStyle;
        Float size, spacing;
        Boolean b, i, u, strike, caps, smallCaps, vanish;
        Integer color, highlight, shd, vert;

        void over(RP o) {
            if (o == null) return;
            if (o.font != null) {
                font = o.font;
                fontTheme = null;
            }
            if (o.fontTheme != null) {
                fontTheme = o.fontTheme;
                font = null;
            }
            if (o.size != null) size = o.size;
            if (o.spacing != null) spacing = o.spacing;
            if (o.b != null) b = o.b;
            if (o.i != null) i = o.i;
            if (o.u != null) u = o.u;
            if (o.strike != null) strike = o.strike;
            if (o.caps != null) caps = o.caps;
            if (o.smallCaps != null) smallCaps = o.smallCaps;
            if (o.vanish != null) vanish = o.vanish;
            if (o.color != null) color = o.color;
            if (o.highlight != null) highlight = o.highlight;
            if (o.shd != null) shd = o.shd;
            if (o.vert != null) vert = o.vert;
        }
    }

    static final class Borders {
        RDoc.Border top, left, bottom, right, insideH, insideV;

        void over(Borders o) {
            if (o == null) return;
            if (o.top != null) top = o.top;
            if (o.left != null) left = o.left;
            if (o.bottom != null) bottom = o.bottom;
            if (o.right != null) right = o.right;
            if (o.insideH != null) insideH = o.insideH;
            if (o.insideV != null) insideV = o.insideV;
        }
    }

    /** Marcador de "sem borda" (val=none/nil). */
    static final RDoc.Border NONE = new RDoc.Border();

    static final class Cond {
        PP pp;
        RP rp;
        Integer shd;
        Borders borders;
    }

    static final class Style {
        String id, type, basedOn;
        boolean isDefault;
        PP pp;
        RP rp;
        // tabela
        Borders tblBorders;
        Float marL, marR, marT, marB;
        Integer tcShd;
        final Map<String, Cond> conds = new HashMap<String, Cond>();
    }

    // ================================================================== numeração

    static final class Lvl {
        int start = 1;
        String fmt = "decimal", text = "%1.";
        String suff = "tab";
        PP pp;
        RP rp;
    }

    static final class Num {
        String abs;
        final Map<Integer, Integer> startOverride = new HashMap<Integer, Integer>();
        final Map<Integer, Lvl> lvlOverride = new HashMap<Integer, Lvl>();
    }

    // ================================================================== estado

    private Map<String, byte[]> zip;
    private final Map<String, Style> styles = new HashMap<String, Style>();
    private String defaultParaStyle, defaultTableStyle;
    private final PP docPP = new PP();
    private final RP docRP = new RP();
    private String themeMinor = "Calibri", themeMajor = "Calibri Light";
    private final Map<String, Lvl[]> abstracts = new HashMap<String, Lvl[]>();
    private final Map<String, Num> nums = new HashMap<String, Num>();
    private final Map<String, int[]> counters = new HashMap<String, int[]>();
    private final Set<String> seenNums = new HashSet<String>();
    private RDoc doc;
    private final Map<String, List<RDoc.Block>> partCache = new HashMap<String, List<RDoc.Block>>();

    /** Contexto do "part" sendo lido (relacionamentos próprios). */
    private static final class Part {
        Map<String, String> rels;
    }

    /** Contexto de célula de tabela (estilos condicionais). */
    private static final class TCtx {
        Style style;
        final List<Cond> conds = new ArrayList<Cond>();
    }

    public RDoc parse(byte[] data) throws Exception {
        zip = Util.unzip(data);
        String main = "word/document.xml";
        if (!zip.containsKey(main)) {
            for (String k : zip.keySet()) if (k.startsWith("word/document") && k.endsWith(".xml")) main = k;
        }
        if (!zip.containsKey(main)) throw new Exception("Documento Word inválido");
        doc = new RDoc();
        Part part = new Part();
        part.rels = Util.rels(zip, main);
        loadTheme(part.rels);
        loadSettings();
        loadStyles();
        loadNumbering();
        parseDocument(zip.get(main), part);
        return doc;
    }

    // ================================================================== partes auxiliares

    private void loadTheme(Map<String, String> rels) {
        String path = null;
        for (String t : rels.values()) if (t.contains("theme/")) path = t;
        if (path == null) path = "word/theme/theme1.xml";
        byte[] d = zip.get(path);
        if (d == null) return;
        try {
            XmlPullParser p = Util.parser(d);
            int ev;
            String section = null;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev != XmlPullParser.START_TAG) continue;
                String n = ln(p.getName());
                if (n.equals("majorFont") || n.equals("minorFont")) section = n;
                else if (n.equals("latin") && section != null) {
                    String tf = attr(p, "typeface");
                    if (tf != null && tf.length() > 0) {
                        if (section.equals("majorFont")) themeMajor = tf;
                        else themeMinor = tf;
                    }
                    section = null;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void loadSettings() {
        byte[] d = zip.get("word/settings.xml");
        if (d == null) return;
        try {
            XmlPullParser p = Util.parser(d);
            int ev;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && ln(p.getName()).equals("defaultTabStop")) {
                    Float v = twip(attr(p, "val"));
                    if (v != null && v > 1) doc.defaultTab = v;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void loadStyles() throws Exception {
        // padrões absolutos do Word quando não há docDefaults
        docRP.font = "Times New Roman";
        docRP.size = 10f;
        byte[] d = zip.get("word/styles.xml");
        if (d == null) return;
        XmlPullParser p = Util.parser(d);
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("rPrDefault")) {
                int dd = p.getDepth();
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.END_TAG && p.getDepth() == dd) break;
                    if (ev == XmlPullParser.START_TAG && ln(p.getName()).equals("rPr")) docRP.over(parseRPr(p));
                }
            } else if (n.equals("pPrDefault")) {
                int dd = p.getDepth();
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.END_TAG && p.getDepth() == dd) break;
                    if (ev == XmlPullParser.START_TAG && ln(p.getName()).equals("pPr")) docPP.over(parsePPr(p, null));
                }
            } else if (n.equals("style")) {
                Style s = parseStyle(p);
                if (s.id != null) {
                    styles.put(s.id, s);
                    if (s.isDefault && "paragraph".equals(s.type)) defaultParaStyle = s.id;
                    if (s.isDefault && "table".equals(s.type)) defaultTableStyle = s.id;
                }
            }
        }
    }

    private Style parseStyle(XmlPullParser p) throws Exception {
        Style s = new Style();
        s.id = attr(p, "styleId");
        s.type = attr(p, "type");
        s.isDefault = "1".equals(attr(p, "default")) || "true".equals(attr(p, "default"));
        int depth = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("basedOn")) s.basedOn = attr(p, "val");
            else if (n.equals("pPr")) s.pp = parsePPr(p, null);
            else if (n.equals("rPr")) s.rp = parseRPr(p);
            else if (n.equals("tblPr")) parseTblStylePr(p, s);
            else if (n.equals("tcPr")) {
                int dd = p.getDepth();
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.END_TAG && p.getDepth() == dd) break;
                    if (ev == XmlPullParser.START_TAG && ln(p.getName()).equals("shd")) s.tcShd = shd(p);
                }
            } else if (n.equals("tblStylePr")) {
                String type = attr(p, "type");
                Cond c = new Cond();
                int dd = p.getDepth();
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.END_TAG && p.getDepth() == dd) break;
                    if (ev != XmlPullParser.START_TAG) continue;
                    String m = ln(p.getName());
                    if (m.equals("pPr")) c.pp = parsePPr(p, null);
                    else if (m.equals("rPr")) c.rp = parseRPr(p);
                    else if (m.equals("tcPr")) {
                        int d3 = p.getDepth();
                        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                            if (ev == XmlPullParser.END_TAG && p.getDepth() == d3) break;
                            if (ev != XmlPullParser.START_TAG) continue;
                            String k = ln(p.getName());
                            if (k.equals("shd")) c.shd = shd(p);
                            else if (k.equals("tcBorders")) c.borders = parseBorders(p);
                        }
                    } else if (m.equals("tblPr")) {
                        int d3 = p.getDepth();
                        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                            if (ev == XmlPullParser.END_TAG && p.getDepth() == d3) break;
                            if (ev == XmlPullParser.START_TAG && ln(p.getName()).equals("tblBorders")) {
                                Borders b = parseBorders(p);
                                if (c.borders == null) c.borders = b;
                                else c.borders.over(b);
                            }
                        }
                    }
                }
                if (type != null) s.conds.put(type, c);
            }
        }
        return s;
    }

    private void parseTblStylePr(XmlPullParser p, Style s) throws Exception {
        int depth = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("tblBorders")) s.tblBorders = parseBorders(p);
            else if (n.equals("tblCellMar")) {
                Float[] m = parseMar(p);
                s.marT = m[0];
                s.marL = m[1];
                s.marB = m[2];
                s.marR = m[3];
            }
        }
    }

    private void loadNumbering() {
        byte[] d = zip.get("word/numbering.xml");
        if (d == null) return;
        try {
            XmlPullParser p = Util.parser(d);
            int ev;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev != XmlPullParser.START_TAG) continue;
                String n = ln(p.getName());
                if (n.equals("abstractNum")) {
                    String id = attr(p, "abstractNumId");
                    Lvl[] lv = new Lvl[9];
                    for (int i = 0; i < 9; i++) lv[i] = new Lvl();
                    int depth = p.getDepth();
                    while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                        if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
                        if (ev == XmlPullParser.START_TAG && ln(p.getName()).equals("lvl")) {
                            int il = intv(attr(p, "ilvl"), 0);
                            Lvl l = parseLvl(p);
                            if (il >= 0 && il < 9) lv[il] = l;
                        }
                    }
                    abstracts.put(id, lv);
                } else if (n.equals("num")) {
                    Num num = new Num();
                    String id = attr(p, "numId");
                    int depth = p.getDepth();
                    int curLvl = -1;
                    while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                        if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
                        if (ev != XmlPullParser.START_TAG) continue;
                        String m = ln(p.getName());
                        if (m.equals("abstractNumId")) num.abs = attr(p, "val");
                        else if (m.equals("lvlOverride")) curLvl = intv(attr(p, "ilvl"), 0);
                        else if (m.equals("startOverride") && curLvl >= 0) num.startOverride.put(curLvl, intv(attr(p, "val"), 1));
                        else if (m.equals("lvl") && curLvl >= 0) num.lvlOverride.put(curLvl, parseLvl(p));
                    }
                    nums.put(id, num);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private Lvl parseLvl(XmlPullParser p) throws Exception {
        Lvl l = new Lvl();
        int depth = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("start")) l.start = intv(attr(p, "val"), 1);
            else if (n.equals("numFmt")) l.fmt = attr(p, "val");
            else if (n.equals("lvlText")) l.text = attr(p, "val");
            else if (n.equals("suff")) l.suff = attr(p, "val");
            else if (n.equals("pPr")) l.pp = parsePPr(p, null);
            else if (n.equals("rPr")) l.rp = parseRPr(p);
        }
        if (l.text == null) l.text = "";
        return l;
    }

    // ================================================================== resolução de estilos

    private List<Style> chain(String id) {
        List<Style> out = new ArrayList<Style>();
        Set<String> seen = new HashSet<String>();
        while (id != null && !seen.contains(id)) {
            seen.add(id);
            Style s = styles.get(id);
            if (s == null) break;
            out.add(0, s);
            id = s.basedOn;
        }
        return out;
    }

    private PP styleChainPP(String id) {
        PP pp = new PP();
        for (Style s : chain(id)) pp.over(s.pp);
        return pp;
    }

    private RP styleChainRP(String id) {
        RP rp = new RP();
        for (Style s : chain(id)) rp.over(s.rp);
        return rp;
    }

    private RDoc.RProps resolve(RP rp) {
        RDoc.RProps r = new RDoc.RProps();
        if (rp.fontTheme != null) r.font = rp.fontTheme.startsWith("major") ? themeMajor : themeMinor;
        else r.font = rp.font != null ? rp.font : "Times New Roman";
        r.size = rp.size != null ? rp.size : 10f;
        r.bold = Boolean.TRUE.equals(rp.b);
        r.italic = Boolean.TRUE.equals(rp.i);
        r.underline = Boolean.TRUE.equals(rp.u);
        r.strike = Boolean.TRUE.equals(rp.strike);
        r.caps = Boolean.TRUE.equals(rp.caps);
        r.smallCaps = Boolean.TRUE.equals(rp.smallCaps);
        r.hidden = Boolean.TRUE.equals(rp.vanish);
        r.color = rp.color != null ? rp.color : 0xFF000000;
        r.highlight = rp.highlight != null ? rp.highlight : 0;
        r.shading = rp.shd != null ? rp.shd : 0;
        r.vertAlign = rp.vert != null ? rp.vert : 0;
        r.spacing = rp.spacing != null ? rp.spacing : 0;
        return r;
    }

    /** RP base de um parágrafo (padrões + estilos + tabela), sem formatação direta do texto. */
    private RP paraBaseRP(String pStyle, TCtx t) {
        RP rp = new RP();
        rp.over(docRP);
        String ps = pStyle != null && styles.containsKey(pStyle) ? pStyle : defaultParaStyle;
        // ordem da especificação: padrões < estilo de tabela < estilo de parágrafo < texto
        if (t != null) {
            if (t.style != null) for (Style s : chain(t.style.id)) rp.over(s.rp);
            for (Cond c : t.conds) rp.over(c.rp);
        }
        if (ps != null) rp.over(styleChainRP(ps));
        return rp;
    }

    // ================================================================== documento

    private void parseDocument(byte[] xml, Part part) throws Exception {
        XmlPullParser p = Util.parser(xml);
        int ev;
        RDoc.Section cur = new RDoc.Section();
        doc.sections.add(cur);
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev != XmlPullParser.START_TAG) continue;
            if (ln(p.getName()).equals("body")) {
                List<RDoc.Section> secs = new ArrayList<RDoc.Section>();
                secs.add(cur);
                parseBody(p, part, secs);
                break;
            }
        }
        // propaga cabeçalhos/rodapés não redefinidos
        RDoc.Section prev = null;
        for (RDoc.Section s : doc.sections) {
            if (prev != null) {
                if (s.header == null) s.header = prev.header;
                if (s.footer == null) s.footer = prev.footer;
                if (s.headerFirst == null) s.headerFirst = prev.headerFirst;
                if (s.footerFirst == null) s.footerFirst = prev.footerFirst;
            }
            prev = s;
        }
    }

    private void parseBody(XmlPullParser p, Part part, List<RDoc.Section> secs) throws Exception {
        int depth = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            RDoc.Section cur = doc.sections.get(doc.sections.size() - 1);
            if (n.equals("p")) {
                RDoc.Section[] sectOut = new RDoc.Section[1];
                List<RDoc.Block> out = new ArrayList<RDoc.Block>();
                parseParagraph(p, part, null, out, sectOut);
                cur.blocks.addAll(out);
                if (sectOut[0] != null) {
                    copySection(sectOut[0], cur);
                    RDoc.Section next = new RDoc.Section();
                    doc.sections.add(next);
                }
            } else if (n.equals("tbl")) {
                cur.blocks.add(parseTable(p, part));
            } else if (n.equals("sectPr")) {
                RDoc.Section s = parseSectPr(p, part);
                copySection(s, cur);
            } else if (n.equals("sdt") || n.equals("customXml") || n.equals("sdtContent") || n.equals("ins")
                    || n.equals("smartTag")) {
                // descer: continua o laço (filhos serão vistos)
            } else if (n.equals("del") || n.equals("sdtPr") || n.equals("sdtEndPr")) {
                skip(p);
            }
        }
        // remove seção final vazia criada após sectPr de parágrafo
        if (doc.sections.size() > 1) {
            RDoc.Section last = doc.sections.get(doc.sections.size() - 1);
            if (last.blocks.isEmpty() && !last.continuous && last.header == null && last.footer == null
                    && last.pageW == 595.3f && last.mLeft == 72) {
                doc.sections.remove(doc.sections.size() - 1);
            }
        }
    }

    private static void copySection(RDoc.Section from, RDoc.Section to) {
        to.pageW = from.pageW;
        to.pageH = from.pageH;
        to.mTop = from.mTop;
        to.mBottom = from.mBottom;
        to.mLeft = from.mLeft;
        to.mRight = from.mRight;
        to.mHeader = from.mHeader;
        to.mFooter = from.mFooter;
        to.titlePg = from.titlePg;
        to.continuous = from.continuous;
        to.pageStart = from.pageStart;
        if (from.header != null) to.header = from.header;
        if (from.footer != null) to.footer = from.footer;
        if (from.headerFirst != null) to.headerFirst = from.headerFirst;
        if (from.footerFirst != null) to.footerFirst = from.footerFirst;
    }

    private RDoc.Section parseSectPr(XmlPullParser p, Part part) throws Exception {
        RDoc.Section s = new RDoc.Section();
        int depth = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("pgSz")) {
                Float w = twip(attr(p, "w")), h = twip(attr(p, "h"));
                if (w != null && w > 50) s.pageW = w;
                if (h != null && h > 50) s.pageH = h;
            } else if (n.equals("pgMar")) {
                Float v;
                if ((v = twip(attr(p, "top"))) != null) s.mTop = Math.abs(v);
                if ((v = twip(attr(p, "bottom"))) != null) s.mBottom = Math.abs(v);
                if ((v = twip(attr(p, "left"))) != null) s.mLeft = v;
                if ((v = twip(attr(p, "right"))) != null) s.mRight = v;
                if ((v = twip(attr(p, "header"))) != null) s.mHeader = v;
                if ((v = twip(attr(p, "footer"))) != null) s.mFooter = v;
                Float gutter = twip(attr(p, "gutter"));
                if (gutter != null) s.mLeft += gutter;
            } else if (n.equals("type")) {
                s.continuous = "continuous".equals(attr(p, "val"));
            } else if (n.equals("titlePg")) {
                s.titlePg = bool(p);
            } else if (n.equals("pgNumType")) {
                String st = attr(p, "start");
                if (st != null) s.pageStart = intv(st, 1);
            } else if (n.equals("headerReference") || n.equals("footerReference")) {
                String type = attr(p, "type");
                String path = part.rels.get(Util.attrQ(p, "r:id"));
                List<RDoc.Block> blocks = path != null ? parsePart(path) : null;
                if (blocks == null) continue;
                boolean header = n.equals("headerReference");
                if ("first".equals(type)) {
                    if (header) s.headerFirst = blocks;
                    else s.footerFirst = blocks;
                } else if (!"even".equals(type)) {
                    if (header) s.header = blocks;
                    else s.footer = blocks;
                }
            }
        }
        return s;
    }

    private List<RDoc.Block> parsePart(String path) {
        if (partCache.containsKey(path)) return partCache.get(path);
        List<RDoc.Block> out = new ArrayList<RDoc.Block>();
        byte[] d = zip.get(path);
        if (d != null) {
            try {
                Part part = new Part();
                part.rels = Util.rels(zip, path);
                XmlPullParser p = Util.parser(d);
                int ev;
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG && (ln(p.getName()).equals("hdr") || ln(p.getName()).equals("ftr"))) {
                        parseBlocks(p, part, null, out);
                        break;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        partCache.put(path, out);
        return out;
    }

    /** Lê blocos (p, tbl) até o fim do elemento atual. */
    private void parseBlocks(XmlPullParser p, Part part, TCtx t, List<RDoc.Block> out) throws Exception {
        int depth = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("p")) parseParagraph(p, part, t, out, null);
            else if (n.equals("tbl")) out.add(parseTable(p, part));
            else if (n.equals("del") || n.equals("sdtPr") || n.equals("sdtEndPr")) skip(p);
        }
    }

    // ================================================================== parágrafo

    private static final class FieldState {
        StringBuilder instr = new StringBuilder();
        boolean separated;
        int kind;
        boolean emitted;
    }

    private void parseParagraph(XmlPullParser p, Part part, TCtx t, List<RDoc.Block> out, RDoc.Section[] sectOut) throws Exception {
        int depth = p.getDepth();
        PP direct = null;
        RDoc.Para para = new RDoc.Para();
        List<Object[]> runs = new ArrayList<Object[]>(); // {RP direct(rPr), Object content}
        List<FieldState> fields = new ArrayList<FieldState>();
        List<RDoc.Block> extraBlocks = new ArrayList<RDoc.Block>();
        RP runRP = null;
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG) {
                if (p.getDepth() == depth) break;
                if (ln(p.getName()).equals("r")) runRP = null;
                continue;
            }
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("pPr")) {
                RDoc.Section[] so = new RDoc.Section[1];
                direct = parsePPr(p, so);
                if (so[0] != null && sectOut != null) sectOut[0] = so[0];
                if (so[0] != null) {
                    // sectPr de parágrafo: precisa dos cabeçalhos com rels do part
                }
            } else if (n.equals("r")) {
                runRP = new RP();
            } else if (n.equals("rPr") && runRP != null) {
                runRP.over(parseRPr(p));
            } else if (n.equals("t") && runRP != null) {
                String text = p.nextText();
                if (inFieldInstr(fields)) continue;
                if (suppressedByField(fields)) continue;
                runs.add(new Object[]{runRP, text});
            } else if (n.equals("instrText")) {
                String s = p.nextText();
                if (!fields.isEmpty()) fields.get(fields.size() - 1).instr.append(s);
            } else if (n.equals("fldChar")) {
                String type = attr(p, "fldCharType");
                if ("begin".equals(type)) {
                    fields.add(new FieldState());
                } else if ("separate".equals(type) && !fields.isEmpty()) {
                    FieldState f = fields.get(fields.size() - 1);
                    f.separated = true;
                    f.kind = fieldKind(f.instr.toString());
                    if (f.kind != RDoc.FIELD_NONE) {
                        runs.add(new Object[]{runRP, Integer.valueOf(f.kind)});
                        f.emitted = true;
                    }
                } else if ("end".equals(type) && !fields.isEmpty()) {
                    FieldState f = fields.remove(fields.size() - 1);
                    if (!f.separated) {
                        int k = fieldKind(f.instr.toString());
                        if (k != RDoc.FIELD_NONE) runs.add(new Object[]{runRP, Integer.valueOf(k)});
                    }
                }
            } else if (n.equals("fldSimple")) {
                int k = fieldKind(attr(p, "instr"));
                if (k != RDoc.FIELD_NONE) {
                    runs.add(new Object[]{runRP != null ? runRP : new RP(), Integer.valueOf(k)});
                    skip(p);
                }
            } else if (n.equals("tab") && runRP != null) {
                if (!inFieldInstr(fields) && !suppressedByField(fields)) runs.add(new Object[]{runRP, "\t"});
            } else if (n.equals("ptab") && runRP != null) {
                runs.add(new Object[]{runRP, "\t"});
            } else if ((n.equals("br") || n.equals("cr")) && runRP != null) {
                String type = attr(p, "type");
                int bt = "page".equals(type) ? RDoc.BR_PAGE : "column".equals(type) ? RDoc.BR_COLUMN : RDoc.BR_LINE;
                runs.add(new Object[]{runRP, new RDoc.Break(bt, null)});
            } else if (n.equals("noBreakHyphen") && runRP != null) {
                runs.add(new Object[]{runRP, "‑"});
            } else if (n.equals("sym") && runRP != null) {
                runs.add(new Object[]{runRP, symbol(attr(p, "font"), attr(p, "char"))});
            } else if (n.equals("drawing") && runRP != null) {
                RDoc.Image img = parseDrawing(p, part, t);
                if (img != null) runs.add(new Object[]{runRP, img});
            } else if (n.equals("pict") && runRP != null) {
                RDoc.Image img = parsePict(p, part);
                if (img != null) runs.add(new Object[]{runRP, img});
            } else if (n.equals("Fallback")) {
                skip(p);
            } else if (n.equals("del") || n.equals("delText") || n.equals("footnoteReference")
                    || n.equals("endnoteReference") || n.equals("commentReference")) {
                if (!n.equals("footnoteReference") && !n.equals("endnoteReference") && !n.equals("commentReference")) skip(p);
            }
        }

        // ---- resolve propriedades do parágrafo
        PP pp = new PP();
        pp.over(docPP);
        String pStyle = direct != null ? direct.styleId : null;
        String ps = pStyle != null && styles.containsKey(pStyle) ? pStyle : defaultParaStyle;
        if (t != null) {
            if (t.style != null) for (Style s : chain(t.style.id)) pp.over(s.pp);
            for (Cond c : t.conds) pp.over(c.pp);
        }
        if (ps != null) pp.over(styleChainPP(ps));
        // numeração (do estilo ou direta)
        String numId = direct != null && direct.numId != null ? direct.numId : pp.numId;
        Integer ilvlI = direct != null && direct.ilvl != null ? direct.ilvl : pp.ilvl;
        int ilvl = ilvlI == null ? 0 : Math.max(0, Math.min(8, ilvlI));
        Lvl lvl = null;
        if (numId != null && !numId.equals("0") && nums.containsKey(numId)) {
            lvl = level(numId, ilvl);
            if (lvl != null) pp.over(lvl.pp);
        }
        pp.over(direct);

        RP base = paraBaseRP(ps == null ? null : ps, t);
        // aplica estilo do parágrafo novamente se ele não é o padrão (já incluído em paraBaseRP)
        fillPara(para, pp, ps);
        RP markRP = new RP();
        markRP.over(base);
        if (direct != null && direct.mark != null) markRP.over(direct.mark);
        para.mark = resolve(markRP);

        // numeração: texto
        if (lvl != null && !"none".equals(lvl.fmt)) {
            String text = listText(numId, ilvl, lvl);
            if (text.length() > 0) {
                para.listText = text;
                RP lrp = new RP();
                lrp.over(markRP);
                lrp.u = null;
                lrp.over(lvl.rp);
                RDoc.RProps lp = resolve(lrp);
                if ("bullet".equals(lvl.fmt)) {
                    para.listText = bullet(lp.font, text);
                    if (isSymbolFont(lp.font)) lp.font = "Arial";
                }
                para.listProps = lp;
                para.listTab = !"nothing".equals(lvl.suff) && !"space".equals(lvl.suff);
                if ("space".equals(lvl.suff)) para.listText = para.listText + " ";
            }
        }

        // runs
        for (Object[] r : runs) {
            RP rp = new RP();
            rp.over(base);
            RP d = (RP) r[0];
            if (d != null && d.rStyle != null) rp.over(styleChainRP(d.rStyle));
            rp.over(d);
            RDoc.RProps props = resolve(rp);
            Object c = r[1];
            if (c instanceof String) {
                if (props.hidden) continue;
                String s = (String) c;
                if (isSymbolFont(props.font)) {
                    s = mapSymbols(s);
                    props.font = "Arial";
                }
                addText(para, s, props);
            } else if (c instanceof Integer) {
                RDoc.Text tx = new RDoc.Text("1", props);
                tx.field = (Integer) c;
                para.inlines.add(tx);
            } else if (c instanceof RDoc.Break) {
                ((RDoc.Break) c).p = props;
                para.inlines.add((RDoc.Inline) c);
            } else if (c instanceof RDoc.Image) {
                para.inlines.add((RDoc.Inline) c);
            }
        }
        if (Boolean.TRUE.equals(pp.pageBreakBefore)) para.pageBreakBefore = true;
        out.add(para);
        out.addAll(extraBlocks);
        if (sectOut != null && sectOut[0] != null) {
            para.sectionEnd = true;
            // sectPr de parágrafo pode ter header/footer com r:id do documento
            fixSectionRefs(sectOut[0], part);
        }
    }

    /** As referências de cabeçalho no sectPr do parágrafo são lidas no parsePPr sem rels; refaz aqui. */
    private void fixSectionRefs(RDoc.Section s, Part part) {
        if (s.header != null || s.footer != null) return;
        List<String[]> refs = pendingRefs;
        for (String[] ref : refs) {
            String path = part.rels.get(ref[2]);
            List<RDoc.Block> blocks = path != null ? parsePart(path) : null;
            if (blocks == null) continue;
            boolean header = ref[0].equals("h");
            if ("first".equals(ref[1])) {
                if (header) s.headerFirst = blocks;
                else s.footerFirst = blocks;
            } else if (!"even".equals(ref[1])) {
                if (header) s.header = blocks;
                else s.footer = blocks;
            }
        }
        pendingRefs = new ArrayList<String[]>();
    }

    private List<String[]> pendingRefs = new ArrayList<String[]>();

    private static boolean inFieldInstr(List<FieldState> f) {
        return !f.isEmpty() && !f.get(f.size() - 1).separated;
    }

    private static boolean suppressedByField(List<FieldState> f) {
        for (FieldState s : f) if (s.separated && s.emitted) return true;
        return false;
    }

    private static int fieldKind(String instr) {
        if (instr == null) return RDoc.FIELD_NONE;
        String s = instr.trim().toUpperCase();
        if (s.startsWith("PAGE") && !s.startsWith("PAGEREF")) return RDoc.FIELD_PAGE;
        if (s.startsWith("NUMPAGES") || s.startsWith("SECTIONPAGES")) return RDoc.FIELD_NUMPAGES;
        return RDoc.FIELD_NONE;
    }

    private static void addText(RDoc.Para para, String s, RDoc.RProps props) {
        if (s.isEmpty()) return;
        if (!para.inlines.isEmpty()) {
            RDoc.Inline last = para.inlines.get(para.inlines.size() - 1);
            if (last instanceof RDoc.Text && ((RDoc.Text) last).field == RDoc.FIELD_NONE && ((RDoc.Text) last).p.sameAs(props)) {
                ((RDoc.Text) last).text += s;
                return;
            }
        }
        para.inlines.add(new RDoc.Text(s, props));
    }

    private void fillPara(RDoc.Para para, PP pp, String styleId) {
        para.styleId = styleId;
        para.align = pp.jc != null ? pp.jc : RDoc.AL_LEFT;
        para.before = pp.before != null ? pp.before : 0;
        para.after = pp.after != null ? pp.after : 0;
        if (Boolean.TRUE.equals(pp.beforeAuto)) para.before = 14;
        if (Boolean.TRUE.equals(pp.afterAuto)) para.after = 14;
        para.lineRule = pp.lineRule != null ? pp.lineRule : RDoc.LINE_AUTO;
        para.line = pp.line != null ? pp.line : 1f;
        if (para.lineRule == RDoc.LINE_AUTO && pp.line == null) para.line = 1f;
        para.indLeft = pp.indL != null ? pp.indL : 0;
        para.indRight = pp.indR != null ? pp.indR : 0;
        para.indFirst = pp.indFirst != null ? pp.indFirst : 0;
        para.keepNext = Boolean.TRUE.equals(pp.keepNext);
        para.keepLines = Boolean.TRUE.equals(pp.keepLines);
        para.pageBreakBefore = Boolean.TRUE.equals(pp.pageBreakBefore);
        para.widowControl = pp.widow == null || pp.widow;
        para.contextual = Boolean.TRUE.equals(pp.contextual);
        para.shading = pp.shd != null ? pp.shd : 0;
        para.bTop = pp.bTop == NONE ? null : pp.bTop;
        para.bBottom = pp.bBottom == NONE ? null : pp.bBottom;
        para.bLeft = pp.bLeft == NONE ? null : pp.bLeft;
        para.bRight = pp.bRight == NONE ? null : pp.bRight;
        if (pp.tabs != null) para.tabs.addAll(pp.tabs);
    }

    // ================================================================== numeração

    private Lvl level(String numId, int ilvl) {
        Num num = nums.get(numId);
        if (num == null) return null;
        if (num.lvlOverride.containsKey(ilvl)) return num.lvlOverride.get(ilvl);
        Lvl[] lv = abstracts.get(num.abs);
        return lv == null ? null : lv[ilvl];
    }

    private String listText(String numId, int ilvl, Lvl lvl) {
        Num num = nums.get(numId);
        String key = num.abs != null ? num.abs : numId;
        int[] c = counters.get(key);
        if (c == null) {
            c = new int[9];
            for (int i = 0; i < 9; i++) c[i] = Integer.MIN_VALUE;
            counters.put(key, c);
        }
        if (!seenNums.contains(numId)) {
            seenNums.add(numId);
            for (Map.Entry<Integer, Integer> e : num.startOverride.entrySet()) {
                int l = e.getKey();
                if (l >= 0 && l < 9) c[l] = e.getValue() - 1;
            }
        }
        if (c[ilvl] == Integer.MIN_VALUE) c[ilvl] = lvl.start;
        else c[ilvl]++;
        for (int l = ilvl + 1; l < 9; l++) c[l] = Integer.MIN_VALUE;
        if ("bullet".equals(lvl.fmt)) return lvl.text;
        StringBuilder sb = new StringBuilder();
        String t = lvl.text;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch == '%' && i + 1 < t.length() && Character.isDigit(t.charAt(i + 1))) {
                int l = t.charAt(i + 1) - '1';
                i++;
                if (l < 0 || l > 8) continue;
                Lvl ll = level(numId, l);
                int v = c[l] == Integer.MIN_VALUE ? (ll != null ? ll.start : 1) : c[l];
                sb.append(format(v, ll != null ? ll.fmt : "decimal"));
            } else sb.append(ch);
        }
        return sb.toString();
    }

    static String format(int v, String fmt) {
        if (fmt == null) fmt = "decimal";
        switch (fmt) {
            case "lowerLetter": return letters(v).toLowerCase();
            case "upperLetter": return letters(v);
            case "lowerRoman": return roman(v).toLowerCase();
            case "upperRoman": return roman(v);
            case "decimalZero": return v < 10 ? "0" + v : String.valueOf(v);
            case "ordinal": return v + "º";
            case "none": return "";
            default: return String.valueOf(v);
        }
    }

    static String letters(int v) {
        if (v <= 0) return "A";
        int n = (v - 1) % 26;
        int rep = (v - 1) / 26 + 1;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rep; i++) sb.append((char) ('A' + n));
        return sb.toString();
    }

    static String roman(int v) {
        if (v <= 0 || v >= 4000) return String.valueOf(v);
        int[] val = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
        String[] sym = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < val.length; i++) while (v >= val[i]) {
            sb.append(sym[i]);
            v -= val[i];
        }
        return sb.toString();
    }

    static boolean isSymbolFont(String f) {
        if (f == null) return false;
        String l = f.toLowerCase();
        return l.startsWith("symbol") || l.startsWith("wingdings") || l.startsWith("webdings");
    }

    static String bullet(String font, String text) {
        if (text == null || text.isEmpty()) return "•";
        char ch = text.charAt(0);
        String f = font == null ? "" : font.toLowerCase();
        if (f.startsWith("wingdings")) {
            int c = ch >= 0xF000 ? ch - 0xF000 : ch;
            switch (c) {
                case 0xA7: return "▪";
                case 0xFC: return "✓";
                case 0xD8: return "➢";
                case 0x76: return "❖";
                case 0x6E: return "■";
                case 0x71: return "❑";
                case 0xA8: return "◻";
                case 0x9F: return "•";
                default: return "▪";
            }
        }
        if (f.startsWith("symbol")) return "•";
        if ((ch == 'o') && f.contains("courier")) return "o";
        if (ch == '' || ch == '') return "•";
        return text;
    }

    private static String mapSymbols(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            int c = ch >= 0xF000 && ch <= 0xF0FF ? ch - 0xF000 : ch;
            switch (c) {
                case 0xB7: sb.append('•'); break;
                case 0xA7: sb.append('▪'); break;
                case 0xFC: sb.append('✓'); break;
                case 0xFB: sb.append('✗'); break;
                case 0xD8: sb.append('➢'); break;
                case 0x6C: sb.append('●'); break;
                case 0x6E: sb.append('■'); break;
                case 0xE0: sb.append('→'); break;
                case 0xE8: sb.append('→'); break;
                default: sb.append(c < 0x20 ? ' ' : (char) c);
            }
        }
        return sb.toString();
    }

    private static String symbol(String font, String hex) {
        if (hex == null) return "";
        try {
            char ch = (char) Integer.parseInt(hex, 16);
            if (isSymbolFont(font)) return mapSymbols(String.valueOf(ch));
            return String.valueOf(ch);
        } catch (Exception e) {
            return "";
        }
    }

    // ================================================================== pPr / rPr

    private PP parsePPr(XmlPullParser p, RDoc.Section[] sectOut) throws Exception {
        PP pp = new PP();
        int depth = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("pStyle")) pp.styleId = attr(p, "val");
            else if (n.equals("jc")) {
                String v = attr(p, "val");
                if ("center".equals(v)) pp.jc = RDoc.AL_CENTER;
                else if ("right".equals(v) || "end".equals(v)) pp.jc = RDoc.AL_RIGHT;
                else if ("both".equals(v) || "distribute".equals(v) || "thaiDistribute".equals(v)) pp.jc = RDoc.AL_JUSTIFY;
                else pp.jc = RDoc.AL_LEFT;
            } else if (n.equals("spacing")) {
                Float v;
                if ((v = twip(attr(p, "before"))) != null) pp.before = v;
                if ((v = twip(attr(p, "after"))) != null) pp.after = v;
                String ba = attr(p, "beforeAutospacing"), aa = attr(p, "afterAutospacing");
                if (ba != null) pp.beforeAuto = ba.equals("1") || ba.equals("true");
                if (aa != null) pp.afterAuto = aa.equals("1") || aa.equals("true");
                String line = attr(p, "line");
                String rule = attr(p, "lineRule");
                if (line != null) {
                    float lv = floatv(line, 240);
                    if ("exact".equals(rule)) {
                        pp.lineRule = RDoc.LINE_EXACT;
                        pp.line = Math.abs(lv) / 20f;
                    } else if ("atLeast".equals(rule)) {
                        pp.lineRule = RDoc.LINE_ATLEAST;
                        pp.line = lv / 20f;
                    } else {
                        pp.lineRule = RDoc.LINE_AUTO;
                        pp.line = lv / 240f;
                    }
                }
            } else if (n.equals("ind")) {
                Float v;
                if ((v = twip(attr(p, "left"))) != null) pp.indL = v;
                if ((v = twip(attr(p, "start"))) != null) pp.indL = v;
                if ((v = twip(attr(p, "right"))) != null) pp.indR = v;
                if ((v = twip(attr(p, "end"))) != null) pp.indR = v;
                if ((v = twip(attr(p, "firstLine"))) != null) pp.indFirst = v;
                if ((v = twip(attr(p, "hanging"))) != null) pp.indFirst = -v;
            } else if (n.equals("keepNext")) pp.keepNext = bool(p);
            else if (n.equals("keepLines")) pp.keepLines = bool(p);
            else if (n.equals("pageBreakBefore")) pp.pageBreakBefore = bool(p);
            else if (n.equals("widowControl")) pp.widow = bool(p);
            else if (n.equals("contextualSpacing")) pp.contextual = bool(p);
            else if (n.equals("shd")) pp.shd = shd(p);
            else if (n.equals("pBdr")) {
                Borders b = parseBorders(p);
                pp.bTop = b.top;
                pp.bBottom = b.bottom;
                pp.bLeft = b.left;
                pp.bRight = b.right;
            } else if (n.equals("tabs")) {
                pp.tabs = new ArrayList<RDoc.Tab>();
                int dd = p.getDepth();
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.END_TAG && p.getDepth() == dd) break;
                    if (ev != XmlPullParser.START_TAG || !ln(p.getName()).equals("tab")) continue;
                    String val = attr(p, "val");
                    Float pos = twip(attr(p, "pos"));
                    if (pos == null) continue;
                    if ("clear".equals(val)) {
                        if (pp.clearTabs == null) pp.clearTabs = new ArrayList<Float>();
                        pp.clearTabs.add(pos);
                        continue;
                    }
                    RDoc.Tab tab = new RDoc.Tab();
                    tab.pos = pos;
                    tab.align = "center".equals(val) ? 1 : ("right".equals(val) || "end".equals(val)) ? 2 : "decimal".equals(val) ? 3 : 0;
                    String leader = attr(p, "leader");
                    tab.leader = "dot".equals(leader) ? '.' : "hyphen".equals(leader) ? '-' : ("underscore".equals(leader) || "heavy".equals(leader)) ? '_' : 0;
                    pp.tabs.add(tab);
                }
            } else if (n.equals("numPr")) {
                int dd = p.getDepth();
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.END_TAG && p.getDepth() == dd) break;
                    if (ev != XmlPullParser.START_TAG) continue;
                    String m = ln(p.getName());
                    if (m.equals("numId")) pp.numId = attr(p, "val");
                    else if (m.equals("ilvl")) pp.ilvl = intv(attr(p, "val"), 0);
                }
            } else if (n.equals("rPr")) {
                pp.mark = parseRPr(p);
            } else if (n.equals("sectPr")) {
                if (sectOut != null) {
                    sectOut[0] = parseSectPrDeferred(p);
                } else skip(p);
            } else if (n.equals("outlineLvl") || n.equals("framePr")) {
                // ignorado
            }
        }
        return pp;
    }

    /** sectPr dentro de pPr: cabeçalhos resolvidos depois (precisam das rels do part). */
    private RDoc.Section parseSectPrDeferred(XmlPullParser p) throws Exception {
        Part fake = new Part();
        fake.rels = new HashMap<String, String>();
        int depthBefore = p.getDepth();
        // lemos manualmente para capturar as referências
        RDoc.Section s = new RDoc.Section();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depthBefore) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("headerReference") || n.equals("footerReference")) {
                pendingRefs.add(new String[]{n.equals("headerReference") ? "h" : "f", attr(p, "type") == null ? "default" : attr(p, "type"),
                        Util.attrQ(p, "r:id")});
            } else if (n.equals("pgSz")) {
                Float w = twip(attr(p, "w")), h = twip(attr(p, "h"));
                if (w != null && w > 50) s.pageW = w;
                if (h != null && h > 50) s.pageH = h;
            } else if (n.equals("pgMar")) {
                Float v;
                if ((v = twip(attr(p, "top"))) != null) s.mTop = Math.abs(v);
                if ((v = twip(attr(p, "bottom"))) != null) s.mBottom = Math.abs(v);
                if ((v = twip(attr(p, "left"))) != null) s.mLeft = v;
                if ((v = twip(attr(p, "right"))) != null) s.mRight = v;
                if ((v = twip(attr(p, "header"))) != null) s.mHeader = v;
                if ((v = twip(attr(p, "footer"))) != null) s.mFooter = v;
            } else if (n.equals("type")) {
                s.continuous = "continuous".equals(attr(p, "val"));
            } else if (n.equals("titlePg")) {
                s.titlePg = bool(p);
            } else if (n.equals("pgNumType")) {
                String st = attr(p, "start");
                if (st != null) s.pageStart = intv(st, 1);
            }
        }
        return s;
    }

    private RP parseRPr(XmlPullParser p) throws Exception {
        RP rp = new RP();
        int depth = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            switch (n) {
                case "rStyle": rp.rStyle = attr(p, "val"); break;
                case "rFonts": {
                    String a = attr(p, "ascii");
                    if (a == null) a = attr(p, "hAnsi");
                    String th = attr(p, "asciiTheme");
                    if (th == null) th = attr(p, "hAnsiTheme");
                    if (th != null) rp.fontTheme = th;
                    else if (a != null) rp.font = a;
                    break;
                }
                case "sz": {
                    String v = attr(p, "val");
                    if (v != null) rp.size = floatv(v, 20) / 2f;
                    break;
                }
                case "b": rp.b = bool(p); break;
                case "i": rp.i = bool(p); break;
                case "u": {
                    String v = attr(p, "val");
                    rp.u = v == null || !(v.equals("none") || v.equals("0"));
                    break;
                }
                case "strike":
                case "dstrike": rp.strike = bool(p); break;
                case "caps": rp.caps = bool(p); break;
                case "smallCaps": rp.smallCaps = bool(p); break;
                case "vanish": rp.vanish = bool(p); break;
                case "color": {
                    String v = attr(p, "val");
                    if (v != null && !v.equals("auto")) {
                        int c = Util.parseColor(v);
                        if (c != 0) rp.color = c;
                    } else if ("auto".equals(v)) rp.color = 0xFF000000;
                    break;
                }
                case "highlight": rp.highlight = highlight(attr(p, "val")); break;
                case "shd": rp.shd = shd(p); break;
                case "vertAlign": {
                    String v = attr(p, "val");
                    rp.vert = "superscript".equals(v) ? 1 : "subscript".equals(v) ? 2 : 0;
                    break;
                }
                case "spacing": {
                    Float v = twip(attr(p, "val"));
                    if (v != null) rp.spacing = v;
                    break;
                }
                default: break;
            }
        }
        return rp;
    }

    // ================================================================== tabelas

    private RDoc.Table parseTable(XmlPullParser p, Part part) throws Exception {
        RDoc.Table t = new RDoc.Table();
        int depth = p.getDepth();
        int ev;
        Style tstyle = null;
        Borders directBorders = null;
        Float[] directMar = null;
        int look = 0x0020 | 0x0080 | 0x0400; // padrão do Word (04A0)
        List<Float> grid = new ArrayList<Float>();
        int rowIndex = 0;
        List<int[]> cellPositions = new ArrayList<int[]>();
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("tblPr")) {
                int dd = p.getDepth();
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.END_TAG && p.getDepth() == dd) break;
                    if (ev != XmlPullParser.START_TAG) continue;
                    String m = ln(p.getName());
                    if (m.equals("tblStyle")) tstyle = styles.get(attr(p, "val"));
                    else if (m.equals("jc")) {
                        String v = attr(p, "val");
                        t.align = "center".equals(v) ? 1 : ("right".equals(v) || "end".equals(v)) ? 2 : 0;
                    } else if (m.equals("tblInd")) {
                        Float v = twip(attr(p, "w"));
                        if (v != null && !"pct".equals(attr(p, "type"))) t.indent = v;
                    } else if (m.equals("tblBorders")) directBorders = parseBorders(p);
                    else if (m.equals("tblCellMar")) directMar = parseMar(p);
                    else if (m.equals("tblLook")) look = parseLook(p);
                }
            } else if (n.equals("tblGrid")) {
                int dd = p.getDepth();
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.END_TAG && p.getDepth() == dd) break;
                    if (ev == XmlPullParser.START_TAG && ln(p.getName()).equals("gridCol")) {
                        Float w = twip(attr(p, "w"));
                        grid.add(w == null ? 0f : w);
                    }
                }
            } else if (n.equals("tr")) {
                if (tstyle == null && defaultTableStyle != null) tstyle = styles.get(defaultTableStyle);
                // margens e bordas efetivas
                Style chainMerged = mergeTableStyle(tstyle);
                Borders tb = new Borders();
                if (chainMerged != null && chainMerged.tblBorders != null) tb.over(chainMerged.tblBorders);
                tb.over(directBorders);
                if (chainMerged != null) {
                    if (chainMerged.marL != null) t.cellMarL = chainMerged.marL;
                    if (chainMerged.marR != null) t.cellMarR = chainMerged.marR;
                    if (chainMerged.marT != null) t.cellMarT = chainMerged.marT;
                    if (chainMerged.marB != null) t.cellMarB = chainMerged.marB;
                }
                if (directMar != null) {
                    if (directMar[0] != null) t.cellMarT = directMar[0];
                    if (directMar[1] != null) t.cellMarL = directMar[1];
                    if (directMar[2] != null) t.cellMarB = directMar[2];
                    if (directMar[3] != null) t.cellMarR = directMar[3];
                }
                RDoc.Row row = parseRow(p, part, chainMerged, tb, look, rowIndex, grid.size(), cellPositions);
                t.rows.add(row);
                rowIndex++;
            }
        }
        t.grid = new float[grid.size()];
        for (int i = 0; i < grid.size(); i++) t.grid[i] = grid.get(i);
        // última linha: borda inferior da tabela + condicional lastRow
        if (!t.rows.isEmpty()) {
            Style chainMerged = mergeTableStyle(tstyle);
            Borders tb = new Borders();
            if (chainMerged != null && chainMerged.tblBorders != null) tb.over(chainMerged.tblBorders);
            tb.over(directBorders);
            RDoc.Row last = t.rows.get(t.rows.size() - 1);
            for (RDoc.Cell c : last.cells) {
                if (c.bottom == null || c.bottom == tb.insideH || bottomFromInside(c)) c.bottom = edge(tb.bottom);
            }
            if ((look & 0x0040) != 0 && chainMerged != null && chainMerged.conds.containsKey("lastRow") && t.rows.size() > 1) {
                Cond cond = chainMerged.conds.get("lastRow");
                for (RDoc.Cell c : last.cells) {
                    if (cond.shd != null) c.shading = cond.shd;
                    if (cond.rp != null) applyRP(c.blocks, cond.rp);
                }
            }
        }
        return t;
    }

    private static boolean bottomFromInside(RDoc.Cell c) {
        return false;
    }

    private void applyRP(List<RDoc.Block> blocks, RP rp) {
        for (RDoc.Block b : blocks) {
            if (!(b instanceof RDoc.Para)) continue;
            for (RDoc.Inline i : ((RDoc.Para) b).inlines) {
                if (i instanceof RDoc.Text) {
                    RDoc.RProps p = ((RDoc.Text) i).p;
                    if (rp.b != null) p.bold = rp.b;
                    if (rp.i != null) p.italic = rp.i;
                    if (rp.color != null) p.color = rp.color;
                }
            }
        }
    }

    private Style mergeTableStyle(Style s) {
        if (s == null) return null;
        Style m = new Style();
        m.id = s.id;
        for (Style x : chain(s.id)) {
            if (x.tblBorders != null) {
                if (m.tblBorders == null) m.tblBorders = new Borders();
                m.tblBorders.over(x.tblBorders);
            }
            if (x.marL != null) m.marL = x.marL;
            if (x.marR != null) m.marR = x.marR;
            if (x.marT != null) m.marT = x.marT;
            if (x.marB != null) m.marB = x.marB;
            if (x.tcShd != null) m.tcShd = x.tcShd;
            for (Map.Entry<String, Cond> e : x.conds.entrySet()) {
                Cond c = m.conds.get(e.getKey());
                if (c == null) {
                    c = new Cond();
                    m.conds.put(e.getKey(), c);
                }
                Cond o = e.getValue();
                if (o.pp != null) {
                    if (c.pp == null) c.pp = new PP();
                    c.pp.over(o.pp);
                }
                if (o.rp != null) {
                    if (c.rp == null) c.rp = new RP();
                    c.rp.over(o.rp);
                }
                if (o.shd != null) c.shd = o.shd;
                if (o.borders != null) {
                    if (c.borders == null) c.borders = new Borders();
                    c.borders.over(o.borders);
                }
            }
        }
        return m;
    }

    private RDoc.Row parseRow(XmlPullParser p, Part part, Style ts, Borders tb, int look, int rowIndex, int nCols,
                              List<int[]> unused) throws Exception {
        RDoc.Row row = new RDoc.Row();
        int depth = p.getDepth();
        int ev;
        int col = 0;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("trPr")) {
                int dd = p.getDepth();
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.END_TAG && p.getDepth() == dd) break;
                    if (ev != XmlPullParser.START_TAG) continue;
                    String m = ln(p.getName());
                    if (m.equals("trHeight")) {
                        Float v = twip(attr(p, "val"));
                        if (v != null) row.height = v;
                        row.exact = "exact".equals(attr(p, "hRule"));
                    } else if (m.equals("tblHeader")) row.header = bool(p);
                    else if (m.equals("cantSplit")) row.cantSplit = bool(p);
                    else if (m.equals("gridBefore")) {
                        int gb = intv(attr(p, "val"), 0);
                        if (gb > 0) {
                            RDoc.Cell empty = new RDoc.Cell();
                            empty.span = gb;
                            row.cells.add(empty);
                            col += gb;
                        }
                    }
                }
            } else if (n.equals("tc")) {
                RDoc.Cell cell = parseCell(p, part, ts, tb, look, rowIndex, col, nCols);
                row.cells.add(cell);
                col += Math.max(1, cell.span);
            } else if (n.equals("sdt") || n.equals("customXml") || n.equals("sdtContent")) {
                // desce
            } else if (n.equals("sdtPr")) skip(p);
        }
        return row;
    }

    private RDoc.Cell parseCell(XmlPullParser p, Part part, Style ts, Borders tb, int look, int r, int c, int nCols) throws Exception {
        RDoc.Cell cell = new RDoc.Cell();
        Borders direct = null;
        Integer directShd = null;
        Float[] mar = null;
        int depth = p.getDepth();
        int ev;
        // lê tcPr primeiro (sempre vem antes do conteúdo)
        List<RDoc.Block> blocks = cell.blocks;
        TCtx tctx = new TCtx();
        boolean ctxReady = false;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("tcPr")) {
                int dd = p.getDepth();
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.END_TAG && p.getDepth() == dd) break;
                    if (ev != XmlPullParser.START_TAG) continue;
                    String m = ln(p.getName());
                    if (m.equals("gridSpan")) cell.span = Math.max(1, intv(attr(p, "val"), 1));
                    else if (m.equals("vMerge")) cell.vMerge = "restart".equals(attr(p, "val")) ? RDoc.VM_RESTART : RDoc.VM_CONTINUE;
                    else if (m.equals("tcBorders")) direct = parseBorders(p);
                    else if (m.equals("shd")) directShd = shd(p);
                    else if (m.equals("vAlign")) {
                        String v = attr(p, "val");
                        cell.vAlign = "center".equals(v) ? 1 : "bottom".equals(v) ? 2 : 0;
                    } else if (m.equals("tcMar")) mar = parseMar(p);
                }
            } else if (n.equals("p") || n.equals("tbl") || n.equals("sdt")) {
                if (!ctxReady) {
                    buildCellCtx(tctx, ts, look, r, c, cell.span, nCols);
                    ctxReady = true;
                }
                if (n.equals("p")) parseParagraph(p, part, tctx, blocks, null);
                else if (n.equals("tbl")) blocks.add(parseTable(p, part));
            }
        }
        if (!ctxReady) buildCellCtx(tctx, ts, look, r, c, cell.span, nCols);
        // sombreamento
        if (ts != null && ts.tcShd != null) cell.shading = ts.tcShd;
        for (Cond cd : tctx.conds) if (cd.shd != null) cell.shading = cd.shd;
        if (directShd != null) cell.shading = directShd;
        // bordas: tabela -> condicional -> direta
        boolean lastCol = c + cell.span >= nCols;
        RDoc.Border top = r == 0 ? tb.top : tb.insideH;
        RDoc.Border bottom = tb.insideH;
        RDoc.Border left = c == 0 ? tb.left : tb.insideV;
        RDoc.Border right = lastCol ? tb.right : tb.insideV;
        for (Cond cd : tctx.conds) {
            if (cd.borders == null) continue;
            if (cd.borders.top != null) top = cd.borders.top;
            if (cd.borders.bottom != null) bottom = cd.borders.bottom;
            if (cd.borders.left != null) left = cd.borders.left;
            if (cd.borders.right != null) right = cd.borders.right;
            if (cd.borders.insideV != null) {
                if (c > 0) left = cd.borders.insideV;
                if (!lastCol) right = cd.borders.insideV;
            }
        }
        if (direct != null) {
            if (direct.top != null) top = direct.top;
            if (direct.bottom != null) bottom = direct.bottom;
            if (direct.left != null) left = direct.left;
            if (direct.right != null) right = direct.right;
        }
        cell.top = edge(top);
        cell.bottom = edge(bottom);
        cell.left = edge(left);
        cell.right = edge(right);
        if (mar != null) {
            cell.marT = mar[0];
            cell.marL = mar[1];
            cell.marB = mar[2];
            cell.marR = mar[3];
        }
        if (cell.blocks.isEmpty()) {
            RDoc.Para empty = new RDoc.Para();
            empty.mark = resolve(paraBaseRP(null, tctx));
            cell.blocks.add(empty);
        }
        return cell;
    }

    private static RDoc.Border edge(RDoc.Border b) {
        return b == null || b == NONE ? null : b;
    }

    private void buildCellCtx(TCtx t, Style ts, int look, int r, int c, int span, int nCols) {
        t.style = ts;
        if (ts == null) return;
        boolean firstRow = (look & 0x0020) != 0, firstCol = (look & 0x0080) != 0, lastCol = (look & 0x0100) != 0;
        boolean hBand = (look & 0x0200) == 0, vBand = (look & 0x0400) == 0;
        if (vBand) {
            int ci = firstCol ? c - 1 : c;
            if (ci >= 0) add(t, ts, ci % 2 == 0 ? "band1Vert" : "band2Vert");
        }
        if (hBand) {
            int ri = firstRow ? r - 1 : r;
            if (ri >= 0) add(t, ts, ri % 2 == 0 ? "band1Horz" : "band2Horz");
        }
        if (firstCol && c == 0) add(t, ts, "firstCol");
        if (lastCol && c + span >= nCols) add(t, ts, "lastCol");
        if (firstRow && r == 0) add(t, ts, "firstRow");
    }

    private static void add(TCtx t, Style ts, String type) {
        Cond c = ts.conds.get(type);
        if (c != null) t.conds.add(c);
    }

    private int parseLook(XmlPullParser p) {
        String v = attr(p, "val");
        int look = 0;
        if (v != null) {
            try {
                look = Integer.parseInt(v, 16);
            } catch (Exception ignored) {
            }
        }
        String[][] flags = {{"firstRow", "32"}, {"lastRow", "64"}, {"firstColumn", "128"}, {"lastColumn", "256"},
                {"noHBand", "512"}, {"noVBand", "1024"}};
        for (String[] f : flags) {
            String a = attr(p, f[0]);
            if (a == null) continue;
            int bit = Integer.parseInt(f[1]);
            if (a.equals("1") || a.equals("true")) look |= bit;
            else look &= ~bit;
        }
        return look;
    }

    // ================================================================== desenhos

    private RDoc.Image parseDrawing(XmlPullParser p, Part part, TCtx t) throws Exception {
        int depth = p.getDepth();
        RDoc.Image img = new RDoc.Image();
        int ev;
        String posAxis = null;
        boolean gotBlip = false;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if (n.equals("anchor")) {
                img.anchor = true;
                img.behind = "1".equals(attr(p, "behindDoc")) || "true".equals(attr(p, "behindDoc"));
            } else if (n.equals("extent") && img.w == 0) {
                img.w = emu(attr(p, "cx"));
                img.h = emu(attr(p, "cy"));
            } else if (n.equals("positionH")) {
                posAxis = "h";
                img.relH = attr(p, "relativeFrom");
            } else if (n.equals("positionV")) {
                posAxis = "v";
                img.relV = attr(p, "relativeFrom");
            } else if (n.equals("posOffset") && posAxis != null) {
                float v = emu(p.nextText());
                if (posAxis.equals("h")) img.offX = v;
                else img.offY = v;
            } else if (n.equals("align") && posAxis != null) {
                String v = p.nextText();
                if (posAxis.equals("h")) img.alignH = v;
                else img.alignV = v;
            } else if (n.equals("wrapNone")) {
                img.wrapNone = true;
            } else if (n.equals("blip") && !gotBlip) {
                String path = part.rels.get(Util.attrQ(p, "r:embed"));
                if (path != null) img.data = zip.get(path);
                gotBlip = img.data != null;
            } else if (n.equals("lum") && gotBlip) {
                // brilho/contraste (ex.: "desbotar" = +70% / −70%)
                float bright = spct(attr(p, "bright")), contrast = spct(attr(p, "contrast"));
                img.gain = Math.max(0.05f, 1f + contrast);
                img.black = bright / 2f;
            } else if (n.equals("alphaModFix") && gotBlip) {
                String amt = attr(p, "amt");
                if (amt != null) img.alpha = Math.max(0f, Math.min(1f, spct(amt)));
            } else if (n.equals("srcRect")) {
                img.cropL = pct(attr(p, "l"));
                img.cropT = pct(attr(p, "t"));
                img.cropR = pct(attr(p, "r"));
                img.cropB = pct(attr(p, "b"));
            } else if (n.equals("txbxContent")) {
                List<RDoc.Block> blocks = new ArrayList<RDoc.Block>();
                parseBlocks(p, part, null, blocks);
                if (img.textBox == null) img.textBox = blocks;
            } else if (n.equals("spPr") && !gotBlip) {
                int dd = p.getDepth();
                boolean inLn = false;
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.END_TAG && p.getDepth() == dd) break;
                    if (ev == XmlPullParser.END_TAG && ln(p.getName()).equals("ln")) inLn = false;
                    if (ev != XmlPullParser.START_TAG) continue;
                    String m = ln(p.getName());
                    if (m.equals("ln")) {
                        inLn = true;
                        if (img.boxLine == null) {
                            img.boxLine = new RDoc.Border();
                            String w = attr(p, "w");
                            if (w != null) img.boxLine.w = emu(w);
                        }
                    } else if (m.equals("noFill") && inLn) {
                        img.boxLine = null;
                    } else if (m.equals("srgbClr")) {
                        int col = Util.parseColor(attr(p, "val"));
                        if (inLn && img.boxLine != null) img.boxLine.color = col;
                        else if (!inLn && img.boxFill == 0) img.boxFill = col;
                    }
                }
            } else if (n.equals("Fallback")) {
                skip(p);
            }
        }
        if (img.data == null && img.textBox == null) return null;
        if (img.textBox != null && img.data != null) img.textBox = null;
        return img;
    }

    private RDoc.Image parsePict(XmlPullParser p, Part part) throws Exception {
        int depth = p.getDepth();
        RDoc.Image img = new RDoc.Image();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if ((n.equals("shape") || n.equals("rect")) && img.w == 0) {
                String style = attr(p, "style");
                if (style != null) vmlStyle(img, style);
            } else if (n.equals("wrap")) {
                // w10:wrap: o texto contorna a forma
                String type = attr(p, "type");
                if (type != null && !type.equals("none")) img.wrapNone = false;
            } else if (n.equals("imagedata")) {
                String path = part.rels.get(Util.attrQ(p, "r:id"));
                if (path != null) img.data = zip.get(path);
                // marca d'água "desbotada" do Word: gain (contraste) e blacklevel (brilho)
                String gain = attr(p, "gain"), black = attr(p, "blacklevel");
                if (gain != null) img.gain = vmlFixed(gain, 1f);
                if (black != null) img.black = vmlFixed(black, 0f);
            } else if (n.equals("txbxContent")) {
                List<RDoc.Block> blocks = new ArrayList<RDoc.Block>();
                parseBlocks(p, part, null, blocks);
                img.textBox = blocks;
            }
        }
        if (img.data == null && img.textBox == null) return null;
        return img;
    }

    /** Número VML: "19661f" = 19661/65536; também aceita decimais (".5"). */
    static float vmlFixed(String v, float def) {
        try {
            v = v.trim();
            if (v.endsWith("f")) return Integer.parseInt(v.substring(0, v.length() - 1)) / 65536f;
            return Float.parseFloat(v);
        } catch (Exception e) {
            return def;
        }
    }

    /**
     * Estilo de uma forma VML (formato antigo do Word, usado nas marcas d'água):
     * tamanho, posição absoluta, alinhamento e ordem (z-index negativo = atrás do texto).
     */
    private static void vmlStyle(RDoc.Image img, String style) {
        boolean absolute = false;
        String posH = null, posV = null, relH = null, relV = null;
        float ml = 0, mt = 0;
        long z = 0;
        for (String kv : style.split(";")) {
            int c = kv.indexOf(':');
            if (c < 0) continue;
            String k = kv.substring(0, c).trim().toLowerCase(java.util.Locale.ROOT), v = kv.substring(c + 1).trim();
            if (k.equals("width")) img.w = cssLen(v);
            else if (k.equals("height")) img.h = cssLen(v);
            else if (k.equals("position")) absolute = v.equalsIgnoreCase("absolute");
            else if (k.equals("margin-left") || k.equals("left")) ml = cssLen(v);
            else if (k.equals("margin-top") || k.equals("top")) mt = cssLen(v);
            else if (k.equals("z-index")) {
                try {
                    z = Long.parseLong(v);
                } catch (NumberFormatException ignored) {
                }
            } else if (k.equals("mso-position-horizontal")) posH = v.toLowerCase(java.util.Locale.ROOT);
            else if (k.equals("mso-position-vertical")) posV = v.toLowerCase(java.util.Locale.ROOT);
            else if (k.equals("mso-position-horizontal-relative")) relH = v.toLowerCase(java.util.Locale.ROOT);
            else if (k.equals("mso-position-vertical-relative")) relV = v.toLowerCase(java.util.Locale.ROOT);
        }
        if (!absolute) return;
        img.anchor = true;
        img.wrapNone = true;
        img.behind = z < 0;
        img.offX = ml;
        img.offY = mt;
        if (posH != null && !posH.equals("absolute")) img.alignH = posH.equals("center") ? "center" : posH.equals("right") || posH.equals("outside") ? "right" : "left";
        if (posV != null && !posV.equals("absolute")) img.alignV = posV.equals("center") ? "center" : posV.equals("bottom") || posV.equals("outside") ? "bottom" : "top";
        img.relH = relH == null || relH.equals("text") ? "column" : relH.equals("char") ? "character"
                : relH.equals("left-margin-area") || relH.equals("inner-margin-area") ? "leftMargin"
                : relH.equals("right-margin-area") || relH.equals("outer-margin-area") ? "rightMargin" : relH;
        img.relV = relV == null || relV.equals("text") || relV.equals("line") ? "paragraph"
                : relV.equals("top-margin-area") || relV.equals("inner-margin-area") ? "topMargin"
                : relV.equals("bottom-margin-area") || relV.equals("outer-margin-area") ? "bottomMargin" : relV;
    }

    // ================================================================== util

    private Borders parseBorders(XmlPullParser p) throws Exception {
        Borders b = new Borders();
        int depth = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            RDoc.Border br = border(p);
            if (n.equals("top")) b.top = br;
            else if (n.equals("bottom")) b.bottom = br;
            else if (n.equals("left") || n.equals("start")) b.left = br;
            else if (n.equals("right") || n.equals("end")) b.right = br;
            else if (n.equals("insideH")) b.insideH = br;
            else if (n.equals("insideV")) b.insideV = br;
        }
        return b;
    }

    private static RDoc.Border border(XmlPullParser p) {
        String val = attr(p, "val");
        if (val == null || val.equals("none") || val.equals("nil")) return NONE;
        RDoc.Border b = new RDoc.Border();
        float sz = floatv(attr(p, "sz"), 4);
        b.w = Math.max(0.25f, sz / 8f);
        String c = attr(p, "color");
        if (c != null && !c.equals("auto")) {
            int col = Util.parseColor(c);
            if (col != 0) b.color = col;
        }
        b.space = floatv(attr(p, "space"), 0);
        b.dbl = val.startsWith("double");
        return b;
    }

    private Float[] parseMar(XmlPullParser p) throws Exception {
        Float[] m = new Float[4]; // top, left, bottom, right
        int depth = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == depth) break;
            if (ev != XmlPullParser.START_TAG) continue;
            String n = ln(p.getName());
            if ("pct".equals(attr(p, "type"))) continue;
            Float v = twip(attr(p, "w"));
            if (v == null) continue;
            if (n.equals("top")) m[0] = v;
            else if (n.equals("left") || n.equals("start")) m[1] = v;
            else if (n.equals("bottom")) m[2] = v;
            else if (n.equals("right") || n.equals("end")) m[3] = v;
        }
        return m;
    }

    private static Integer shd(XmlPullParser p) {
        String fill = attr(p, "fill");
        String val = attr(p, "val");
        if ("solid".equals(val)) {
            String c = attr(p, "color");
            if (c != null && !c.equals("auto")) {
                int col = Util.parseColor(c);
                if (col != 0) return col;
            }
        }
        if (fill == null || fill.equals("auto")) return 0;
        int col = Util.parseColor(fill);
        if (col == 0) return 0;
        // padrões de porcentagem misturam com a cor do padrão
        if (val != null && val.startsWith("pct")) {
            int pct = intv(val.substring(3), 0);
            String cc = attr(p, "color");
            int fg = cc == null || cc.equals("auto") ? 0xFF000000 : Util.parseColor(cc);
            return mix(col, fg, pct / 100f);
        }
        return col;
    }

    static int mix(int a, int b, float t) {
        int r = (int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    private static Integer highlight(String v) {
        if (v == null || v.equals("none")) return 0;
        switch (v) {
            case "yellow": return 0xFFFFFF00;
            case "green": return 0xFF00FF00;
            case "cyan": return 0xFF00FFFF;
            case "magenta": return 0xFFFF00FF;
            case "blue": return 0xFF0000FF;
            case "red": return 0xFFFF0000;
            case "darkBlue": return 0xFF000080;
            case "darkCyan": return 0xFF008080;
            case "darkGreen": return 0xFF008000;
            case "darkMagenta": return 0xFF800080;
            case "darkRed": return 0xFF800000;
            case "darkYellow": return 0xFF808000;
            case "darkGray": return 0xFF808080;
            case "lightGray": return 0xFFC0C0C0;
            case "black": return 0xFF000000;
            case "white": return 0xFFFFFFFF;
            default: return 0;
        }
    }

    private static boolean bool(XmlPullParser p) {
        String v = attr(p, "val");
        return v == null || !(v.equals("0") || v.equals("false") || v.equals("off"));
    }

    static Float twip(String v) {
        if (v == null) return null;
        try {
            return Float.parseFloat(v.trim()) / 20f;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static float emu(String v) {
        if (v == null) return 0;
        try {
            return Long.parseLong(v.trim()) / 12700f;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Porcentagem com sinal em milésimos de % ("-70000" = −0,7). */
    private static float spct(String v) {
        if (v == null) return 0;
        try {
            return Integer.parseInt(v.trim()) / 100000f;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static float pct(String v) {
        if (v == null) return 0;
        try {
            return Math.max(0, Math.min(0.99f, Integer.parseInt(v.trim()) / 100000f));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static float cssLen(String v) {
        try {
            if (v.endsWith("pt")) return Float.parseFloat(v.substring(0, v.length() - 2));
            if (v.endsWith("in")) return Float.parseFloat(v.substring(0, v.length() - 2)) * 72;
            if (v.endsWith("cm")) return Float.parseFloat(v.substring(0, v.length() - 2)) * 72 / 2.54f;
            if (v.endsWith("mm")) return Float.parseFloat(v.substring(0, v.length() - 2)) * 72 / 25.4f;
            if (v.endsWith("px")) return Float.parseFloat(v.substring(0, v.length() - 2)) * 0.75f;
            return Float.parseFloat(v);
        } catch (Exception e) {
            return 0;
        }
    }

    static int intv(String v, int def) {
        if (v == null) return def;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    static float floatv(String v, float def) {
        if (v == null) return def;
        try {
            return Float.parseFloat(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static void skip(XmlPullParser p) throws Exception {
        int d = p.getDepth();
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.END_TAG && p.getDepth() == d) return;
        }
    }
}
