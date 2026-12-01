package br.pdfleitor.core.rich;

import java.util.ArrayList;
import java.util.List;

/**
 * Modelo de documento com fidelidade de layout (usado para Word). Guarda as
 * propriedades já resolvidas (estilos + herança + formatação direta) em
 * pontos tipográficos.
 */
public class RDoc {

    public final List<Section> sections = new ArrayList<Section>();
    /** Parada de tabulação padrão (pt). */
    public float defaultTab = 36f;
    public String title;

    // ------------------------------------------------------------------ seção

    public static class Section {
        public float pageW = 595.3f, pageH = 841.9f;
        public float mTop = 72, mBottom = 72, mLeft = 72, mRight = 72, mHeader = 36, mFooter = 36;
        public boolean titlePg;
        /** true = começa na mesma página da seção anterior. */
        public boolean continuous;
        public int pageStart = -1;
        public List<Block> header, headerFirst, footer, footerFirst;
        public final List<Block> blocks = new ArrayList<Block>();
    }

    // ------------------------------------------------------------------ blocos

    public abstract static class Block {
    }

    public static class Border {
        public float w = 0.5f; // pt
        public int color = 0xFF000000;
        public float space; // pt
        public boolean dbl;

        public Border copy() {
            Border b = new Border();
            b.w = w;
            b.color = color;
            b.space = space;
            b.dbl = dbl;
            return b;
        }
    }

    public static class Tab {
        public float pos; // pt a partir da margem esquerda do parágrafo
        public int align; // 0 esquerda, 1 centro, 2 direita, 3 decimal
        public char leader; // 0, '.', '-', '_'
    }

    public static final int LINE_AUTO = 0, LINE_EXACT = 1, LINE_ATLEAST = 2;
    public static final int AL_LEFT = 0, AL_CENTER = 1, AL_RIGHT = 2, AL_JUSTIFY = 3;

    public static class Para extends Block {
        public int align;
        public float before, after;
        public boolean beforeIsAuto, afterIsAuto;
        public int lineRule = LINE_AUTO;
        public float line = 1f; // multiplicador (auto) ou pt (exact/atLeast)
        public float indLeft, indRight, indFirst; // indFirst < 0 = deslocamento (hanging)
        public boolean keepNext, keepLines, pageBreakBefore, widowControl = true, contextual;
        public int shading; // 0 = nenhum
        public Border bTop, bBottom, bLeft, bRight;
        public final List<Tab> tabs = new ArrayList<Tab>();
        public String styleId;
        /** Texto da numeração/marcador já calculado (ex.: "1.", "•"). */
        public String listText;
        public RProps listProps;
        public boolean listTab = true;
        /** Propriedades da marca de parágrafo (altura de parágrafos vazios). */
        public RProps mark = new RProps();
        public final List<Inline> inlines = new ArrayList<Inline>();
        /** Fim de seção logo após este parágrafo. */
        public boolean sectionEnd;

        public boolean isEmpty() {
            for (Inline i : inlines) {
                if (i instanceof Text && ((Text) i).text.length() > 0) return false;
                if (i instanceof Image) return false;
            }
            return true;
        }
    }

    public static class Table extends Block {
        public float[] grid = new float[0]; // larguras das colunas (pt)
        public float indent;
        public int align; // 0 esquerda, 1 centro, 2 direita
        public float cellMarL = 5.4f, cellMarR = 5.4f, cellMarT, cellMarB;
        public final List<Row> rows = new ArrayList<Row>();
    }

    public static class Row {
        public float height;
        public boolean exact;
        public boolean header, cantSplit;
        public final List<Cell> cells = new ArrayList<Cell>();
    }

    public static final int VM_NONE = 0, VM_RESTART = 1, VM_CONTINUE = 2;

    public static class Cell {
        public int span = 1;
        public int vMerge = VM_NONE;
        public int shading;
        public int vAlign; // 0 topo, 1 centro, 2 base
        public Border top, left, bottom, right; // null = sem borda
        public Float marL, marR, marT, marB;
        public final List<Block> blocks = new ArrayList<Block>();
    }

    // ------------------------------------------------------------------ inline

    public abstract static class Inline {
    }

    public static class RProps {
        public String font;
        public float size = 10f;
        public boolean bold, italic, underline, strike, caps, smallCaps, hidden;
        public int color = 0xFF000000;
        public int highlight;
        public int shading;
        public int vertAlign; // 0 normal, 1 sobrescrito, 2 subscrito
        public float spacing; // pt

        public RProps copy() {
            RProps r = new RProps();
            r.font = font;
            r.size = size;
            r.bold = bold;
            r.italic = italic;
            r.underline = underline;
            r.strike = strike;
            r.caps = caps;
            r.smallCaps = smallCaps;
            r.hidden = hidden;
            r.color = color;
            r.highlight = highlight;
            r.shading = shading;
            r.vertAlign = vertAlign;
            r.spacing = spacing;
            return r;
        }

        public boolean sameAs(RProps o) {
            return eq(font, o.font) && size == o.size && bold == o.bold && italic == o.italic && underline == o.underline
                    && strike == o.strike && caps == o.caps && smallCaps == o.smallCaps && color == o.color
                    && highlight == o.highlight && shading == o.shading && vertAlign == o.vertAlign && spacing == o.spacing;
        }

        private static boolean eq(String a, String b) {
            return a == null ? b == null : a.equals(b);
        }
    }

    public static final int FIELD_NONE = 0, FIELD_PAGE = 1, FIELD_NUMPAGES = 2;

    public static class Text extends Inline {
        public String text;
        public RProps p;
        public int field;

        public Text(String t, RProps p) {
            text = t;
            this.p = p;
        }
    }

    public static final int BR_LINE = 0, BR_PAGE = 1, BR_COLUMN = 2;

    public static class Break extends Inline {
        public int type;
        public RProps p;

        public Break(int type, RProps p) {
            this.type = type;
            this.p = p;
        }
    }

    public static class Image extends Inline {
        public byte[] data;
        public float w, h; // pt
        public boolean anchor;
        /** Recorte (frações 0..1). */
        public float cropL, cropT, cropR, cropB;
        // âncora
        public String relH = "column", relV = "paragraph";
        public float offX, offY;
        public String alignH, alignV;
        public boolean behind, wrapNone;
        /** Ajuste de cor (marca d'água "desbotada"): saída = (cor − 0,5)·gain + 0,5 + black; alpha = opacidade. */
        public float gain = 1f, black = 0f, alpha = 1f;
        /** Caixa de texto (forma com texto) em vez de imagem. */
        public List<Block> textBox;
        public int boxFill;
        public Border boxLine;
    }
}
