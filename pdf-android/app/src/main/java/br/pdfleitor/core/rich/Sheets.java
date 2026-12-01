package br.pdfleitor.core.rich;

import org.xmlpull.v1.XmlPullParser;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import br.pdfleitor.core.Doc;
import br.pdfleitor.core.TextReaders;
import br.pdfleitor.core.Util;

import static br.pdfleitor.core.Util.attr;
import static br.pdfleitor.core.Util.ln;

/** Planilhas com fidelidade visual (Excel .xlsx, CSV e ODS). */
public final class Sheets {

    private Sheets() {
    }

    // ================================================================== modelo

    public static final class Book {
        public final List<Sheet> sheets = new ArrayList<Sheet>();
    }

    public static final class Border {
        public float w;
        public int color = 0xFF000000;
        public boolean dbl, dashed;
    }

    public static final class Style {
        public String font = "Calibri";
        public float size = 11;
        public boolean bold, italic, underline, strike;
        public int color = 0xFF000000;
        public int fill; // 0 = sem preenchimento
        public Border left, right, top, bottom;
        /** 0 geral, 1 esquerda, 2 centro, 3 direita, 4 preencher, 5 justificar, 6 centralizar na seleção */
        public int hAlign;
        /** 0 topo, 1 centro, 2 base */
        public int vAlign = 2;
        public boolean wrap;
        public int indent;
        public String numFmt = "General";
        public int numFmtId;
    }

    public static final class Cell {
        public String text = "";
        public boolean number;
        public double value;
        public Style style;
    }

    public static final class Sheet {
        public String name = "Planilha";
        public float defColW = 48f, defRowH = 15f; // pt
        public final Map<Integer, Float> colW = new HashMap<Integer, Float>();
        public final Map<Integer, Float> rowH = new HashMap<Integer, Float>();
        public final Map<Long, Cell> cells = new HashMap<Long, Cell>();
        public final List<int[]> merges = new ArrayList<int[]>(); // r1,c1,r2,c2
        public final Map<Integer, Style> rowStyle = new HashMap<Integer, Style>();
        public int maxRow = -1, maxCol = -1;
        public boolean gridlines = true, printGridlines, landscape, fitToWidth;
        /** Escala de impressão (pageSetup scale) e margens (pt); -1 = padrão do Excel. */
        public float printScale = 1f;
        public float mLeft = -1, mRight = -1, mTop = -1, mBottom = -1;
        /** Linhas com altura gravada no arquivo (as demais se ajustam ao conteúdo). */
        public final java.util.Set<Integer> fixedRows = new java.util.HashSet<Integer>();
        public int freezeRows, freezeCols;
        public Style defStyle = new Style();

        public static long key(int r, int c) {
            return ((long) r << 20) | c;
        }

        public Cell cell(int r, int c) {
            return cells.get(key(r, c));
        }

        public float colWidth(int c) {
            Float w = colW.get(c);
            return w != null ? w : defColW;
        }

        public float rowHeight(int r) {
            Float h = rowH.get(r);
            return h != null ? h : defRowH;
        }

        /** Mesclagem que começa nesta célula (ou null). */
        public int[] mergeAt(int r, int c) {
            for (int[] m : merges) if (m[0] == r && m[1] == c) return m;
            return null;
        }

        /** Mesclagem que contém esta célula (ou null). */
        public int[] mergeContaining(int r, int c) {
            for (int[] m : merges) if (r >= m[0] && r <= m[2] && c >= m[1] && c <= m[3]) return m;
            return null;
        }
    }

    // ================================================================== XLSX

    private static final int[] INDEXED = {
            0xFF000000, 0xFFFFFFFF, 0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFFFFF00, 0xFFFF00FF, 0xFF00FFFF,
            0xFF000000, 0xFFFFFFFF, 0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFFFFF00, 0xFFFF00FF, 0xFF00FFFF,
            0xFF800000, 0xFF008000, 0xFF000080, 0xFF808000, 0xFF800080, 0xFF008080, 0xFFC0C0C0, 0xFF808080,
            0xFF9999FF, 0xFF993366, 0xFFFFFFCC, 0xFFCCFFFF, 0xFF660066, 0xFFFF8080, 0xFF0066CC, 0xFFCCCCFF,
            0xFF000080, 0xFFFF00FF, 0xFFFFFF00, 0xFF00FFFF, 0xFF800080, 0xFF800000, 0xFF008080, 0xFF0000FF,
            0xFF00CCFF, 0xFFCCFFFF, 0xFFCCFFCC, 0xFFFFFF99, 0xFF99CCFF, 0xFFFF99CC, 0xFFCC99FF, 0xFFFFCC99,
            0xFF3366FF, 0xFF33CCCC, 0xFF99CC00, 0xFFFFCC00, 0xFFFF9900, 0xFFFF6600, 0xFF666699, 0xFF969696,
            0xFF003366, 0xFF339966, 0xFF003300, 0xFF333300, 0xFF993300, 0xFF993366, 0xFF333399, 0xFF333333};

    public static Book readXlsx(byte[] data) throws Exception {
        return new XlsxRich().read(data);
    }

    private static final class XlsxRich {
        Map<String, byte[]> zip;
        final List<String> shared = new ArrayList<String>();
        final List<Style> xfs = new ArrayList<Style>();
        final int[] theme = {0xFFFFFFFF, 0xFF000000, 0xFFE7E6E6, 0xFF44546A, 0xFF4472C4, 0xFFED7D31, 0xFFA5A5A5,
                0xFFFFC000, 0xFF5B9BD5, 0xFF70AD47, 0xFF0563C1, 0xFF954F72};
        String minorFont = "Calibri";

        Book read(byte[] data) throws Exception {
            zip = Util.unzip(data);
            if (!zip.containsKey("xl/workbook.xml")) throw new Exception("Planilha Excel inválida");
            loadTheme();
            loadShared();
            loadStyles();
            Map<String, String> rels = Util.rels(zip, "xl/workbook.xml");
            Book book = new Book();
            XmlPullParser p = Util.parser(zip.get("xl/workbook.xml"));
            int ev;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev != XmlPullParser.START_TAG || !ln(p.getName()).equals("sheet")) continue;
                String state = attr(p, "state");
                if ("hidden".equals(state) || "veryHidden".equals(state)) continue;
                String path = rels.get(Util.attrQ(p, "r:id"));
                if (path == null || !zip.containsKey(path)) continue;
                Sheet s = readSheet(zip.get(path));
                s.name = attr(p, "name") != null ? attr(p, "name") : "Planilha";
                book.sheets.add(s);
            }
            if (book.sheets.isEmpty()) throw new Exception("A planilha não tem abas visíveis.");
            return book;
        }

        void loadTheme() {
            byte[] d = null;
            for (String k : zip.keySet()) if (k.startsWith("xl/theme/") && k.endsWith(".xml")) d = zip.get(k);
            if (d == null) return;
            try {
                XmlPullParser p = Util.parser(d);
                int ev;
                String[] order = {"lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink"};
                String cur = null;
                boolean minor = false;
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev != XmlPullParser.START_TAG) continue;
                    String n = ln(p.getName());
                    if (n.equals("minorFont")) minor = true;
                    else if (n.equals("majorFont")) minor = false;
                    else if (n.equals("latin") && minor) {
                        String tf = attr(p, "typeface");
                        if (tf != null && tf.length() > 0) minorFont = tf;
                        minor = false;
                    } else if (n.equals("srgbClr") || n.equals("sysClr")) {
                        if (cur == null) continue;
                        String v = n.equals("srgbClr") ? attr(p, "val") : attr(p, "lastClr");
                        for (int i = 0; i < order.length; i++) if (order[i].equals(cur)) theme[i] = Util.parseColor(v);
                        cur = null;
                    } else {
                        cur = n;
                    }
                }
            } catch (Exception ignored) {
            }
        }

        int color(XmlPullParser p, int def) {
            String rgb = attr(p, "rgb");
            if (rgb != null) {
                if (rgb.length() == 8) rgb = rgb.substring(2);
                int c = Util.parseColor(rgb);
                if (c != 0) return c;
            }
            String th = attr(p, "theme");
            if (th != null) {
                int i = DocxParser.intv(th, 1);
                int c = i >= 0 && i < theme.length ? theme[i] : def;
                String tint = attr(p, "tint");
                if (tint != null) c = tint(c, DocxParser.floatv(tint, 0));
                return c;
            }
            String idx = attr(p, "indexed");
            if (idx != null) {
                int i = DocxParser.intv(idx, 64);
                if (i >= 0 && i < INDEXED.length) return INDEXED[i];
                return def;
            }
            if ("1".equals(attr(p, "auto"))) return 0xFF000000;
            return def;
        }

        static int tint(int c, float t) {
            float r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            if (t < 0) {
                r *= 1 + t;
                g *= 1 + t;
                b *= 1 + t;
            } else {
                r += (255 - r) * t;
                g += (255 - g) * t;
                b += (255 - b) * t;
            }
            return 0xFF000000 | ((int) r << 16) | ((int) g << 8) | (int) b;
        }

        void loadShared() throws Exception {
            byte[] s = zip.get("xl/sharedStrings.xml");
            if (s == null) return;
            XmlPullParser p = Util.parser(s);
            int ev;
            StringBuilder cur = null;
            boolean inRph = false;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String n = ln(p.getName());
                    if (n.equals("si")) cur = new StringBuilder();
                    else if (n.equals("rPh")) inRph = true;
                    else if (n.equals("t") && cur != null && !inRph) cur.append(p.nextText());
                } else if (ev == XmlPullParser.END_TAG) {
                    String n = ln(p.getName());
                    if (n.equals("si") && cur != null) {
                        shared.add(cur.toString());
                        cur = null;
                    } else if (n.equals("rPh")) inRph = false;
                }
            }
        }

        void loadStyles() {
            byte[] d = zip.get("xl/styles.xml");
            if (d == null) {
                xfs.add(new Style());
                return;
            }
            Map<Integer, String> numFmts = new HashMap<Integer, String>();
            List<Style> fonts = new ArrayList<Style>();
            List<Integer> fills = new ArrayList<Integer>();
            List<Border[]> borders = new ArrayList<Border[]>();
            try {
                XmlPullParser p = Util.parser(d);
                int ev;
                String section = null;
                Style font = null;
                int fill = 0, fillState = 0; // 0 nenhum, 1 padrão, 2 sólido, 3 gradiente
                boolean inFill = false;
                Border[] border = null;
                int side = -1;
                Style xf = null;
                while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.END_TAG) {
                        String n = ln(p.getName());
                        if (n.equals("font") && font != null && "fonts".equals(section)) {
                            fonts.add(font);
                            font = null;
                        } else if (n.equals("fill") && inFill) {
                            fills.add(fill);
                            inFill = false;
                            fillState = 0;
                        } else if (n.equals("border") && border != null) {
                            borders.add(border);
                            border = null;
                        } else if (n.equals("left") || n.equals("right") || n.equals("top") || n.equals("bottom")
                                || n.equals("start") || n.equals("end")) side = -1;
                        else if (n.equals("xf") && xf != null) {
                            xfs.add(xf);
                            xf = null;
                        } else if (n.equals("fonts") || n.equals("fills") || n.equals("borders") || n.equals("cellXfs")
                                || n.equals("numFmts") || n.equals("cellStyleXfs") || n.equals("dxfs")) section = null;
                        continue;
                    }
                    if (ev != XmlPullParser.START_TAG) continue;
                    String n = ln(p.getName());
                    if (n.equals("numFmts") || n.equals("fonts") || n.equals("fills") || n.equals("borders")
                            || n.equals("cellXfs") || n.equals("cellStyleXfs") || n.equals("dxfs")) {
                        section = n;
                    } else if ("numFmts".equals(section) && n.equals("numFmt")) {
                        numFmts.put(DocxParser.intv(attr(p, "numFmtId"), -1), attr(p, "formatCode"));
                    } else if ("fonts".equals(section)) {
                        if (n.equals("font")) font = new Style();
                        else if (font != null) {
                            String v = attr(p, "val");
                            boolean on = v == null || !(v.equals("0") || v.equals("false"));
                            if (n.equals("b")) font.bold = on;
                            else if (n.equals("i")) font.italic = on;
                            else if (n.equals("u")) font.underline = v == null || !v.equals("none");
                            else if (n.equals("strike")) font.strike = on;
                            else if (n.equals("sz")) font.size = DocxParser.floatv(v, 11);
                            else if (n.equals("name")) font.font = v;
                            else if (n.equals("scheme") && "minor".equals(v)) font.font = minorFont;
                            else if (n.equals("color")) font.color = color(p, 0xFF000000);
                        }
                    } else if ("fills".equals(section)) {
                        if (n.equals("fill")) {
                            inFill = true;
                            fill = 0;
                            fillState = 0;
                        } else if (n.equals("patternFill")) {
                            String pt = attr(p, "patternType");
                            if (pt == null || pt.equals("none")) fillState = 0;
                            else fillState = pt.equals("solid") ? 2 : 1;
                        } else if (n.equals("fgColor") && fillState > 0 && fill == 0) {
                            int c = color(p, 0);
                            // padrões (hachuras) viram a cor de frente esmaecida
                            fill = fillState == 1 ? DocxParser.mix(0xFFFFFFFF, c, 0.25f) : c;
                        } else if (n.equals("bgColor") && fillState == 2 && fill == 0) {
                            fill = color(p, 0);
                        } else if (n.equals("stop") && fillState == 0) {
                            fillState = 3;
                        } else if (n.equals("color") && fillState == 3 && fill == 0) {
                            fill = color(p, 0); // gradiente: primeira cor
                        }
                    } else if ("borders".equals(section)) {
                        if (n.equals("border")) border = new Border[4];
                        else if (border != null && (n.equals("left") || n.equals("start") || n.equals("right") || n.equals("end")
                                || n.equals("top") || n.equals("bottom"))) {
                            side = n.equals("left") || n.equals("start") ? 0 : n.equals("right") || n.equals("end") ? 1 : n.equals("top") ? 2 : 3;
                            String st = attr(p, "style");
                            if (st != null && !st.equals("none")) {
                                Border b = new Border();
                                b.w = st.equals("thick") ? 2.2f : st.startsWith("medium") ? 1.4f : st.equals("hair") ? 0.35f : 0.7f;
                                b.dbl = st.equals("double");
                                b.dashed = st.contains("ash") || st.contains("otted");
                                border[side] = b;
                            }
                        } else if (border != null && n.equals("color") && side >= 0 && border[side] != null) {
                            border[side].color = color(p, 0xFF000000);
                        }
                    } else if ("cellXfs".equals(section)) {
                        if (n.equals("xf")) {
                            xf = new Style();
                            int fi = DocxParser.intv(attr(p, "fontId"), 0);
                            if (fi >= 0 && fi < fonts.size()) {
                                Style f = fonts.get(fi);
                                xf.font = f.font;
                                xf.size = f.size;
                                xf.bold = f.bold;
                                xf.italic = f.italic;
                                xf.underline = f.underline;
                                xf.strike = f.strike;
                                xf.color = f.color;
                            }
                            int fl = DocxParser.intv(attr(p, "fillId"), 0);
                            if (fl >= 0 && fl < fills.size()) xf.fill = fills.get(fl);
                            int bi = DocxParser.intv(attr(p, "borderId"), 0);
                            if (bi >= 0 && bi < borders.size()) {
                                Border[] b = borders.get(bi);
                                xf.left = b[0];
                                xf.right = b[1];
                                xf.top = b[2];
                                xf.bottom = b[3];
                            }
                            int nf = DocxParser.intv(attr(p, "numFmtId"), 0);
                            xf.numFmtId = nf;
                            xf.numFmt = numFmts.containsKey(nf) ? numFmts.get(nf) : NumFmt.builtin(nf);
                        } else if (n.equals("alignment") && xf != null) {
                            String h = attr(p, "horizontal");
                            if (h != null) {
                                switch (h) {
                                    case "left": xf.hAlign = 1; break;
                                    case "center": xf.hAlign = 2; break;
                                    case "right": xf.hAlign = 3; break;
                                    case "fill": xf.hAlign = 4; break;
                                    case "justify":
                                    case "distributed": xf.hAlign = 5; break;
                                    case "centerContinuous": xf.hAlign = 6; break;
                                    default: xf.hAlign = 0;
                                }
                            }
                            String v = attr(p, "vertical");
                            if (v != null) xf.vAlign = v.equals("top") ? 0 : v.equals("center") ? 1 : 2;
                            xf.wrap = "1".equals(attr(p, "wrapText")) || "true".equals(attr(p, "wrapText"));
                            xf.indent = DocxParser.intv(attr(p, "indent"), 0);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            if (xfs.isEmpty()) xfs.add(new Style());
        }

        Style style(int i) {
            return i >= 0 && i < xfs.size() ? xfs.get(i) : xfs.get(0);
        }

        Sheet readSheet(byte[] xml) throws Exception {
            Sheet s = new Sheet();
            s.defStyle = style(0);
            float digit = digitWidth(s.defStyle);
            s.defColW = colPt(8.43f, digit);
            XmlPullParser p = Util.parser(xml);
            int ev;
            int row = -1;
            String cellRef = null, cellType = null, value = null;
            int cellStyle = 0;
            StringBuilder inline = null;
            int nextCol = 0;
            boolean inRow = false;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String n = ln(p.getName());
                    if (n.equals("sheetView")) {
                        if ("0".equals(attr(p, "showGridLines"))) s.gridlines = false;
                    } else if (n.equals("pane")) {
                        if ("frozen".equals(attr(p, "state")) || "frozenSplit".equals(attr(p, "state"))) {
                            s.freezeCols = (int) DocxParser.floatv(attr(p, "xSplit"), 0);
                            s.freezeRows = (int) DocxParser.floatv(attr(p, "ySplit"), 0);
                        }
                    } else if (n.equals("sheetFormatPr")) {
                        String dh = attr(p, "defaultRowHeight");
                        if (dh != null) s.defRowH = DocxParser.floatv(dh, 15);
                        String dc = attr(p, "defaultColWidth");
                        String bc = attr(p, "baseColWidth");
                        if (dc != null) s.defColW = colPt(DocxParser.floatv(dc, 8.43f), digit);
                        else if (bc != null) s.defColW = colPt(DocxParser.floatv(bc, 8) + 0.71f, digit);
                    } else if (n.equals("col")) {
                        int min = DocxParser.intv(attr(p, "min"), 1) - 1, max = DocxParser.intv(attr(p, "max"), 1) - 1;
                        boolean hidden = "1".equals(attr(p, "hidden")) || "true".equals(attr(p, "hidden"));
                        float w = hidden ? 0 : colPt(DocxParser.floatv(attr(p, "width"), 8.43f), digit);
                        for (int c = min; c <= Math.min(max, min + 16383); c++) {
                            if (c > 1000 && !hidden) break;
                            s.colW.put(c, w);
                        }
                    } else if (n.equals("row")) {
                        row = DocxParser.intv(attr(p, "r"), row + 2) - 1;
                        inRow = true;
                        nextCol = 0;
                        if ("1".equals(attr(p, "hidden")) || "true".equals(attr(p, "hidden"))) {
                            s.rowH.put(row, 0f);
                            s.fixedRows.add(row);
                        } else if (attr(p, "ht") != null) {
                            s.rowH.put(row, DocxParser.floatv(attr(p, "ht"), s.defRowH));
                            s.fixedRows.add(row);
                        }
                        if ("1".equals(attr(p, "customFormat")) && attr(p, "s") != null) s.rowStyle.put(row, style(DocxParser.intv(attr(p, "s"), 0)));
                    } else if (n.equals("c") && inRow) {
                        cellRef = attr(p, "r");
                        cellType = attr(p, "t");
                        cellStyle = DocxParser.intv(attr(p, "s"), 0);
                        value = null;
                        inline = null;
                    } else if (n.equals("v")) {
                        value = p.nextText();
                    } else if (n.equals("is")) {
                        inline = new StringBuilder();
                    } else if (n.equals("t") && inline != null) {
                        inline.append(p.nextText());
                    } else if (n.equals("mergeCell")) {
                        int[] m = range(attr(p, "ref"));
                        if (m != null) s.merges.add(m);
                    } else if (n.equals("pageMargins")) {
                        s.mLeft = DocxParser.floatv(attr(p, "left"), 0.7f) * 72;
                        s.mRight = DocxParser.floatv(attr(p, "right"), 0.7f) * 72;
                        s.mTop = DocxParser.floatv(attr(p, "top"), 0.75f) * 72;
                        s.mBottom = DocxParser.floatv(attr(p, "bottom"), 0.75f) * 72;
                    } else if (n.equals("pageSetup")) {
                        if ("landscape".equals(attr(p, "orientation"))) s.landscape = true;
                        String sc = attr(p, "scale");
                        if (sc != null) s.printScale = Math.max(0.1f, Math.min(4f, DocxParser.floatv(sc, 100) / 100f));
                        if ("0".equals(attr(p, "fitToWidth"))) s.fitToWidth = false;
                    } else if (n.equals("pageSetUpPr")) {
                        if ("1".equals(attr(p, "fitToPage")) || "true".equals(attr(p, "fitToPage"))) s.fitToWidth = true;
                    } else if (n.equals("printOptions")) {
                        s.printGridlines = "1".equals(attr(p, "gridLines")) || "true".equals(attr(p, "gridLines"));
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    String n = ln(p.getName());
                    if (n.equals("row")) inRow = false;
                    else if (n.equals("c") && inRow) {
                        int col = cellRef != null ? XlsxColumn.index(cellRef) : nextCol;
                        nextCol = col + 1;
                        if (col < 0 || col > 16383) continue;
                        Cell cell = new Cell();
                        cell.style = style(cellStyle);
                        fill(cell, cellType, value, inline);
                        boolean visible = cell.text.length() > 0 || cell.style.fill != 0 || cell.style.left != null
                                || cell.style.right != null || cell.style.top != null || cell.style.bottom != null;
                        if (!visible) continue;
                        s.cells.put(Sheet.key(row, col), cell);
                        if (row > s.maxRow) s.maxRow = row;
                        if (col > s.maxCol) s.maxCol = col;
                    }
                }
            }
            for (int[] m : s.merges) {
                s.maxRow = Math.max(s.maxRow, m[2]);
                s.maxCol = Math.max(s.maxCol, m[3]);
            }
            return s;
        }

        void fill(Cell cell, String type, String v, StringBuilder inline) {
            if ("inlineStr".equals(type)) {
                cell.text = inline == null ? "" : inline.toString();
                return;
            }
            if (v == null) return;
            if ("s".equals(type)) {
                int i = DocxParser.intv(v, -1);
                cell.text = i >= 0 && i < shared.size() ? shared.get(i) : "";
                return;
            }
            if ("b".equals(type)) {
                cell.text = "1".equals(v.trim()) ? "VERDADEIRO" : "FALSO";
                cell.number = false;
                return;
            }
            if ("str".equals(type) || "e".equals(type)) {
                cell.text = v;
                return;
            }
            try {
                double d = Double.parseDouble(v.trim());
                cell.number = true;
                cell.value = d;
                cell.text = NumFmt.format(d, cell.style.numFmt);
            } catch (NumberFormatException e) {
                cell.text = v;
            }
        }

        /** Largura do dígito "0" da fonte padrão em pt (Calibri 11 = 7px = 5,25pt). */
        static float digitWidth(Style s) {
            float base = 7f;
            String f = s.font == null ? "" : s.font.toLowerCase(Locale.ROOT);
            if (f.startsWith("arial")) base = 7f;
            return base * s.size / 11f * 0.75f;
        }

        static float colPt(float chars, float digitPt) {
            float px = (float) Math.floor(chars * digitPt / 0.75f + 5);
            return Math.max(0, px * 0.75f);
        }
    }

    static int[] range(String ref) {
        if (ref == null) return null;
        String[] p = ref.split(":");
        int[] a = XlsxColumn.cell(p[0]);
        int[] b = p.length > 1 ? XlsxColumn.cell(p[1]) : a;
        if (a == null || b == null) return null;
        return new int[]{Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[0], b[0]), Math.max(a[1], b[1])};
    }

    /** Conversões de referências tipo "B12". */
    static final class XlsxColumn {
        static int index(String ref) {
            int col = 0;
            for (int i = 0; i < ref.length(); i++) {
                char c = ref.charAt(i);
                if (c >= 'A' && c <= 'Z') col = col * 26 + (c - 'A' + 1);
                else if (c >= 'a' && c <= 'z') col = col * 26 + (c - 'a' + 1);
                else if (c == '$') continue;
                else break;
            }
            return col - 1;
        }

        static int[] cell(String ref) {
            int col = index(ref);
            StringBuilder digits = new StringBuilder();
            for (int i = 0; i < ref.length(); i++) if (Character.isDigit(ref.charAt(i))) digits.append(ref.charAt(i));
            if (col < 0 || digits.length() == 0) return null;
            return new int[]{Integer.parseInt(digits.toString()) - 1, col};
        }
    }

    public static String colName(int c) {
        StringBuilder sb = new StringBuilder();
        c++;
        while (c > 0) {
            int m = (c - 1) % 26;
            sb.insert(0, (char) ('A' + m));
            c = (c - 1) / 26;
        }
        return sb.toString();
    }

    // ================================================================== CSV / ODS

    public static Book fromDoc(Doc doc) {
        Book b = new Book();
        for (Doc.Block bl : doc.blocks) {
            if (!(bl instanceof Doc.Table)) continue;
            Doc.Table t = (Doc.Table) bl;
            Sheet s = new Sheet();
            s.name = t.name != null ? t.name : "Planilha " + (b.sheets.size() + 1);
            Style header = new Style();
            header.bold = t.header;
            Style normal = new Style();
            int[] maxLen = new int[Math.max(1, t.columnCount())];
            for (int r = 0; r < t.rows.size(); r++) {
                List<String> row = t.rows.get(r);
                for (int c = 0; c < row.size(); c++) {
                    String v = row.get(c);
                    if (v == null || v.isEmpty()) continue;
                    Cell cell = new Cell();
                    cell.text = v;
                    cell.style = r == 0 && t.header ? header : normal;
                    String num = br.pdfleitor.core.XlsxWriter.numeric(v);
                    if (num != null) {
                        cell.number = true;
                        try {
                            cell.value = Double.parseDouble(num);
                        } catch (Exception ignored) {
                        }
                    }
                    s.cells.put(Sheet.key(r, c), cell);
                    s.maxRow = Math.max(s.maxRow, r);
                    s.maxCol = Math.max(s.maxCol, c);
                    if (c < maxLen.length) maxLen[c] = Math.max(maxLen[c], Math.min(60, v.length()));
                }
            }
            for (int c = 0; c < maxLen.length; c++) s.colW.put(c, Math.max(48f, maxLen[c] * 5.6f + 8));
            b.sheets.add(s);
        }
        if (b.sheets.isEmpty()) b.sheets.add(new Sheet());
        return b;
    }

    public static Book readCsv(byte[] data) {
        return fromDoc(TextReaders.csv(data));
    }

    // ================================================================== formatos de número

    public static final class NumFmt {
        private NumFmt() {
        }

        static String builtin(int id) {
            switch (id) {
                case 1: return "0";
                case 2: return "0.00";
                case 3: return "#,##0";
                case 4: return "#,##0.00";
                case 9: return "0%";
                case 10: return "0.00%";
                case 11: return "0.00E+00";
                case 12: return "# ?/?";
                case 13: return "# ??/??";
                case 14: return "dd/mm/yyyy";
                case 15: return "d-mmm-yy";
                case 16: return "d-mmm";
                case 17: return "mmm-yy";
                case 18: return "h:mm AM/PM";
                case 19: return "h:mm:ss AM/PM";
                case 20: return "h:mm";
                case 21: return "h:mm:ss";
                case 22: return "dd/mm/yyyy h:mm";
                case 37: return "#,##0 ;(#,##0)";
                case 38: return "#,##0 ;[Red](#,##0)";
                case 39: return "#,##0.00;(#,##0.00)";
                case 40: return "#,##0.00;[Red](#,##0.00)";
                case 44: return "_-\"R$\" * #,##0.00_-;-\"R$\" * #,##0.00_-;_-\"R$\" * \"-\"??_-;_-@_-";
                case 45: return "mm:ss";
                case 46: return "[h]:mm:ss";
                case 47: return "mm:ss.0";
                case 48: return "##0.0E+0";
                case 49: return "@";
                default: return "General";
            }
        }

        private static final String[] MONTHS = {"jan", "fev", "mar", "abr", "mai", "jun", "jul", "ago", "set", "out", "nov", "dez"};
        private static final String[] MONTHS_FULL = {"janeiro", "fevereiro", "março", "abril", "maio", "junho", "julho", "agosto",
                "setembro", "outubro", "novembro", "dezembro"};

        public static String format(double v, String code) {
            if (code == null || code.equalsIgnoreCase("General") || code.isEmpty()) return general(v);
            String[] sections = splitSections(code);
            String sec;
            boolean neg = v < 0;
            if (sections.length >= 2 && v < 0) {
                sec = sections[1];
                v = -v;
                neg = false;
            } else if (sections.length >= 3 && v == 0) sec = sections[2];
            else sec = sections[0];
            if (sec.trim().equals("@") || sec.equalsIgnoreCase("General")) return (neg ? "-" : "") + general(Math.abs(v));
            String clean = strip(sec);
            String lc = clean.toLowerCase(Locale.ROOT);
            if (isDate(lc)) return date(v, clean);
            return number(neg ? -v : v, sec, clean);
        }

        static String[] splitSections(String code) {
            List<String> out = new ArrayList<String>();
            StringBuilder cur = new StringBuilder();
            boolean q = false;
            for (int i = 0; i < code.length(); i++) {
                char c = code.charAt(i);
                if (c == '"') q = !q;
                if (c == ';' && !q) {
                    out.add(cur.toString());
                    cur.setLength(0);
                } else cur.append(c);
            }
            out.add(cur.toString());
            return out.toArray(new String[0]);
        }

        /** Remove cores, condições e marcadores de localidade; mantém símbolos de moeda. */
        static String strip(String s) {
            StringBuilder sb = new StringBuilder();
            int i = 0;
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == '[') {
                    int e = s.indexOf(']', i);
                    if (e < 0) break;
                    String in = s.substring(i + 1, e);
                    if (in.startsWith("$")) {
                        int dash = in.indexOf('-');
                        String sym = dash > 0 ? in.substring(1, dash) : in.substring(1);
                        sb.append('"').append(sym).append('"');
                    } else if (in.matches("(?i)h+|m+|s+")) {
                        sb.append(in); // tempo decorrido
                    }
                    i = e + 1;
                } else if (c == '_' || c == '*') {
                    if (c == '_') sb.append(' ');
                    i += 2;
                } else if (c == '\\' && i + 1 < s.length()) {
                    sb.append('"').append(s.charAt(i + 1)).append('"');
                    i += 2;
                } else {
                    sb.append(c);
                    i++;
                }
            }
            return sb.toString();
        }

        static boolean isDate(String lc) {
            boolean q = false;
            for (int i = 0; i < lc.length(); i++) {
                char c = lc.charAt(i);
                if (c == '"') q = !q;
                else if (!q && (c == 'y' || c == 'd' || c == 'h' || c == 's' || c == 'm' || c == 'a' && lc.startsWith("am/pm", i))) {
                    if (c == 'm' && lc.indexOf('0') >= 0 && lc.indexOf('d') < 0 && lc.indexOf('y') < 0 && lc.indexOf('h') < 0) continue;
                    return true;
                }
            }
            return false;
        }

        static String date(double serial, String fmt) {
            long days = (long) Math.floor(serial);
            double frac = serial - days;
            long epochDay = days >= 61 ? days - 25569 : days - 25568;
            int[] ymd = civil(epochDay);
            long secs = Math.round(frac * 86400);
            int hh = (int) (secs / 3600), mi = (int) (secs / 60 % 60), ss = (int) (secs % 60);
            boolean ampm = fmt.toLowerCase(Locale.ROOT).contains("am/pm");
            StringBuilder sb = new StringBuilder();
            String f = fmt;
            String lf = f.toLowerCase(Locale.ROOT);
            boolean q = false;
            boolean lastWasHour = false;
            int i = 0;
            while (i < f.length()) {
                char c = lf.charAt(i);
                if (f.charAt(i) == '"') {
                    q = !q;
                    i++;
                    continue;
                }
                if (q) {
                    sb.append(f.charAt(i));
                    i++;
                    continue;
                }
                int run = 1;
                while (i + run < f.length() && lf.charAt(i + run) == c) run++;
                switch (c) {
                    case 'y':
                        sb.append(run <= 2 ? pad2(ymd[0] % 100) : String.valueOf(ymd[0]));
                        lastWasHour = false;
                        break;
                    case 'd':
                        sb.append(run == 1 ? String.valueOf(ymd[2]) : run == 2 ? pad2(ymd[2]) : "");
                        lastWasHour = false;
                        break;
                    case 'm': {
                        boolean minute = lastWasHour || (lf.indexOf('s', i) > i && lf.indexOf('s', i) - i < 4);
                        if (minute) sb.append(run == 1 ? String.valueOf(mi) : pad2(mi));
                        else if (run == 1) sb.append(ymd[1]);
                        else if (run == 2) sb.append(pad2(ymd[1]));
                        else if (run == 3) sb.append(MONTHS[ymd[1] - 1]);
                        else sb.append(MONTHS_FULL[ymd[1] - 1]);
                        lastWasHour = false;
                        break;
                    }
                    case 'h': {
                        int h = ampm ? (hh % 12 == 0 ? 12 : hh % 12) : hh;
                        sb.append(run == 1 ? String.valueOf(h) : pad2(h));
                        lastWasHour = true;
                        break;
                    }
                    case 's':
                        sb.append(run == 1 ? String.valueOf(ss) : pad2(ss));
                        lastWasHour = false;
                        break;
                    case 'a':
                        if (lf.startsWith("am/pm", i)) {
                            sb.append(hh < 12 ? "AM" : "PM");
                            run = 5;
                        } else sb.append(f.charAt(i));
                        break;
                    default:
                        for (int k = 0; k < run; k++) sb.append(f.charAt(i));
                }
                i += run;
            }
            return sb.toString();
        }

        static String pad2(int v) {
            return v < 10 ? "0" + v : String.valueOf(v);
        }

        static int[] civil(long z) {
            z += 719468;
            long era = (z >= 0 ? z : z - 146096) / 146097;
            long doe = z - era * 146097;
            long yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
            long y = yoe + era * 400;
            long doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
            long mp = (5 * doy + 2) / 153;
            long d = doy - (153 * mp + 2) / 5 + 1;
            long m = mp < 10 ? mp + 3 : mp - 9;
            return new int[]{(int) (m <= 2 ? y + 1 : y), (int) m, (int) d};
        }

        static String number(double v, String raw, String fmt) {
            // separa prefixo/sufixo literal do núcleo numérico
            StringBuilder prefix = new StringBuilder(), suffix = new StringBuilder(), core = new StringBuilder();
            boolean q = false;
            int stage = 0; // 0 prefixo, 1 núcleo, 2 sufixo
            for (int i = 0; i < fmt.length(); i++) {
                char c = fmt.charAt(i);
                if (c == '"') {
                    q = !q;
                    continue;
                }
                boolean numChar = !q && (c == '0' || c == '#' || c == '?' || c == ',' || c == '.' || c == 'E' || c == 'e'
                        || (stage == 1 && (c == '+' || c == '-') && i > 0 && (fmt.charAt(i - 1) == 'E' || fmt.charAt(i - 1) == 'e')));
                if (numChar && stage < 2) {
                    stage = 1;
                    core.append(c);
                } else if (stage == 0) prefix.append(c);
                else {
                    stage = 2;
                    suffix.append(c);
                }
            }
            String pf = prefix.toString(), sf = suffix.toString();
            boolean percent = (pf + sf).contains("%") && !q;
            if (percent) v *= 100;
            String c = core.toString();
            if (c.isEmpty()) return pf.replace("%", "%") + sf;
            // escala por vírgulas finais (milhar)
            while (c.endsWith(",")) {
                v /= 1000;
                c = c.substring(0, c.length() - 1);
            }
            boolean sci = c.toUpperCase(Locale.ROOT).contains("E");
            DecimalFormatSymbols sym = DecimalFormatSymbols.getInstance(Locale.getDefault());
            String out;
            if (sci) {
                int dot = c.indexOf('.');
                int e = c.toUpperCase(Locale.ROOT).indexOf('E');
                int dec = dot >= 0 ? Math.max(0, e - dot - 1) : 0;
                out = String.format(Locale.getDefault(), "%." + dec + "E", v).replace("E+0", "E+").replace("E-0", "E-");
            } else {
                int dot = c.indexOf('.');
                String intPart = dot >= 0 ? c.substring(0, dot) : c;
                String decPart = dot >= 0 ? c.substring(dot + 1) : "";
                boolean group = intPart.contains(",");
                int minInt = 0;
                for (char ch : intPart.toCharArray()) if (ch == '0') minInt++;
                int minDec = 0, maxDec = 0;
                for (char ch : decPart.toCharArray()) {
                    if (ch == '0') {
                        minDec++;
                        maxDec++;
                    } else if (ch == '#' || ch == '?') maxDec++;
                }
                DecimalFormat df = new DecimalFormat("", sym);
                df.setGroupingUsed(group);
                df.setGroupingSize(3);
                df.setMinimumIntegerDigits(minInt);
                df.setMinimumFractionDigits(minDec);
                df.setMaximumFractionDigits(maxDec);
                df.setRoundingMode(java.math.RoundingMode.HALF_UP);
                out = df.format(v);
                if (minInt == 0 && out.startsWith("0") && out.length() > 1 && (out.charAt(1) == sym.getDecimalSeparator())) out = out.substring(1);
                if (out.equals("-0")) out = "0";
            }
            return (pf + out + sf).replaceAll("\\s+$", "").replaceAll("^\\s+", "");
        }

        public static String general(double v) {
            if (Double.isNaN(v) || Double.isInfinite(v)) return String.valueOf(v);
            if (v == Math.rint(v) && Math.abs(v) < 1e11) {
                return String.valueOf((long) v);
            }
            double a = Math.abs(v);
            if (a >= 1e11 || (a < 1e-9 && a > 0)) {
                return String.format(Locale.getDefault(), "%.5E", v).replaceAll("0+E", "E").replace(".E", "E").replace("E+0", "E+");
            }
            java.math.BigDecimal bd = new java.math.BigDecimal(v).round(new java.math.MathContext(10));
            String s = bd.stripTrailingZeros().toPlainString();
            char dec = DecimalFormatSymbols.getInstance(Locale.getDefault()).getDecimalSeparator();
            return s.replace('.', dec);
        }
    }
}
