package br.pdfleitor.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.UnderlineSpan;

import java.util.ArrayList;
import java.util.List;

import br.pdfleitor.core.Doc;
import br.pdfleitor.core.DocxWriter;

/**
 * Desenha um slide (PowerPoint/ODP) em um Canvas, fiel ao original: fontes
 * métricas-compatíveis, marcadores e recuos, espaçamentos, geometria e
 * rotação das formas, recortes de imagem e estilos de tabela.
 */
final class SlidePainter {

    /** Supersampling do texto: tamanhos inteiros em 1/S pt evitam arredondamento. */
    private static final float S = 8f;

    private SlidePainter() {
    }

    /** scale converte EMU para unidades do canvas (pontos: 1/12700). */
    static void draw(Canvas c, Doc.Slide s, float scale) {
        float W = s.cx * scale, H = s.cy * scale;
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        int bg = s.background != 0 ? s.background : 0xFFFFFFFF;
        fill.setColor(bg);
        c.drawRect(0, 0, W, H, fill);
        if (s.bgImage != null) {
            Bitmap bmp = PdfDocWriter.decode(s.bgImage.data, 2400);
            if (bmp != null) {
                c.drawBitmap(bmp, null, new RectF(0, 0, W, H), new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG));
                if (!Pages.recording()) bmp.recycle();
            }
        }
        boolean darkBg = PdfDocWriter.luminance(bg) < 110;
        float emuPt = scale * 12700f; // unidades do canvas por ponto
        for (Doc.Shape sh : s.shapes) {
            RectF r = new RectF(sh.x * scale, sh.y * scale, (sh.x + sh.w) * scale, (sh.y + sh.h) * scale);
            int save = c.save();
            try {
                if (sh.rot != 0 || sh.flipH || sh.flipV) {
                    c.rotate(sh.rot, r.centerX(), r.centerY());
                    if (sh.flipH || sh.flipV)
                        c.scale(sh.flipH ? -1 : 1, sh.flipV ? -1 : 1, r.centerX(), r.centerY());
                }
                if (sh.kind == Doc.Shape.PICTURE && sh.image != null) {
                    drawPicture(c, sh, r);
                } else if (sh.kind == Doc.Shape.TABLE && sh.table != null) {
                    drawTable(c, sh, r, scale, emuPt);
                } else {
                    Path path = geometry(sh, r);
                    if (sh.fill != 0 && path != null) {
                        fill.setColor(sh.fill);
                        fill.setStyle(Paint.Style.FILL);
                        c.drawPath(path, fill);
                    }
                    if (sh.line != 0 && path != null) {
                        Paint ln = new Paint(Paint.ANTI_ALIAS_FLAG);
                        ln.setStyle(Paint.Style.STROKE);
                        ln.setStrokeWidth(Math.max(0.25f, sh.lineW) * emuPt);
                        ln.setColor(sh.line);
                        c.drawPath(path, ln);
                    }
                    if (sh.flipH || sh.flipV) {
                        // o texto não espelha junto com a forma
                        c.scale(sh.flipH ? -1 : 1, sh.flipV ? -1 : 1, r.centerX(), r.centerY());
                    }
                    boolean darkShape = sh.fill != 0 ? PdfDocWriter.luminance(sh.fill) < 110 : darkBg;
                    drawText(c, sh, r, scale, emuPt, darkShape ? 0xFFFFFFFF : 0xFF000000);
                }
            } catch (Exception ignored) {
                // um elemento com problema não impede o resto do slide
            } finally {
                c.restoreToCount(save);
            }
        }
    }

    // ------------------------------------------------------------------ geometria

    static Path geometry(Doc.Shape sh, RectF r) {
        Path p = new Path();
        String g = sh.geom == null ? "rect" : sh.geom;
        float w = r.width(), h = r.height(), m = Math.min(w, h);
        if (sh.ellipse || g.equals("ellipse") || g.equals("flowChartConnector")) {
            p.addOval(r, Path.Direction.CW);
        } else if (g.equals("roundRect") || g.equals("flowChartAlternateProcess")) {
            float rad = (sh.adj >= 0 ? sh.adj : 0.16667f) * m;
            p.addRoundRect(r, rad, rad, Path.Direction.CW);
        } else if (g.equals("line") || g.startsWith("straightConnector") || g.startsWith("bentConnector") || g.startsWith("curvedConnector")) {
            p.moveTo(r.left, r.top);
            p.lineTo(r.right, r.bottom);
        } else if (g.equals("triangle")) {
            float a = sh.adj >= 0 ? sh.adj : 0.5f;
            p.moveTo(r.left + w * a, r.top);
            p.lineTo(r.right, r.bottom);
            p.lineTo(r.left, r.bottom);
            p.close();
        } else if (g.equals("rtTriangle")) {
            p.moveTo(r.left, r.top);
            p.lineTo(r.right, r.bottom);
            p.lineTo(r.left, r.bottom);
            p.close();
        } else if (g.equals("diamond") || g.equals("flowChartDecision")) {
            p.moveTo(r.centerX(), r.top);
            p.lineTo(r.right, r.centerY());
            p.lineTo(r.centerX(), r.bottom);
            p.lineTo(r.left, r.centerY());
            p.close();
        } else if (g.equals("parallelogram") || g.equals("flowChartInputOutput")) {
            float o = (sh.adj >= 0 ? sh.adj : 0.25f) * m;
            p.moveTo(r.left + o, r.top);
            p.lineTo(r.right, r.top);
            p.lineTo(r.right - o, r.bottom);
            p.lineTo(r.left, r.bottom);
            p.close();
        } else if (g.equals("trapezoid")) {
            float o = (sh.adj >= 0 ? sh.adj : 0.25f) * m;
            p.moveTo(r.left + o, r.top);
            p.lineTo(r.right - o, r.top);
            p.lineTo(r.right, r.bottom);
            p.lineTo(r.left, r.bottom);
            p.close();
        } else if (g.equals("homePlate")) {
            float o = (sh.adj >= 0 ? sh.adj : 0.5f) * m;
            p.moveTo(r.left, r.top);
            p.lineTo(r.right - o, r.top);
            p.lineTo(r.right, r.centerY());
            p.lineTo(r.right - o, r.bottom);
            p.lineTo(r.left, r.bottom);
            p.close();
        } else if (g.equals("chevron")) {
            float o = (sh.adj >= 0 ? sh.adj : 0.5f) * m;
            p.moveTo(r.left, r.top);
            p.lineTo(r.right - o, r.top);
            p.lineTo(r.right, r.centerY());
            p.lineTo(r.right - o, r.bottom);
            p.lineTo(r.left, r.bottom);
            p.lineTo(r.left + o, r.centerY());
            p.close();
        } else if (g.equals("rightArrow")) {
            float head = Math.min(w, h * 0.5f / 0.5f * 0.5f);
            float t = h * 0.25f;
            p.moveTo(r.left, r.top + t);
            p.lineTo(r.right - head, r.top + t);
            p.lineTo(r.right - head, r.top);
            p.lineTo(r.right, r.centerY());
            p.lineTo(r.right - head, r.bottom);
            p.lineTo(r.right - head, r.bottom - t);
            p.lineTo(r.left, r.bottom - t);
            p.close();
        } else if (g.equals("leftArrow")) {
            float head = Math.min(w, h * 0.5f);
            float t = h * 0.25f;
            p.moveTo(r.right, r.top + t);
            p.lineTo(r.left + head, r.top + t);
            p.lineTo(r.left + head, r.top);
            p.lineTo(r.left, r.centerY());
            p.lineTo(r.left + head, r.bottom);
            p.lineTo(r.left + head, r.bottom - t);
            p.lineTo(r.right, r.bottom - t);
            p.close();
        } else if (g.equals("hexagon")) {
            float o = (sh.adj >= 0 ? sh.adj : 0.25f) * m;
            p.moveTo(r.left + o, r.top);
            p.lineTo(r.right - o, r.top);
            p.lineTo(r.right, r.centerY());
            p.lineTo(r.right - o, r.bottom);
            p.lineTo(r.left + o, r.bottom);
            p.lineTo(r.left, r.centerY());
            p.close();
        } else if (g.equals("pentagon")) {
            p.moveTo(r.centerX(), r.top);
            p.lineTo(r.right, r.top + h * 0.38f);
            p.lineTo(r.left + w * 0.81f, r.bottom);
            p.lineTo(r.left + w * 0.19f, r.bottom);
            p.lineTo(r.left, r.top + h * 0.38f);
            p.close();
        } else if (g.equals("round2SameRect") || g.equals("snip1Rect") || g.equals("round1Rect")) {
            float rad = (sh.adj >= 0 ? sh.adj : 0.16667f) * m;
            p.addRoundRect(r, new float[]{rad, rad, rad, rad, 0, 0, 0, 0}, Path.Direction.CW);
        } else {
            p.addRect(r, Path.Direction.CW);
        }
        return p;
    }

    // ------------------------------------------------------------------ imagens

    private static void drawPicture(Canvas c, Doc.Shape sh, RectF r) {
        Bitmap bmp = PdfDocWriter.decode(sh.image.data, 2400);
        if (bmp == null) return;
        try {
            int bw = bmp.getWidth(), bh = bmp.getHeight();
            Rect src = new Rect(Math.round(bw * sh.cropL), Math.round(bh * sh.cropT),
                    Math.round(bw * (1 - sh.cropR)), Math.round(bh * (1 - sh.cropB)));
            if (src.width() <= 0 || src.height() <= 0) src = null;
            String g = sh.geom == null ? "rect" : sh.geom;
            if (!g.equals("rect")) c.clipPath(geometry(sh, r));
            c.drawBitmap(bmp, src, r, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG));
            if (sh.line != 0) {
                Paint ln = new Paint(Paint.ANTI_ALIAS_FLAG);
                ln.setStyle(Paint.Style.STROKE);
                ln.setColor(sh.line);
                ln.setStrokeWidth(sh.lineW);
                c.drawPath(geometry(sh, r), ln);
            }
        } finally {
            if (!Pages.recording()) bmp.recycle();
        }
    }

    // ------------------------------------------------------------------ texto

    private static final class ParaBox {
        StaticLayout layout;
        float before, after; // em unidades S
        float bulletX;
        String bullet;
        TextPaint bulletPaint;
    }

    private static void drawText(Canvas c, Doc.Shape sh, RectF r, float scale, float emuPt, int defColor) {
        if (sh.paras.isEmpty()) return;
        float insL = sh.insL * scale, insR = sh.insR * scale, insT = sh.insT * scale, insB = sh.insB * scale;
        // retângulo de texto da geometria (cantos arredondados/elipse recuam o texto)
        String g = sh.geom == null ? "rect" : sh.geom;
        float gx = 0, gy = 0;
        if (sh.ellipse || g.equals("ellipse")) {
            gx = r.width() * 0.14645f;
            gy = r.height() * 0.14645f;
        } else if (g.equals("roundRect")) {
            gx = gy = (sh.adj >= 0 ? sh.adj : 0.16667f) * Math.min(r.width(), r.height()) * 0.29289f;
        }
        insL += gx;
        insR += gx;
        insT += gy;
        insB += gy;
        float boxW = r.width() - insL - insR;
        float k = S / emuPt; // canvas → unidades S
        int width = (int) Math.max(10, boxW * k);
        if (!sh.wrap) width = Math.max(width, 100000);
        float fs = sh.fontScale > 0 ? sh.fontScale : 1f;
        List<ParaBox> boxes = new ArrayList<ParaBox>();
        float total = 0;
        float maxLine = 0;
        for (int i = 0; i < sh.paras.size(); i++) {
            ParaBox b = layoutPara(sh, sh.paras.get(i), width, fs, defColor);
            if (i == 0) b.before = 0; // o PowerPoint ignora o espaço antes do 1º parágrafo
            boxes.add(b);
            total += b.before + b.layout.getHeight() + (i < sh.paras.size() - 1 ? b.after : 0);
            for (int l = 0; l < b.layout.getLineCount(); l++) maxLine = Math.max(maxLine, b.layout.getLineWidth(l));
        }
        float innerH = (r.height() - insT - insB) * k;
        float top = 0;
        if (sh.anchor == 1) top = (innerH - total) / 2;
        else if (sh.anchor == 2) top = innerH - total;
        float shiftX = 0;
        if (!sh.wrap) {
            // sem quebra: o texto se posiciona pela caixa conforme o alinhamento
            int al = sh.paras.get(0).align;
            float bw = boxW * k;
            shiftX = al == Doc.ALIGN_CENTER ? (bw - width) / 2f : al == Doc.ALIGN_RIGHT ? bw - width : 0;
        }
        c.save();
        c.translate(r.left + insL, r.top + insT);
        c.scale(1 / k, 1 / k);
        c.translate(shiftX, top);
        float y = 0;
        for (int i = 0; i < boxes.size(); i++) {
            ParaBox b = boxes.get(i);
            y += b.before;
            c.save();
            c.translate(0, y);
            b.layout.draw(c);
            if (b.bullet != null && b.layout.getLineCount() > 0) {
                float base = b.layout.getLineBaseline(0);
                c.drawText(b.bullet, b.bulletX, base, b.bulletPaint);
            }
            c.restore();
            y += b.layout.getHeight() + b.after;
        }
        c.restore();
    }

    private static ParaBox layoutPara(Doc.Shape sh, Doc.Para p, int width, float fs, int defColor) {
        ParaBox box = new ParaBox();
        SpannableStringBuilder sb = new SpannableStringBuilder();
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
        float defSize = sh.isTitle ? 32 : 18;
        Doc.Run first = null;
        for (Doc.Run r : p.runs) {
            if (first == null || (first.text.length() == 0 && r.text.length() > 0)) first = r;
        }
        float firstSize = (first != null && first.size > 0 ? first.size : defSize) * fs;
        String firstFont = first != null && first.font != null ? first.font : "Calibri";
        tp.setTypeface(FontBook.get(firstFont, first != null && first.bold, first != null && first.italic));
        tp.setTextSize(firstSize * S);
        tp.setColor(first != null && first.color != 0 ? first.color : defColor);
        float maxFactor = FontBook.lineFactor(firstFont);
        for (Doc.Run r : p.runs) {
            if (r.text == null || r.text.length() == 0) continue;
            int st = sb.length();
            sb.append(r.text.replace('\t', ' ').replace('\u000B', '\n'));
            int en = sb.length();
            float size = (r.size > 0 ? r.size : defSize) * fs;
            String font = r.font != null ? r.font : firstFont;
            maxFactor = Math.max(maxFactor, FontBook.lineFactor(font));
            int f = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
            sb.setSpan(new DocxRenderer.FontSpan(FontBook.get(font, r.bold, r.italic), 0, 0), st, en, f);
            sb.setSpan(new AbsoluteSizeSpan(Math.max(1, Math.round(size * S))), st, en, f);
            sb.setSpan(new ForegroundColorSpan(r.color != 0 ? r.color : defColor), st, en, f);
            if (r.underline) sb.setSpan(new UnderlineSpan(), st, en, f);
        }
        if (sb.length() == 0) sb.append(" ");
        // recuos: marL = margem do texto; indent = deslocamento da 1ª linha (negativo = deslocado)
        float marL = p.marL * S, ind = p.indent * S;
        if (p.marL == 0 && p.indent == 0 && p.list != Doc.LIST_NONE) {
            marL = (p.listLevel * 24 + 18) * S;
            ind = -18 * S;
        }
        float firstX = marL + ind;
        String bullet = null;
        if (p.list != Doc.LIST_NONE && p.bullet != null) {
            bullet = p.list == Doc.LIST_BULLET ? mapBullet(p.bullet, p.bulletFont) : p.bullet;
            TextPaint bp = new TextPaint(tp);
            boolean symbolFont = p.bulletFont != null && !p.bulletFont.toLowerCase().startsWith("wingdings")
                    && !p.bulletFont.toLowerCase().startsWith("symbol");
            bp.setTypeface(FontBook.get(symbolFont ? p.bulletFont : "Arial", false, false));
            bp.setColor(p.bulletColor != 0 ? p.bulletColor : tp.getColor());
            box.bulletPaint = bp;
            box.bulletX = Math.max(0, firstX);
            box.bullet = bullet;
            float bw = bp.measureText(bullet + " ");
            firstX = Math.max(marL, firstX + bw);
        }
        int fx = (int) Math.max(0, firstX), rx = (int) Math.max(0, marL);
        sb.setSpan(new LeadingMarginSpan.Standard(fx, rx), 0, sb.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
        Layout.Alignment al = p.align == Doc.ALIGN_CENTER ? Layout.Alignment.ALIGN_CENTER
                : p.align == Doc.ALIGN_RIGHT ? Layout.Alignment.ALIGN_OPPOSITE : Layout.Alignment.ALIGN_NORMAL;
        float mult = p.lineSpacing > 0 ? p.lineSpacing : 1f;
        if (sh.lnSpcReduction > 0) mult = Math.max(0.5f, mult - sh.lnSpcReduction);
        mult *= maxFactor;
        box.layout = buildLayout(sb, tp, width, al, p.align == Doc.ALIGN_JUSTIFY, mult);
        box.before = p.spaceBefore * S * fs;
        box.after = p.spaceAfter * S * fs;
        return box;
    }

    private static StaticLayout buildLayout(CharSequence text, TextPaint paint, int width, Layout.Alignment al, boolean justify, float mult) {
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            StaticLayout.Builder b = StaticLayout.Builder.obtain(text, 0, text.length(), paint, Math.max(1, width))
                    .setAlignment(al).setIncludePad(false).setLineSpacing(0, mult)
                    .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
            if (justify && android.os.Build.VERSION.SDK_INT >= 26) {
                try {
                    b.getClass().getMethod("setJustificationMode", int.class).invoke(b, 1);
                } catch (Exception ignored) {
                }
            }
            return b.build();
        }
        return new StaticLayout(text, 0, text.length(), paint, Math.max(1, width), al, mult, 0, false, null, 0);
    }

    /** Converte marcadores de fontes de símbolos (Wingdings/Symbol) para Unicode. */
    static String mapBullet(String ch, String font) {
        if (ch == null || ch.length() == 0) return "•";
        String f = font == null ? "" : font.toLowerCase();
        if (f.startsWith("wingdings")) {
            switch (ch.charAt(0)) {
                case '§':
                case 'n':
                    return "■";
                case 'q':
                    return "❑";
                case 'v':
                    return "❖";
                case 'Ø':
                    return "➢";
                case 'ü':
                    return "✓";
                case 'l':
                    return "●";
                case 'à':
                case 'è':
                    return "➔";
                case 'w':
                    return "⬥";
                default:
                    return "•";
            }
        }
        if (f.startsWith("symbol")) {
            char c0 = ch.charAt(0);
            if (c0 == '·' || c0 == '') return "•";
            return "•";
        }
        if (ch.charAt(0) >= '' && ch.charAt(0) <= '') return "•";
        return ch;
    }

    // ------------------------------------------------------------------ tabelas

    private static void drawTable(Canvas c, Doc.Shape sh, RectF r, float scale, float emuPt) {
        Doc.Table t = sh.table;
        int cols = Math.max(1, t.columnCount());
        if (sh.colW != null) cols = Math.max(cols, sh.colW.length);
        int rows = t.rows.size();
        if (rows == 0) return;
        float[] widths = new float[cols];
        if (sh.colW != null && sh.colW.length >= cols) {
            for (int i = 0; i < cols; i++) widths[i] = sh.colW[i] * scale;
        } else {
            int[] w = DocxWriter.columnWidths(t, cols, (int) Math.max(10, r.width()));
            for (int i = 0; i < cols; i++) widths[i] = w[i];
        }
        float padX = 91440 * scale, padY = 45720 * scale;
        float k = S / emuPt;
        StaticLayout[][] ls = new StaticLayout[rows][cols];
        float[] heights = new float[rows];
        for (int i = 0; i < rows; i++) {
            List<String> row = t.rows.get(i);
            for (int j = 0; j < cols; j++) {
                String v = j < row.size() && row.get(j) != null ? row.get(j) : "";
                boolean bold = sh.cellBold != null && i < sh.cellBold.length && j < sh.cellBold[i].length && sh.cellBold[i][j];
                float size = sh.cellSize != null && i < sh.cellSize.length && j < sh.cellSize[i].length ? sh.cellSize[i][j] : 18;
                int color = sh.cellColor != null && i < sh.cellColor.length && j < sh.cellColor[i].length ? sh.cellColor[i][j]
                        : (t.header && i == 0 ? 0xFFFFFFFF : 0xFF000000);
                TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
                p.setTypeface(FontBook.get("Calibri", bold, false));
                p.setTextSize(size * S);
                p.setColor(color);
                int w = (int) Math.max(4, (widths[j] - 2 * padX) * k);
                ls[i][j] = buildLayout(v.length() == 0 ? " " : v, p, w, Layout.Alignment.ALIGN_NORMAL, false, FontBook.lineFactor("Calibri"));
                heights[i] = Math.max(heights[i], ls[i][j].getHeight() / k + 2 * padY);
            }
            if (sh.rowH != null && i < sh.rowH.length) heights[i] = Math.max(heights[i], sh.rowH[i] * scale);
        }
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setStyle(Paint.Style.STROKE);
        line.setColor(0xFFFFFFFF);
        line.setStrokeWidth(1f * emuPt);
        float y = r.top;
        for (int i = 0; i < rows; i++) {
            float x = r.left;
            for (int j = 0; j < cols; j++) {
                int f = sh.cellFill != null && i < sh.cellFill.length && j < sh.cellFill[i].length ? sh.cellFill[i][j]
                        : (t.header && i == 0 ? 0xFF4472C4 : (i % 2 == 1 ? 0xFFCFD5EA : 0xFFE9EBF5));
                if (f != 0) {
                    fill.setColor(f);
                    c.drawRect(x, y, x + widths[j], y + heights[i], fill);
                }
                c.save();
                c.clipRect(x, y, x + widths[j], y + heights[i]);
                c.translate(x + padX, y + padY);
                c.scale(1 / k, 1 / k);
                ls[i][j].draw(c);
                c.restore();
                x += widths[j];
            }
            y += heights[i];
        }
        // linhas internas brancas (estilo padrão do PowerPoint)
        float x = r.left;
        float totalH = y - r.top;
        for (int j = 0; j < cols - 1; j++) {
            x += widths[j];
            c.drawLine(x, r.top, x, r.top + totalH, line);
        }
        y = r.top;
        for (int i = 0; i < rows - 1; i++) {
            y += heights[i];
            c.drawLine(r.left, y, r.left + sum(widths), y, line);
        }
    }

    private static float sum(float[] a) {
        float s = 0;
        for (float v : a) s += v;
        return s;
    }
}
