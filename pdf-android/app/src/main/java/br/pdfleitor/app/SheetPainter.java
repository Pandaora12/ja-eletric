package br.pdfleitor.app;

import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

import java.util.HashMap;
import java.util.Map;

import br.pdfleitor.core.rich.Sheets;

/**
 * Desenha uma faixa de células de uma planilha em coordenadas de pontos,
 * imitando o Excel (preenchimentos cobrem a grade, texto transborda para
 * células vazias, "####" para números que não cabem, quebra de texto).
 */
final class SheetPainter {

    final Sheets.Sheet s;
    final float[] colX, rowY;
    final int cols, rows;
    private final Paint fill = new Paint(), grid = new Paint(), line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
    private final Map<Long, StaticLayout> wrapCache = new HashMap<Long, StaticLayout>();
    private final Map<Long, int[]> mergeIndex = new HashMap<Long, int[]>();
    private final java.util.Set<Long> covered = new java.util.HashSet<Long>();

    SheetPainter(Sheets.Sheet s, int extraRows, int extraCols) {
        this.s = s;
        rows = Math.max(1, s.maxRow + 1 + extraRows);
        cols = Math.max(1, s.maxCol + 1 + extraCols);
        colX = new float[cols + 1];
        rowY = new float[rows + 1];
        for (int c = 0; c < cols; c++) colX[c + 1] = colX[c] + s.colWidth(c);
        for (int[] m : s.merges) {
            mergeIndex.put(Sheets.Sheet.key(m[0], m[1]), m);
        }
        autoFitRows();
        for (int r = 0; r < rows; r++) rowY[r + 1] = rowY[r] + s.rowHeight(r);
        grid.setColor(0xFFD9D9D9);
        grid.setStrokeWidth(0.5f);
        for (int[] m : s.merges) {
            mergeIndex.put(Sheets.Sheet.key(m[0], m[1]), m);
            for (int r = m[0]; r <= m[2]; r++)
                for (int c = m[1]; c <= m[3]; c++)
                    if (r != m[0] || c != m[1]) covered.add(Sheets.Sheet.key(r, c));
        }
    }

    /** Como o Excel: linhas sem altura gravada crescem para caber texto quebrado ou fontes maiores. */
    private void autoFitRows() {
        Map<Integer, Float> need = new HashMap<Integer, Float>();
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
        for (Map.Entry<Long, Sheets.Cell> e : s.cells.entrySet()) {
            int r = (int) (e.getKey() >> 20), col = (int) (e.getKey() & 0xFFFFF);
            if (s.fixedRows.contains(r) || r >= rows) continue;
            Sheets.Cell cell = e.getValue();
            if (cell.text.isEmpty()) continue;
            int[] m = mergeIndex.get(e.getKey());
            if (m != null && m[2] > m[0]) continue; // mesclagens verticais não ajustam
            Sheets.Style st = cell.style;
            tp.setTypeface(FontBook.get(st.font, st.bold, st.italic));
            tp.setTextSize(st.size * 4);
            Paint.FontMetrics fm = tp.getFontMetrics();
            float h = (fm.descent - fm.ascent) / 4f * 1.1f + 2f;
            if (st.wrap && col < cols) {
                float w = (m != null ? colX[Math.min(cols, m[3] + 1)] - colX[col] : s.colWidth(col)) - 4f;
                StaticLayout l = DocxRenderer.build(cell.text, tp, Math.max(4, Math.round(w * 4)), Layout.Alignment.ALIGN_NORMAL, false);
                h = l.getHeight() / 4f + 3f;
            }
            Float cur = need.get(r);
            if (cur == null || h > cur) need.put(r, h);
        }
        for (Map.Entry<Integer, Float> e : need.entrySet()) {
            if (e.getValue() > s.defRowH + 0.5f) s.rowH.put(e.getKey(), e.getValue());
        }
    }

    float width() {
        return colX[cols];
    }

    float height() {
        return rowY[rows];
    }

    /** Última coluna/linha com conteúdo (para impressão). */
    float usedWidth() {
        return colX[Math.min(cols, s.maxCol + 1)];
    }

    float usedHeight() {
        return rowY[Math.min(rows, s.maxRow + 1)];
    }

    static int index(float[] edges, float v) {
        int lo = 0, hi = edges.length - 2;
        if (hi < 0) return 0;
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (edges[mid] <= v) lo = mid;
            else hi = mid - 1;
        }
        return lo;
    }

    /** Desenha linhas [r0, r1] e colunas [c0, c1] (inclusive). */
    void draw(Canvas c, int r0, int r1, int c0, int c1, boolean gridlines) {
        r1 = Math.min(r1, rows - 1);
        c1 = Math.min(c1, cols - 1);
        // 1) grade
        if (gridlines) {
            for (int col = c0; col <= c1 + 1; col++) c.drawLine(colX[col], rowY[r0], colX[col], rowY[r1 + 1], grid);
            for (int r = r0; r <= r1 + 1; r++) c.drawLine(colX[c0], rowY[r], colX[c1 + 1], rowY[r], grid);
        }
        // 2) preenchimentos (cobrem a grade, como no Excel) e mesclagens
        for (int r = r0; r <= r1; r++) {
            Sheets.Style rs = s.rowStyle.get(r);
            for (int col = c0; col <= c1; col++) {
                long k = Sheets.Sheet.key(r, col);
                if (covered.contains(k)) continue;
                Sheets.Cell cell = s.cells.get(k);
                int color = cell != null ? cell.style.fill : rs != null ? rs.fill : 0;
                int[] m = mergeIndex.get(k);
                float x0 = colX[col], y0 = rowY[r];
                float x1 = m != null ? colX[Math.min(cols, m[3] + 1)] : colX[col + 1];
                float y1 = m != null ? rowY[Math.min(rows, m[2] + 1)] : rowY[r + 1];
                if (color != 0) {
                    fill.setColor(color);
                    c.drawRect(x0, y0, x1, y1, fill);
                } else if (m != null && gridlines) {
                    fill.setColor(0xFFFFFFFF);
                    c.drawRect(x0 + 0.3f, y0 + 0.3f, x1 - 0.3f, y1 - 0.3f, fill);
                }
            }
        }
        // mesclagens cuja célula de origem está fora da área (ex.: título que atravessa páginas)
        for (int[] m : s.merges) {
            boolean originIn = m[0] >= r0 && m[0] <= r1 && m[1] >= c0 && m[1] <= c1;
            if (originIn || m[2] < r0 || m[0] > r1 || m[3] < c0 || m[1] > c1) continue;
            Sheets.Cell cell = s.cell(m[0], m[1]);
            if (cell == null || cell.style.fill == 0) continue;
            fill.setColor(cell.style.fill);
            c.drawRect(colX[m[1]], rowY[m[0]], colX[Math.min(cols, m[3] + 1)], rowY[Math.min(rows, m[2] + 1)], fill);
        }
        // 3) texto (inclui células à esquerda cujo texto transborda para a área)
        int cs = Math.max(0, c0 - 12);
        for (int r = r0; r <= r1; r++) {
            for (int col = cs; col <= c1; col++) {
                long k = Sheets.Sheet.key(r, col);
                if (covered.contains(k)) continue;
                Sheets.Cell cell = s.cells.get(k);
                if (cell == null || cell.text.isEmpty()) continue;
                drawText(c, cell, r, col, mergeIndex.get(k));
            }
        }
        // mesclagens que começam acima da área visível
        for (int[] m : s.merges) {
            if (m[0] < r0 && m[2] >= r0 && m[1] <= c1 && m[3] >= c0) {
                Sheets.Cell cell = s.cell(m[0], m[1]);
                if (cell != null && !cell.text.isEmpty()) drawText(c, cell, m[0], m[1], m);
            }
        }
        // 4) bordas
        for (int r = r0; r <= r1; r++) {
            for (int col = c0; col <= c1; col++) {
                Sheets.Cell cell = s.cells.get(Sheets.Sheet.key(r, col));
                if (cell == null) continue;
                Sheets.Style st = cell.style;
                float x0 = colX[col], x1 = colX[col + 1], y0 = rowY[r], y1 = rowY[r + 1];
                if (st.top != null) border(c, st.top, x0, y0, x1, y0);
                if (st.bottom != null) border(c, st.bottom, x0, y1, x1, y1);
                if (st.left != null) border(c, st.left, x0, y0, x0, y1);
                if (st.right != null) border(c, st.right, x1, y0, x1, y1);
            }
        }
    }

    private void border(Canvas c, Sheets.Border b, float x0, float y0, float x1, float y1) {
        line.setColor(b.color);
        line.setStrokeWidth(b.dbl ? 0.5f : b.w);
        line.setPathEffect(b.dashed ? new DashPathEffect(new float[]{2f, 1.5f}, 0) : null);
        if (b.dbl) {
            boolean h = y0 == y1;
            float d = 0.9f;
            if (h) {
                c.drawLine(x0, y0 - d, x1, y1 - d, line);
                c.drawLine(x0, y0 + d, x1, y1 + d, line);
            } else {
                c.drawLine(x0 - d, y0, x1 - d, y1, line);
                c.drawLine(x0 + d, y0, x1 + d, y1, line);
            }
        } else c.drawLine(x0, y0, x1, y1, line);
    }

    private void drawText(Canvas c, Sheets.Cell cell, int r, int col, int[] m) {
        Sheets.Style st = cell.style;
        text.setTypeface(FontBook.get(st.font, st.bold, st.italic));
        text.setTextSize(Math.max(1, st.size));
        text.setColor(st.color);
        text.setUnderlineText(st.underline);
        text.setStrikeThruText(st.strike);
        float x0 = colX[col], y0 = rowY[r];
        float x1 = m != null ? colX[Math.min(cols, m[3] + 1)] : colX[col + 1];
        float y1 = m != null ? rowY[Math.min(rows, m[2] + 1)] : rowY[r + 1];
        if (y1 - y0 < 0.5f || x1 - x0 < 0.5f) return;
        float pad = 2f;
        int align = st.hAlign;
        if (align == 0) align = cell.number ? 3 : (cell.text.equals("VERDADEIRO") || cell.text.equals("FALSO")) ? 2 : 1;
        if (align == 6) align = 2;
        float indent = st.indent * 9f;
        if (st.wrap || align == 5) {
            long key = Sheets.Sheet.key(r, col);
            StaticLayout l = wrapCache.get(key);
            int w = Math.max(1, Math.round((x1 - x0 - 2 * pad - indent) * 4));
            if (l == null || l.getWidth() != w) {
                TextPaint tp = new TextPaint(text);
                tp.setTextSize(st.size * 4);
                Layout.Alignment al = align == 2 ? Layout.Alignment.ALIGN_CENTER : align == 3 ? Layout.Alignment.ALIGN_OPPOSITE
                        : Layout.Alignment.ALIGN_NORMAL;
                l = DocxRenderer.build(cell.text, tp, w, al, align == 5);
                wrapCache.put(key, l);
            }
            float h = l.getHeight() / 4f;
            float ty = st.vAlign == 0 ? y0 + 1 : st.vAlign == 1 ? y0 + (y1 - y0 - h) / 2 : y1 - h - 1;
            c.save();
            c.clipRect(x0, y0, x1, y1);
            c.translate(x0 + pad + (align == 1 ? indent : 0), Math.max(y0, ty));
            c.scale(0.25f, 0.25f);
            l.draw(c);
            c.restore();
            return;
        }
        String t = cell.text.replace('\n', ' ');
        float tw = text.measureText(t);
        float avail = x1 - x0 - 2 * pad;
        float cx0 = x0, cx1 = x1;
        if (tw > avail && m == null) {
            if (cell.number) {
                // número que não cabe: "####" como no Excel
                float hw = Math.max(1, text.measureText("#"));
                int n = Math.max(1, (int) (avail / hw));
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < n; i++) sb.append('#');
                t = sb.toString();
                tw = text.measureText(t);
            } else {
                // transborda para células vizinhas vazias
                if (align == 1 || align == 2) {
                    int k = col + 1;
                    while (k < cols && cx1 - x0 - 2 * pad < tw && isEmpty(r, k)) cx1 = colX[++k];
                }
                if (align == 3 || align == 2) {
                    int k = col - 1;
                    while (k >= 0 && x1 - cx0 - 2 * pad < tw && isEmpty(r, k)) cx0 = colX[k--];
                }
            }
        }
        float tx;
        if (align == 3) tx = x1 - pad - tw;
        else if (align == 2) tx = (x0 + x1) / 2 - tw / 2;
        else tx = x0 + pad + indent;
        Paint.FontMetrics fm = text.getFontMetrics();
        float th = fm.descent - fm.ascent;
        float base;
        if (st.vAlign == 0) base = y0 + 1 - fm.ascent;
        else if (st.vAlign == 1) base = (y0 + y1) / 2 - (fm.ascent + fm.descent) / 2;
        else base = y1 - 1.2f - fm.descent;
        if (th > y1 - y0) base = y1 - fm.descent;
        c.save();
        c.clipRect(cx0, y0, cx1, y1);
        c.drawText(t, tx, base, text);
        c.restore();
    }

    private boolean isEmpty(int r, int c) {
        long k = Sheets.Sheet.key(r, c);
        if (covered.contains(k) || mergeIndex.containsKey(k)) return false;
        Sheets.Cell cell = s.cells.get(k);
        return cell == null || cell.text.isEmpty();
    }

    static Typeface headerFont() {
        return FontBook.get("Calibri", false, false);
    }
}
