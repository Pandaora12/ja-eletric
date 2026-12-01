package br.pdfleitor.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.LineHeightSpan;
import android.text.style.MetricAffectingSpan;
import android.text.style.ReplacementSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.TabStopSpan;
import android.text.style.UnderlineSpan;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import br.pdfleitor.core.rich.RDoc;

/**
 * Motor de layout paginado para documentos Word. Reproduz as regras do Word:
 * espaçamento antes/depois somados, entrelinha simples/múltipla/exata/mínima,
 * recuos e deslocamentos, numeração, tabulações (inclusive à direita e
 * centralizadas com pontilhado), controle de linhas órfãs/viúvas, "manter com
 * o próximo", tabelas com bordas/sombreamento/células mescladas que quebram
 * entre páginas repetindo o cabeçalho, imagens em linha e flutuantes,
 * caixas de texto, seções e cabeçalhos/rodapés com número de página.
 */
public class DocxRenderer {

    /** Unidades de layout por ponto (precisão de 1/4 pt nos StaticLayouts). */
    static final float S = 8f;

    public interface Sink {
        Canvas begin(float w, float h);

        void end();
    }

    public interface Progress {
        void onProgress(String msg);
    }

    interface Cmd {
        void draw(Canvas c);
    }

    static final class Page {
        RDoc.Section sec;
        int number;
        boolean firstOfSection;
        final List<Cmd> under = new ArrayList<Cmd>();
        final List<Cmd> cmds = new ArrayList<Cmd>();
    }

    private final RDoc doc;
    private final List<Page> pages = new ArrayList<Page>();
    private final Map<byte[], Bitmap> bitmaps = new HashMap<byte[], Bitmap>();
    private int fieldPage = 1, fieldTotal = 1;
    /** Seção da página sendo montada/desenhada (âncoras de imagens). */
    private RDoc.Section curSec;

    public DocxRenderer(RDoc doc) {
        this.doc = doc;
    }

    public int pageCount() {
        return pages.size();
    }

    // ================================================================== API

    public void render(Sink sink, Progress progress) {
        layoutAll(progress);
        fieldTotal = pages.size();
        for (int i = 0; i < pages.size(); i++) {
            Page pg = pages.get(i);
            if (progress != null && i % 4 == 0) progress.onProgress("Desenhando página " + (i + 1) + " de " + pages.size() + "…");
            Canvas c = sink.begin(pg.sec.pageW, pg.sec.pageH);
            c.drawColor(0xFFFFFFFF);
            for (Cmd cmd : pg.under) cmd.draw(c);
            drawHeaderFooter(c, pg);
            for (Cmd cmd : pg.cmds) cmd.draw(c);
            sink.end();
            if (i % 8 == 7) bitmaps.clear();
        }
        bitmaps.clear();
    }

    // ================================================================== paginação

    /** Contexto de página para itens que dependem da geometria (âncoras). */
    final class Flow {
        Page page;
        RDoc.Section sec;
        float top, bottom, left, width, y;
        boolean atTop = true, naturalBreak;
        int pageNumber;
        List<Item> headerRows;

        void newPage(boolean natural) {
            page = new Page();
            page.sec = sec;
            page.number = ++pageNumber;
            page.firstOfSection = pages.isEmpty() || pages.get(pages.size() - 1).sec != sec;
            pages.add(page);
            top = sec.mTop;
            float headerBottom = headerHeight(sec, page.firstOfSection);
            if (headerBottom > top) top = headerBottom;
            bottom = sec.pageH - sec.mBottom;
            float footerTop = footerTop(sec, page.firstOfSection);
            if (footerTop < bottom && footerTop > top + 72) bottom = footerTop;
            left = sec.mLeft;
            width = sec.pageW - sec.mLeft - sec.mRight;
            y = top;
            atTop = true;
            naturalBreak = natural;
        }

        void place(List<Item> items) {
            for (int i = 0; i < items.size(); i++) {
                Item it = items.get(i);
                if (it.breakBefore && !atTop) newPage(false);
                float before = atTop && naturalBreak ? 0 : it.before;
                if (it.keepNext && !atTop) {
                    float chain = before + it.h + it.after;
                    int j = i;
                    while (items.get(j).keepNext && j + 1 < items.size() && chain < bottom - top) {
                        j++;
                        Item n = items.get(j);
                        chain += n.before + n.h;
                        if (!n.keepNext) break;
                        chain += n.after;
                    }
                    if (y + chain > bottom + 0.5f && chain <= bottom - top) {
                        newPage(true);
                        before = 0;
                    }
                }
                if (y + before + it.h > bottom + 0.5f) {
                    float avail = bottom - y - before;
                    Item[] parts = it.split(avail);
                    if (parts != null && !atTop) {
                        y += before;
                        parts[0].place(this, left, y);
                        newPage(true);
                        repeatHeader(parts[1]);
                        items.set(i, parts[1]);
                        parts[1].before = 0;
                        i--;
                        continue;
                    }
                    if (!atTop) {
                        newPage(true);
                        before = 0;
                        repeatHeader(it);
                    } else if (it.h > bottom - top + 0.5f) {
                        Item[] p2 = it.split(bottom - y - before);
                        if (p2 != null) {
                            y += before;
                            p2[0].place(this, left, y);
                            newPage(true);
                            items.set(i, p2[1]);
                            i--;
                            continue;
                        }
                    }
                }
                y += before;
                curSec = sec;
                it.place(this, left, y);
                y += it.h + it.after;
                if (!it.invisible) atTop = false;
            }
        }

        private void repeatHeader(Item it) {
            if (!(it instanceof RowItem)) return;
            RowItem r = (RowItem) it;
            if (r.header || r.table.headers.isEmpty()) return;
            for (RowItem h : r.table.headers) {
                h.place(this, left, y);
                y += h.h;
                atTop = false;
            }
        }
    }

    private void layoutAll(Progress progress) {
        Flow flow = new Flow();
        int pageNumber = 0;
        for (int s = 0; s < doc.sections.size(); s++) {
            RDoc.Section sec = doc.sections.get(s);
            if (progress != null) progress.onProgress("Montando páginas…");
            boolean sameSize = flow.sec != null && Math.abs(flow.sec.pageW - sec.pageW) < 1 && Math.abs(flow.sec.pageH - sec.pageH) < 1;
            flow.sec = sec;
            if (sec.pageStart > 0) flow.pageNumber = sec.pageStart - 1;
            if (flow.page == null || !sec.continuous || !sameSize) {
                flow.newPage(false);
            } else {
                flow.page.sec = sec;
            }
            float width = sec.pageW - sec.mLeft - sec.mRight;
            List<Item> items = layoutBlocks(sec.blocks, width, true);
            flow.place(items);
            pageNumber = flow.pageNumber;
        }
        if (pages.isEmpty()) {
            RDoc.Section sec = doc.sections.isEmpty() ? new RDoc.Section() : doc.sections.get(0);
            flow.sec = sec;
            flow.newPage(false);
        }
    }

    // ================================================================== itens

    abstract static class Item {
        float h, before, after;
        boolean keepNext, breakBefore, invisible;

        abstract void place(Flow f, float x, float y);

        void placeIn(List<Cmd> out, List<Cmd> under, float x, float y) {
        }

        Item[] split(float avail) {
            return null;
        }
    }

    /** Layout de blocos (parágrafos e tabelas) em itens empilháveis. */
    List<Item> layoutBlocks(List<RDoc.Block> blocks, float width, boolean body) {
        List<Item> out = new ArrayList<Item>();
        RDoc.Para prev = null;
        for (int i = 0; i < blocks.size(); i++) {
            RDoc.Block b = blocks.get(i);
            if (b instanceof RDoc.Para) {
                RDoc.Para p = (RDoc.Para) b;
                RDoc.Para next = null;
                if (i + 1 < blocks.size() && blocks.get(i + 1) instanceof RDoc.Para) next = (RDoc.Para) blocks.get(i + 1);
                float before = p.before, after = p.after;
                if (p.contextual && prev != null && eq(prev.styleId, p.styleId)) before = 0;
                if (p.contextual && next != null && eq(next.styleId, p.styleId)) after = 0;
                out.addAll(layoutPara(p, width, before, after));
                prev = p;
            } else if (b instanceof RDoc.Table) {
                out.addAll(layoutTable((RDoc.Table) b, width));
                prev = null;
            }
        }
        return out;
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    // ================================================================== parágrafo

    /** Uma linha (ou faixa de linhas) de um parágrafo. */
    final class LineItem extends Item {
        final ParaLayout pl;
        final int line;

        LineItem(ParaLayout pl, int line) {
            this.pl = pl;
            this.line = line;
        }

        @Override
        void place(Flow f, float x, float y) {
            placeIn(f.page.cmds, f.page.under, x, y);
        }

        @Override
        void placeIn(List<Cmd> out, List<Cmd> under, float x, float y) {
            pl.drawLine(out, line, x, y, h);
            if (line == 0 && curSec != null) placeFloats(out, under, curSec, x, y);
        }

        void placeFloats(List<Cmd> out, List<Cmd> under, RDoc.Section s, float x, float y) {
            for (RDoc.Image img : pl.floats) {
                float w = img.w, hh = img.h;
                float fx, fy;
                String rh = img.relH == null ? "column" : img.relH;
                float refL, refW;
                if (rh.equals("page")) {
                    refL = 0;
                    refW = s.pageW;
                } else if (rh.equals("leftMargin") || rh.equals("insideMargin")) {
                    refL = 0;
                    refW = s.mLeft;
                } else if (rh.equals("rightMargin") || rh.equals("outsideMargin")) {
                    refL = s.pageW - s.mRight;
                    refW = s.mRight;
                } else if (rh.equals("character")) {
                    refL = x + pl.x0;
                    refW = pl.width;
                } else {
                    refL = s.mLeft;
                    refW = s.pageW - s.mLeft - s.mRight;
                }
                if (img.alignH != null) {
                    fx = img.alignH.equals("center") ? refL + (refW - w) / 2 : img.alignH.equals("right") || img.alignH.equals("outside")
                            ? refL + refW - w : refL;
                } else fx = refL + img.offX;
                String rv = img.relV == null ? "paragraph" : img.relV;
                float refT, refH;
                if (rv.equals("page")) {
                    refT = 0;
                    refH = s.pageH;
                } else if (rv.equals("margin")) {
                    refT = s.mTop;
                    refH = s.pageH - s.mTop - s.mBottom;
                } else if (rv.equals("topMargin")) {
                    refT = 0;
                    refH = s.mTop;
                } else if (rv.equals("bottomMargin")) {
                    refT = s.pageH - s.mBottom;
                    refH = s.mBottom;
                } else {
                    refT = y;
                    refH = h;
                }
                if (img.alignV != null) {
                    fy = img.alignV.equals("center") ? refT + (refH - hh) / 2 : img.alignV.equals("bottom") ? refT + refH - hh : refT;
                } else fy = refT + img.offY;
                addImageOrBox(img.behind ? under : out, img, fx, fy);
            }
        }
    }

    /** Bloco ocupando largura (imagem/caixa ancorada com quebra de texto). */
    final class FloatBlockItem extends Item {
        final RDoc.Image img;
        final float dx;

        FloatBlockItem(RDoc.Image img, float dx) {
            this.img = img;
            this.dx = dx;
            h = img.h;
        }

        @Override
        void place(Flow f, float x, float y) {
            placeIn(f.page.cmds, f.page.under, x, y);
        }

        @Override
        void placeIn(List<Cmd> out, List<Cmd> under, float x, float y) {
            addImageOrBox(out, img, x + dx, y);
        }
    }

    private void addImageOrBox(List<Cmd> out, final RDoc.Image img, final float x, final float y) {
        if (img.textBox != null) {
            final float w = img.w, h = img.h;
            if (img.boxFill != 0 || img.boxLine != null) {
                out.add(new Cmd() {
                    @Override
                    public void draw(Canvas c) {
                        if (img.boxFill != 0) {
                            Paint p = new Paint();
                            p.setColor(img.boxFill);
                            c.drawRect(x, y, x + w, y + h, p);
                        }
                        if (img.boxLine != null) {
                            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                            p.setStyle(Paint.Style.STROKE);
                            p.setStrokeWidth(Math.max(0.5f, img.boxLine.w));
                            p.setColor(img.boxLine.color);
                            c.drawRect(x, y, x + w, y + h, p);
                        }
                    }
                });
            }
            float inset = 7.2f, insetV = 3.6f;
            List<Item> items = layoutBlocks(img.textBox, Math.max(10, w - 2 * inset), false);
            float yy = y + insetV;
            for (Item it : items) {
                yy += it.before;
                it.placeIn(out, out, x + inset, yy);
                yy += it.h + it.after;
            }
            return;
        }
        out.add(new ImageCmd(img, x, y, img.w, img.h));
    }

    /** Resultado do layout de um parágrafo. */
    final class ParaLayout {
        StaticLayout layout;
        float x0; // deslocamento horizontal do layout em relação à margem do bloco
        float width;
        RDoc.Para p;
        String label;
        TextPaint labelPaint;
        float labelX;
        float baseSize;
        final List<RDoc.Image> floats = new ArrayList<RDoc.Image>();
        // linha manual com tabulações alinhadas
        List<float[]> tabSegs; // {x, layoutIndex}
        List<StaticLayout> tabLayouts;
        List<float[]> leaders; // {x1, x2}
        TextPaint leaderPaint;
        float tabBaseline;
        float lineTopPad; // borda superior

        float lineTop(int i) {
            return layout.getLineTop(i) / S;
        }

        float lineHeight(int i) {
            return (layout.getLineBottom(i) - layout.getLineTop(i)) / S;
        }

        void drawLine(List<Cmd> out, final int line, final float x, final float y, final float h) {
            final RDoc.Para para = p;
            // sombreamento
            if (para.shading != 0) {
                final float sx = x + para.indLeft - (para.bLeft != null ? para.bLeft.space : 0);
                final float sw = width - para.indLeft - para.indRight + (para.bLeft != null ? para.bLeft.space : 0)
                        + (para.bRight != null ? para.bRight.space : 0);
                out.add(new Cmd() {
                    @Override
                    public void draw(Canvas c) {
                        Paint pt = new Paint();
                        pt.setColor(para.shading);
                        c.drawRect(sx, y, sx + sw, y + h + 0.3f, pt);
                    }
                });
            }
            final float innerY = y + (line == 0 ? lineTopPad : 0);
            if (tabLayouts != null) {
                for (int k = 0; k < tabLayouts.size(); k++) {
                    final StaticLayout sl = tabLayouts.get(k);
                    final float sx = x + tabSegs.get(k)[0];
                    final float dy = tabBaseline - sl.getLineBaseline(0) / S;
                    out.add(new TextCmd(sl, 0, 0, sx, innerY + dy));
                }
                if (leaders != null) {
                    for (final float[] ld : leaders) {
                        out.add(new Cmd() {
                            @Override
                            public void draw(Canvas c) {
                                String dot = String.valueOf((char) ld[2]);
                                float dw = leaderPaint.measureText(dot) / S + 1.2f;
                                c.save();
                                c.scale(1 / S, 1 / S);
                                for (float xx = x + ld[0] + 1; xx + dw <= x + ld[1]; xx += dw) {
                                    c.drawText(dot, xx * S, (innerY + tabBaseline) * S, leaderPaint);
                                }
                                c.restore();
                            }
                        });
                    }
                }
            } else {
                out.add(new TextCmd(layout, line, line, x + x0, innerY - lineTop(line)));
            }
            if (line == 0 && label != null) {
                final float bx = x + labelX;
                final float base = innerY + (layout.getLineBaseline(0) - layout.getLineTop(0)) / S;
                out.add(new Cmd() {
                    @Override
                    public void draw(Canvas c) {
                        c.save();
                        c.scale(1 / S, 1 / S);
                        c.drawText(label, bx * S, base * S, labelPaint);
                        c.restore();
                    }
                });
            }
            // bordas
            final float bx1 = x + para.indLeft - (para.bLeft != null ? para.bLeft.space + para.bLeft.w : 0);
            final float bx2 = x + width - para.indRight + (para.bRight != null ? para.bRight.space + para.bRight.w : 0);
            if (line == 0 && para.bTop != null) out.add(new LineCmd(bx1, y + para.bTop.w / 2, bx2, y + para.bTop.w / 2, para.bTop));
            if (line == layout.getLineCount() - 1 && para.bBottom != null) {
                float by = y + h - para.bBottom.w / 2;
                out.add(new LineCmd(bx1, by, bx2, by, para.bBottom));
            }
            if (para.bLeft != null) out.add(new LineCmd(bx1, y, bx1, y + h, para.bLeft));
            if (para.bRight != null) out.add(new LineCmd(bx2, y, bx2, y + h, para.bRight));
        }
    }

    private List<Item> layoutPara(RDoc.Para p, float width, float before, float after) {
        // divide em trechos nas quebras de página
        List<List<RDoc.Inline>> segs = new ArrayList<List<RDoc.Inline>>();
        List<RDoc.Inline> cur = new ArrayList<RDoc.Inline>();
        for (RDoc.Inline in : p.inlines) {
            if (in instanceof RDoc.Break && ((RDoc.Break) in).type != RDoc.BR_LINE) {
                segs.add(cur);
                cur = new ArrayList<RDoc.Inline>();
            } else cur.add(in);
        }
        segs.add(cur);
        List<Item> out = new ArrayList<Item>();
        for (int s = 0; s < segs.size(); s++) {
            List<RDoc.Inline> seg = segs.get(s);
            boolean first = s == 0, last = s == segs.size() - 1;
            if (!first && seg.isEmpty() && last) {
                // quebra de página no fim do parágrafo: o próximo conteúdo começa na nova página
                Item marker = new Item() {
                    @Override
                    void place(Flow f, float x, float y) {
                    }
                };
                marker.breakBefore = true;
                marker.invisible = true;
                marker.h = 0;
                out.add(marker);
                continue;
            }
            // imagens ancoradas com quebra de texto viram blocos antes do texto
            List<RDoc.Inline> inl = new ArrayList<RDoc.Inline>();
            List<RDoc.Image> floats = new ArrayList<RDoc.Image>();
            for (RDoc.Inline in : seg) {
                if (in instanceof RDoc.Image && ((RDoc.Image) in).anchor) {
                    RDoc.Image img = (RDoc.Image) in;
                    boolean block = !img.wrapNone && !img.behind && !"page".equals(img.relV) && !"margin".equals(img.relV)
                            && !"topMargin".equals(img.relV) && !"bottomMargin".equals(img.relV);
                    if (block) {
                        float dx = img.alignH != null ? (img.alignH.equals("center") ? (width - img.w) / 2
                                : img.alignH.equals("right") ? width - img.w : 0) : Math.max(0, Math.min(width - img.w, img.offX));
                        FloatBlockItem fb = new FloatBlockItem(img, Math.max(0, dx));
                        fb.after = 4;
                        out.add(fb);
                    } else floats.add(img);
                } else inl.add(in);
            }
            ParaLayout pl = buildLayout(p, inl, width, first);
            pl.floats.addAll(floats);
            int n = pl.tabLayouts != null ? 1 : pl.layout.getLineCount();
            for (int i = 0; i < n; i++) {
                LineItem li = new LineItem(pl, i);
                li.h = pl.tabLayouts != null ? pl.lineHeight(0) : pl.lineHeight(i);
                if (i == 0) {
                    li.h += pl.lineTopPad;
                    if (first) li.before = before;
                    if (!first) li.breakBefore = true;
                    else if (p.pageBreakBefore) li.breakBefore = true;
                }
                if (i == n - 1) {
                    if (last) li.after = after;
                    if (p.bBottom != null) li.h += p.bBottom.space + p.bBottom.w;
                }
                if (p.keepNext && last) li.keepNext = true;
                if (p.keepLines && i < n - 1) li.keepNext = true;
                if (p.widowControl && n >= 2) {
                    if (i == 0) li.keepNext = true;
                    if (i == n - 2) li.keepNext = true;
                }
                out.add(li);
            }
        }
        return out;
    }

    private ParaLayout buildLayout(RDoc.Para p, List<RDoc.Inline> inl, float width, boolean withLabel) {
        ParaLayout pl = new ParaLayout();
        pl.p = p;
        pl.width = width;
        RDoc.RProps mark = p.mark != null ? p.mark : new RDoc.RProps();
        SpannableStringBuilder sb = new SpannableStringBuilder();
        float maxSize = 0;
        String mainFont = null;
        int mainLen = -1;
        Map<String, Integer> fontCount = new HashMap<String, Integer>();
        for (RDoc.Inline in : inl) {
            if (in instanceof RDoc.Text) {
                RDoc.Text t = (RDoc.Text) in;
                String s = t.field == RDoc.FIELD_PAGE ? String.valueOf(fieldPage)
                        : t.field == RDoc.FIELD_NUMPAGES ? String.valueOf(fieldTotal) : t.text;
                if (s.isEmpty()) continue;
                if (t.p.caps || t.p.smallCaps) s = s.toUpperCase();
                int st = sb.length();
                sb.append(s);
                applyRun(sb, st, sb.length(), t.p);
                maxSize = Math.max(maxSize, t.p.size);
                Integer c = fontCount.get(t.p.font);
                int nc = (c == null ? 0 : c) + s.length();
                fontCount.put(t.p.font, nc);
                if (nc > mainLen) {
                    mainLen = nc;
                    mainFont = t.p.font;
                }
            } else if (in instanceof RDoc.Break) {
                int st = sb.length();
                sb.append('\n');
                RDoc.RProps bp = ((RDoc.Break) in).p != null ? ((RDoc.Break) in).p : mark;
                applyRun(sb, st, sb.length(), bp);
            } else if (in instanceof RDoc.Image) {
                RDoc.Image img = (RDoc.Image) in;
                int st = sb.length();
                sb.append('￼');
                sb.setSpan(new InlineImageSpan(img), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        if (sb.length() == 0) {
            sb.append('​');
            applyRun(sb, 0, 1, mark);
            mainFont = mark.font;
            maxSize = mark.size;
        } else {
            // a marca de parágrafo também influencia a altura da última linha
            int st = sb.length();
            sb.append('​');
            applyRun(sb, st, sb.length(), mark);
        }
        if (mainFont == null) mainFont = mark.font;
        if (maxSize <= 0) maxSize = mark.size;
        pl.baseSize = maxSize;

        // geometria
        float left = p.indLeft, right = p.indRight;
        float firstStart = p.indLeft + p.indFirst;
        float textFirst = firstStart;
        if (withLabel && p.listText != null) {
            RDoc.RProps lp = p.listProps != null ? p.listProps : mark;
            TextPaint ltp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
            ltp.setTypeface(FontBook.get(lp.font, lp.bold, lp.italic));
            ltp.setTextSize(lp.size * S);
            ltp.setColor(lp.color);
            pl.label = p.listText;
            pl.labelPaint = ltp;
            pl.labelX = firstStart;
            float labelEnd = firstStart + ltp.measureText(p.listText) / S;
            if (p.listTab) {
                if (p.indFirst < 0 && labelEnd < left - 0.5f) textFirst = left;
                else textFirst = nextTab(p, labelEnd + 0.5f);
            } else textFirst = labelEnd;
        }
        float x0 = Math.max(-200, Math.min(textFirst, left));
        pl.x0 = x0;
        float layoutW = Math.max(12, width - right - x0);
        int firstOff = Math.round((textFirst - x0) * S), restOff = Math.round((left - x0) * S);
        if (firstOff > 0 || restOff > 0) {
            sb.setSpan(new LeadingMarginSpan.Standard(Math.max(0, firstOff), Math.max(0, restOff)), 0, sb.length(),
                    Spanned.SPAN_INCLUSIVE_INCLUSIVE);
        }
        // tabulações
        boolean hasTab = false;
        for (int i = 0; i < sb.length(); i++) if (sb.charAt(i) == '\t') hasTab = true;
        if (hasTab) {
            for (RDoc.Tab t : p.tabs) {
                if (t.align == 0) {
                    final int pos = Math.round((t.pos - x0 - (textFirst - x0)) * S);
                    if (pos > 0) sb.setSpan(new FixedTab(pos), 0, sb.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
                }
            }
            float dt = doc.defaultTab > 1 ? doc.defaultTab : 36;
            for (float pos = dt; pos < width + dt; pos += dt) {
                final int px = Math.round((pos - textFirst) * S);
                if (px > 0) sb.setSpan(new FixedTab(px), 0, sb.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
            }
        }
        TextPaint np = new TextPaint();
        np.setTypeface(FontBook.get(mainFont, false, false));
        np.setTextSize(Math.round(maxSize * S));
        Paint.FontMetricsInt nfm = np.getFontMetricsInt();
        sb.setSpan(new WordLineSpan(p, FontBook.lineFactor(mainFont), maxSize * FontBook.wordSingle(mainFont) * S,
                nfm.descent - nfm.ascent), 0, sb.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);

        TextPaint base = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
        base.setTypeface(FontBook.get(mark.font, mark.bold, mark.italic));
        base.setTextSize(mark.size * S);
        base.setColor(0xFF000000);
        Layout.Alignment al = p.align == RDoc.AL_CENTER ? Layout.Alignment.ALIGN_CENTER
                : p.align == RDoc.AL_RIGHT ? Layout.Alignment.ALIGN_OPPOSITE : Layout.Alignment.ALIGN_NORMAL;
        pl.layout = build(sb, base, Math.round(layoutW * S), al, p.align == RDoc.AL_JUSTIFY);
        if (p.bTop != null) pl.lineTopPad = p.bTop.space + p.bTop.w;

        // linha com tabulações alinhadas (direita/centro/pontilhado): posiciona manualmente
        if (hasTab && pl.layout.getLineCount() == 1 && needsManualTabs(p)) manualTabs(pl, sb, base, textFirst, al);
        return pl;
    }

    private static boolean needsManualTabs(RDoc.Para p) {
        for (RDoc.Tab t : p.tabs) if (t.align != 0 || t.leader != 0) return true;
        return false;
    }

    private float nextTab(RDoc.Para p, float x) {
        float best = Float.MAX_VALUE;
        for (RDoc.Tab t : p.tabs) if (t.pos > x && t.pos < best) best = t.pos;
        if (p.indFirst < 0 && p.indLeft > x && p.indLeft < best) best = p.indLeft;
        if (best != Float.MAX_VALUE) return best;
        float dt = doc.defaultTab > 1 ? doc.defaultTab : 36;
        return (float) (Math.floor(x / dt) + 1) * dt;
    }

    private void manualTabs(ParaLayout pl, SpannableStringBuilder sb, TextPaint base, float textFirst, Layout.Alignment al) {
        List<int[]> ranges = new ArrayList<int[]>();
        int st = 0;
        for (int i = 0; i <= sb.length(); i++) {
            if (i == sb.length() || sb.charAt(i) == '\t') {
                ranges.add(new int[]{st, i});
                st = i + 1;
            }
        }
        List<StaticLayout> lays = new ArrayList<StaticLayout>();
        List<float[]> segs = new ArrayList<float[]>();
        List<float[]> leaders = new ArrayList<float[]>();
        float x = textFirst;
        float dt = doc.defaultTab > 1 ? doc.defaultTab : 36;
        for (int k = 0; k < ranges.size(); k++) {
            int[] r = ranges.get(k);
            CharSequence part = sb.subSequence(r[0], r[1]);
            SpannableStringBuilder ps = new SpannableStringBuilder(part);
            // remove recuos herdados
            for (LeadingMarginSpan lm : ps.getSpans(0, ps.length(), LeadingMarginSpan.class)) ps.removeSpan(lm);
            float w = Layout.getDesiredWidth(ps, base) / S;
            float segX = x;
            if (k > 0) {
                RDoc.Tab tab = null;
                for (RDoc.Tab t : pl.p.tabs) if (t.pos > x + 0.5f && (tab == null || t.pos < tab.pos)) tab = t;
                if (tab == null) {
                    segX = (float) (Math.floor(x / dt) + 1) * dt;
                } else if (tab.align == 2) segX = tab.pos - w;
                else if (tab.align == 1) segX = tab.pos - w / 2;
                else segX = tab.pos;
                if (segX < x) segX = x;
                if (tab != null && tab.leader != 0) leaders.add(new float[]{x, segX - 1, tab.leader});
            }
            if (segX + w > pl.width - pl.p.indRight + 1) return; // não cabe: mantém o layout padrão
            StaticLayout sl = build(ps, base, Math.max(1, Math.round((w + 2) * S)), Layout.Alignment.ALIGN_NORMAL, false);
            lays.add(sl);
            segs.add(new float[]{segX});
            x = segX + w;
        }
        pl.tabLayouts = lays;
        pl.tabSegs = segs;
        pl.leaders = leaders.isEmpty() ? null : leaders;
        pl.tabBaseline = (pl.layout.getLineBaseline(0) - pl.layout.getLineTop(0)) / S;
        TextPaint lp = new TextPaint(base);
        RDoc.RProps mark = pl.p.mark;
        if (!pl.p.inlines.isEmpty()) {
            for (RDoc.Inline in : pl.p.inlines) if (in instanceof RDoc.Text) {
                mark = ((RDoc.Text) in).p;
                break;
            }
        }
        lp.setTypeface(FontBook.get(mark.font, false, false));
        lp.setTextSize(mark.size * S);
        lp.setColor(mark.color);
        pl.leaderPaint = lp;
    }

    @SuppressWarnings("deprecation")
    static StaticLayout build(CharSequence text, TextPaint paint, int width, Layout.Alignment al, boolean justify) {
        if (Build.VERSION.SDK_INT >= 23) {
            StaticLayout.Builder b = StaticLayout.Builder.obtain(text, 0, text.length(), paint, Math.max(1, width))
                    .setAlignment(al).setIncludePad(false).setLineSpacing(0, 1f)
                    .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
            if (justify && Build.VERSION.SDK_INT >= 26) {
                try {
                    b.getClass().getMethod("setJustificationMode", int.class).invoke(b, 1);
                } catch (Exception ignored) {
                }
            }
            if (Build.VERSION.SDK_INT >= 28) {
                try {
                    b.getClass().getMethod("setUseLineSpacingFromFallbacks", boolean.class).invoke(b, false);
                } catch (Exception ignored) {
                }
            }
            return b.build();
        }
        return new StaticLayout(text, 0, text.length(), paint, Math.max(1, width), al, 1f, 0, false, null, 0);
    }

    private void applyRun(SpannableStringBuilder sb, int st, int en, RDoc.RProps r) {
        int f = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
        float size = r.size;
        if (r.vertAlign != 0) size *= 0.65f;
        if (r.smallCaps && !r.caps) size *= 0.8f;
        sb.setSpan(new FontSpan(FontBook.get(r.font, r.bold, r.italic), r.spacing / Math.max(1, size),
                0), st, en, f);
        sb.setSpan(new AbsoluteSizeSpan(Math.max(1, Math.round(size * S))), st, en, f);
        if (r.color != 0xFF000000) sb.setSpan(new ForegroundColorSpan(r.color), st, en, f);
        if (r.underline) sb.setSpan(new UnderlineSpan(), st, en, f);
        if (r.strike) sb.setSpan(new StrikethroughSpan(), st, en, f);
        int bg = r.highlight != 0 ? r.highlight : r.shading;
        if (bg != 0) sb.setSpan(new BackgroundColorSpan(bg), st, en, f);
        if (r.vertAlign != 0) {
            // sobrescrito/subscrito desenhado deslocado, sem alterar a métrica da linha
            sb.setSpan(new ShiftSpan(r.vertAlign == 1 ? -r.size * 0.33f * S : r.size * 0.14f * S), st, en, f);
        }
    }

    static final class ShiftSpan extends ReplacementSpan {
        final float shift;

        ShiftSpan(float shift) {
            this.shift = shift;
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            if (fm != null) paint.getFontMetricsInt(fm);
            return Math.round(paint.measureText(text, start, end));
        }

        @Override
        public void draw(Canvas c, CharSequence text, int start, int end, float x, int top, int y, int bottom, Paint paint) {
            c.drawText(text, start, end, x, y + shift, paint);
        }
    }

    // ================================================================== spans

    static final class FontSpan extends MetricAffectingSpan {
        final Typeface tf;
        final float letter;
        final float shift;

        FontSpan(Typeface tf, float letter, float shift) {
            this.tf = tf;
            this.letter = letter;
            this.shift = shift;
        }

        private void apply(TextPaint p) {
            p.setTypeface(tf);
            if (letter != 0) p.setLetterSpacing(letter);
            if (shift != 0) p.baselineShift += (int) shift;
        }

        @Override
        public void updateDrawState(TextPaint p) {
            apply(p);
        }

        @Override
        public void updateMeasureState(TextPaint p) {
            apply(p);
        }
    }

    static final class FixedTab implements TabStopSpan {
        final int pos;

        FixedTab(int pos) {
            this.pos = pos;
        }

        @Override
        public int getTabStop() {
            return pos;
        }
    }

    /** Altura de linha segundo as regras do Word. */
    static final class WordLineSpan implements LineHeightSpan {
        final int rule;
        final float line, factor, baseSingle;
        final int baseNatural;

        WordLineSpan(RDoc.Para p, float factor, float baseSingle, int baseNatural) {
            rule = p.lineRule;
            line = p.line;
            this.factor = factor;
            this.baseSingle = baseSingle;
            this.baseNatural = baseNatural;
        }

        // o StaticLayout reaproveita o mesmo FontMetricsInt entre linhas: memoriza
        // a saída para não acumular o ajuste
        private int outAscent = Integer.MIN_VALUE, outDescent, inAscent;

        @Override
        public void chooseHeight(CharSequence text, int start, int end, int spanstartv, int v, Paint.FontMetricsInt fm) {
            if (fm.ascent == outAscent && fm.descent == outDescent) fm.ascent = inAscent;
            int natural = fm.descent - fm.ascent;
            int origAscent = fm.ascent;
            // linhas só com o texto principal usam a altura exata do Word (sem arredondamento)
            float single = natural <= baseNatural + 1 ? baseSingle : natural * factor;
            float target;
            if (rule == RDoc.LINE_EXACT) target = line * S;
            else if (rule == RDoc.LINE_ATLEAST) target = Math.max(single, line * S);
            else target = single + (line - 1f) * Math.min(single, baseSingle);
            int t = Math.max(1, Math.round(target));
            fm.ascent = fm.descent - t;
            fm.top = fm.ascent;
            fm.bottom = fm.descent;
            inAscent = origAscent;
            outAscent = fm.ascent;
            outDescent = fm.descent;
        }
    }

    /** Imagem dentro da linha de texto. */
    final class InlineImageSpan extends ReplacementSpan {
        final RDoc.Image img;

        InlineImageSpan(RDoc.Image img) {
            this.img = img;
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            if (fm != null) {
                int h = Math.round(img.h * S);
                fm.ascent = -h;
                fm.descent = 0;
                fm.top = -h;
                fm.bottom = 0;
            }
            return Math.round(img.w * S);
        }

        @Override
        public void draw(Canvas c, CharSequence text, int start, int end, float x, int top, int y, int bottom, Paint paint) {
            float w = img.w * S, h = img.h * S;
            drawImage(c, img, x, y - h, w, h);
        }
    }

    // ================================================================== tabelas

    final class TableLayout {
        final List<RowItem> headers = new ArrayList<RowItem>();
    }

    final class CellLayout {
        RDoc.Cell cell;
        float x, w;
        float marL, marR, marT, marB;
        List<Item> items = new ArrayList<Item>();
        float contentH;
        int rowSpan = 1;
        boolean continuation;
        boolean lastOfGroup = true;
        float groupH;
    }

    final class RowItem extends Item {
        TableLayout table;
        boolean header, splittable;
        final List<CellLayout> cells = new ArrayList<CellLayout>();
        float tableX;

        @Override
        void place(Flow f, float x, float y) {
            placeIn(f.page.cmds, f.page.under, x, y);
        }

        @Override
        void placeIn(List<Cmd> out, List<Cmd> under, float x, float y) {
            for (CellLayout c : cells) {
                if (c.continuation) continue;
                float ch = c.rowSpan > 1 ? Math.max(h, c.groupH) : h;
                final float cx = x + tableX + c.x, cy = y;
                if (c.cell.shading != 0) {
                    final int col = c.cell.shading;
                    final float cw = c.w, chh = ch;
                    out.add(new Cmd() {
                        @Override
                        public void draw(Canvas cv) {
                            Paint p = new Paint();
                            p.setColor(col);
                            cv.drawRect(cx, cy, cx + cw, cy + chh, p);
                        }
                    });
                }
                float off = c.marT;
                if (c.cell.vAlign == 1) off = Math.max(c.marT, (ch - c.contentH) / 2);
                else if (c.cell.vAlign == 2) off = Math.max(c.marT, ch - c.contentH - c.marB);
                float yy = y + off;
                for (int i = 0; i < c.items.size(); i++) {
                    Item it = c.items.get(i);
                    yy += it.before;
                    it.placeIn(out, under, cx + c.marL, yy);
                    yy += it.h + it.after;
                }
            }
            // bordas por cima do conteúdo
            for (CellLayout c : cells) {
                float cx = x + tableX + c.x;
                RDoc.Cell cell = c.cell;
                if (!c.continuation && cell.top != null) out.add(new LineCmd(cx, y, cx + c.w, y, cell.top));
                if (cell.left != null) out.add(new LineCmd(cx, y, cx, y + h, cell.left));
                if (cell.right != null) out.add(new LineCmd(cx + c.w, y, cx + c.w, y + h, cell.right));
                if (c.lastOfGroup && cell.bottom != null) out.add(new LineCmd(cx, y + h, cx + c.w, y + h, cell.bottom));
            }
        }

        @Override
        Item[] split(float avail) {
            if (!splittable) return null;
            RowItem a = copyShell(), b = copyShell();
            boolean any = false, rest = false;
            float maxA = 0, maxB = 0;
            for (CellLayout c : cells) {
                CellLayout ca = shell(c), cb = shell(c);
                float used = c.marT;
                int i = 0;
                for (; i < c.items.size(); i++) {
                    Item it = c.items.get(i);
                    float need = (i == 0 ? 0 : it.before) + it.h + it.after;
                    if (i == 0) need += it.before;
                    if (used + need > avail - c.marB) break;
                    used += need;
                    ca.items.add(it);
                }
                for (int k = i; k < c.items.size(); k++) cb.items.add(c.items.get(k));
                if (!ca.items.isEmpty()) any = true;
                if (!cb.items.isEmpty()) rest = true;
                ca.contentH = itemsHeight(ca.items);
                cb.contentH = itemsHeight(cb.items);
                maxA = Math.max(maxA, ca.contentH + c.marT + c.marB);
                maxB = Math.max(maxB, cb.contentH + c.marT + c.marB);
                a.cells.add(ca);
                b.cells.add(cb);
            }
            if (!any || !rest) return null;
            a.h = Math.min(avail, Math.max(maxA, avail));
            b.h = maxB;
            return new Item[]{a, b};
        }

        private RowItem copyShell() {
            RowItem r = new RowItem();
            r.table = table;
            r.header = header;
            r.splittable = true;
            r.tableX = tableX;
            return r;
        }

        private CellLayout shell(CellLayout c) {
            CellLayout n = new CellLayout();
            n.cell = c.cell;
            n.x = c.x;
            n.w = c.w;
            n.marL = c.marL;
            n.marR = c.marR;
            n.marT = c.marT;
            n.marB = c.marB;
            return n;
        }
    }

    private static float itemsHeight(List<Item> items) {
        float h = 0;
        for (Item it : items) h += it.before + it.h + it.after;
        return h;
    }

    private List<Item> layoutTable(RDoc.Table t, float width) {
        List<Item> out = new ArrayList<Item>();
        if (t.rows.isEmpty()) return out;
        int cols = t.grid.length;
        int maxCells = 0;
        for (RDoc.Row r : t.rows) {
            int n = 0;
            for (RDoc.Cell c : r.cells) n += c.span;
            maxCells = Math.max(maxCells, n);
        }
        float[] grid;
        float total = 0;
        if (cols >= maxCells && cols > 0) {
            grid = t.grid.clone();
            for (float g : grid) total += g;
        } else {
            grid = new float[Math.max(1, maxCells)];
            for (int i = 0; i < grid.length; i++) grid[i] = width / grid.length;
            total = width;
        }
        if (total < 1) {
            for (int i = 0; i < grid.length; i++) grid[i] = width / grid.length;
            total = width;
        }
        float avail = width - t.indent;
        if (total > avail * 1.01f && avail > 50) {
            float k = avail / total;
            for (int i = 0; i < grid.length; i++) grid[i] *= k;
            total = avail;
        }
        float[] colX = new float[grid.length + 1];
        for (int i = 0; i < grid.length; i++) colX[i + 1] = colX[i] + grid[i];
        float tableX = t.indent;
        if (t.align == 1) tableX = (width - total) / 2;
        else if (t.align == 2) tableX = width - total;

        TableLayout tl = new TableLayout();
        List<RowItem> rows = new ArrayList<RowItem>();
        // mapa de mesclagem vertical
        for (int r = 0; r < t.rows.size(); r++) {
            RDoc.Row row = t.rows.get(r);
            RowItem ri = new RowItem();
            ri.table = tl;
            ri.header = row.header && r == headerPrefix(t, r);
            ri.tableX = tableX;
            int col = 0;
            boolean hasMerge = false;
            float rowH = 0;
            for (RDoc.Cell c : row.cells) {
                CellLayout cl = new CellLayout();
                cl.cell = c;
                int c0 = Math.min(col, grid.length - 1), c1 = Math.min(col + c.span, grid.length);
                cl.x = colX[c0];
                cl.w = Math.max(4, colX[c1] - colX[c0]);
                cl.marL = c.marL != null ? c.marL : t.cellMarL;
                cl.marR = c.marR != null ? c.marR : t.cellMarR;
                cl.marT = c.marT != null ? c.marT : t.cellMarT;
                cl.marB = c.marB != null ? c.marB : t.cellMarB;
                if (c.vMerge == RDoc.VM_CONTINUE) {
                    cl.continuation = true;
                    hasMerge = true;
                } else {
                    cl.items = layoutBlocks(c.blocks, Math.max(4, cl.w - cl.marL - cl.marR), false);
                    // o "after" do último parágrafo conta dentro da célula
                    cl.contentH = itemsHeight(cl.items);
                    if (c.vMerge == RDoc.VM_RESTART) {
                        hasMerge = true;
                        cl.rowSpan = countSpan(t, r, col);
                    } else rowH = Math.max(rowH, cl.contentH + cl.marT + cl.marB);
                }
                col += c.span;
                ri.cells.add(cl);
            }
            if (row.exact && row.height > 0) rowH = row.height;
            else rowH = Math.max(rowH, row.height);
            if (rowH < 1) rowH = 12;
            ri.h = rowH;
            ri.splittable = !row.cantSplit && !hasMerge && !row.exact;
            rows.add(ri);
        }
        // mesclagens verticais: garante altura e marca último da cadeia
        for (int r = 0; r < rows.size(); r++) {
            RowItem ri = rows.get(r);
            for (CellLayout cl : ri.cells) {
                if (cl.rowSpan > 1) {
                    float sum = 0;
                    int end = Math.min(rows.size(), r + cl.rowSpan);
                    for (int k = r; k < end; k++) sum += rows.get(k).h;
                    float need = cl.contentH + cl.marT + cl.marB;
                    if (need > sum) {
                        rows.get(end - 1).h += need - sum;
                        sum = need;
                    }
                    cl.groupH = sum;
                    cl.lastOfGroup = false;
                    // marca as continuações (todas menos a última não desenham borda inferior)
                    for (int k = r + 1; k < end; k++) {
                        for (CellLayout cc : rows.get(k).cells) {
                            if (cc.continuation && Math.abs(cc.x - cl.x) < 0.5f) cc.lastOfGroup = k == end - 1;
                        }
                    }
                }
            }
        }
        for (RowItem ri : rows) {
            if (ri.header) tl.headers.add(ri);
            out.add(ri);
        }
        // tabela seguida de texto: pequena folga como no Word (0)
        return out;
    }

    private static int headerPrefix(RDoc.Table t, int r) {
        // só linhas de cabeçalho contíguas desde a primeira são repetidas
        for (int i = 0; i <= r; i++) if (!t.rows.get(i).header) return -1;
        return r;
    }

    private static int countSpan(RDoc.Table t, int r, int col) {
        int span = 1;
        for (int k = r + 1; k < t.rows.size(); k++) {
            int c = 0;
            boolean cont = false;
            for (RDoc.Cell cell : t.rows.get(k).cells) {
                if (c == col) {
                    cont = cell.vMerge == RDoc.VM_CONTINUE;
                    break;
                }
                c += cell.span;
                if (c > col) break;
            }
            if (!cont) break;
            span++;
        }
        return span;
    }

    // ================================================================== cabeçalho e rodapé

    private float headerHeight(RDoc.Section s, boolean first) {
        List<RDoc.Block> hb = first && s.titlePg ? s.headerFirst : s.header;
        if (hb == null || hb.isEmpty()) return 0;
        List<Item> items = layoutBlocks(hb, s.pageW - s.mLeft - s.mRight, false);
        return s.mHeader + itemsHeight(items);
    }

    private float footerTop(RDoc.Section s, boolean first) {
        List<RDoc.Block> fb = first && s.titlePg ? s.footerFirst : s.footer;
        if (fb == null || fb.isEmpty()) return s.pageH;
        List<Item> items = layoutBlocks(fb, s.pageW - s.mLeft - s.mRight, false);
        return s.pageH - s.mFooter - itemsHeight(items);
    }

    private void drawHeaderFooter(Canvas c, Page pg) {
        RDoc.Section s = pg.sec;
        curSec = s;
        boolean first = pg.firstOfSection && s.titlePg;
        fieldPage = pg.number;
        List<RDoc.Block> hb = first ? s.headerFirst : s.header;
        List<RDoc.Block> fb = first ? s.footerFirst : s.footer;
        float width = s.pageW - s.mLeft - s.mRight;
        if (hb != null && !hb.isEmpty()) {
            List<Item> items = layoutBlocks(hb, width, false);
            List<Cmd> cmds = new ArrayList<Cmd>();
            float y = s.mHeader;
            for (Item it : items) {
                y += it.before;
                it.placeIn(cmds, cmds, s.mLeft, y);
                y += it.h + it.after;
            }
            for (Cmd cmd : cmds) cmd.draw(c);
        }
        if (fb != null && !fb.isEmpty()) {
            List<Item> items = layoutBlocks(fb, width, false);
            float total = itemsHeight(items);
            List<Cmd> cmds = new ArrayList<Cmd>();
            float y = s.pageH - s.mFooter - total;
            for (Item it : items) {
                y += it.before;
                it.placeIn(cmds, cmds, s.mLeft, y);
                y += it.h + it.after;
            }
            for (Cmd cmd : cmds) cmd.draw(c);
        }
        // floats do cabeçalho (ex.: logotipos ancorados) são desenhados como imagens simples
    }

    // ================================================================== comandos de desenho

    static final class TextCmd implements Cmd {
        final StaticLayout l;
        final int line0, line1;
        final float x, y;

        TextCmd(StaticLayout l, int line0, int line1, float x, float y) {
            this.l = l;
            this.line0 = line0;
            this.line1 = line1;
            this.x = x;
            this.y = y;
        }

        @Override
        public void draw(Canvas c) {
            int top = l.getLineTop(line0), bottom = l.getLineBottom(line1);
            c.save();
            c.translate(x, y);
            c.scale(1 / S, 1 / S);
            c.clipRect(-S * 300, top, l.getWidth() + S * 300, bottom);
            l.draw(c);
            c.restore();
        }
    }

    static final class LineCmd implements Cmd {
        final float x1, y1, x2, y2;
        final RDoc.Border b;

        LineCmd(float x1, float y1, float x2, float y2, RDoc.Border b) {
            this.x1 = x1;
            this.y1 = y1;
            this.x2 = x2;
            this.y2 = y2;
            this.b = b;
        }

        @Override
        public void draw(Canvas c) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(b.color);
            p.setStrokeWidth(Math.max(0.35f, b.dbl ? b.w / 3 : b.w));
            p.setStrokeCap(Paint.Cap.SQUARE);
            if (b.dbl) {
                float d = Math.max(0.8f, b.w / 2);
                boolean horiz = Math.abs(y1 - y2) < 0.01f;
                if (horiz) {
                    c.drawLine(x1, y1 - d, x2, y2 - d, p);
                    c.drawLine(x1, y1 + d, x2, y2 + d, p);
                } else {
                    c.drawLine(x1 - d, y1, x2 - d, y2, p);
                    c.drawLine(x1 + d, y1, x2 + d, y2, p);
                }
            } else c.drawLine(x1, y1, x2, y2, p);
        }
    }

    final class ImageCmd implements Cmd {
        final RDoc.Image img;
        final float x, y, w, h;

        ImageCmd(RDoc.Image img, float x, float y, float w, float h) {
            this.img = img;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }

        @Override
        public void draw(Canvas c) {
            drawImage(c, img, x, y, w, h);
        }
    }

    /** Desenha uma imagem (decodificada sob demanda, com recorte). */
    void drawImage(Canvas c, RDoc.Image img, float x, float y, float w, float h) {
        if (img.data == null) return;
        Bitmap b = bitmaps.get(img.data);
        if (b == null) {
            b = decode(img.data, Math.max(img.w, img.h) * 2.6f);
            if (b == null) return;
            bitmaps.put(img.data, b);
        }
        Rect src = null;
        if (img.cropL + img.cropT + img.cropR + img.cropB > 0.001f) {
            int bw = b.getWidth(), bh = b.getHeight();
            src = new Rect(Math.round(bw * img.cropL), Math.round(bh * img.cropT), Math.round(bw * (1 - img.cropR)),
                    Math.round(bh * (1 - img.cropB)));
            if (src.width() <= 0 || src.height() <= 0) src = null;
        }
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        if (img.gain != 1f || img.black != 0f) {
            // marca d'água desbotada: contraste e brilho como no Word
            float g = img.gain, off = (0.5f - 0.5f * g + img.black) * 255f;
            paint.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[]{
                    g, 0, 0, 0, off,
                    0, g, 0, 0, off,
                    0, 0, g, 0, off,
                    0, 0, 0, 1, 0}));
        }
        if (img.alpha < 1f) paint.setAlpha(Math.round(255 * img.alpha));
        c.drawBitmap(b, src, new RectF(x, y, x + w, y + h), paint);
    }

    static Bitmap decode(byte[] data, float targetSide) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth <= 0) return null;
            int max = Math.max(o.outWidth, o.outHeight);
            int target = (int) Math.max(256, Math.min(2400, targetSide));
            int sample = 1;
            while (max / (sample * 2) >= target) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o2);
        } catch (Throwable t) {
            return null;
        }
    }
}
