package br.pdfleitor.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.pdf.PdfDocument;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

import br.pdfleitor.core.Engine;
import br.pdfleitor.core.Format;
import br.pdfleitor.core.rich.Sheets;

/** Planilha → PDF como o Excel imprime (margens, ajuste à largura, ordem "abaixo e depois acima"). */
final class SheetRender {

    private SheetRender() {
    }

    static Sheets.Book read(byte[] data, Format f, String name) throws Exception {
        if (f == Format.XLSX) return Sheets.readXlsx(data);
        if (f == Format.CSV) return Sheets.readCsv(data);
        return Sheets.fromDoc(Engine.read(data, f, name));
    }

    interface PageSink {
        Canvas begin(float w, float h);

        void end();
    }

    static void write(Context ctx, byte[] data, Format f, String name, OutputStream os, DocRender.Progress p) throws Exception {
        FontBook.init(ctx);
        if (p != null) p.onProgress("Lendo a planilha…");
        Sheets.Book book = read(data, f, name);
        final PdfDocument pdf = new PdfDocument();
        final PdfDocument.Page[] cur = new PdfDocument.Page[1];
        final int[] n = {0};
        try {
            render(book, "letter".equals(Prefs.pageSize(ctx)), new PageSink() {
                @Override
                public Canvas begin(float w, float h) {
                    n[0]++;
                    cur[0] = pdf.startPage(new PdfDocument.PageInfo.Builder(Math.round(w), Math.round(h), n[0]).create());
                    return cur[0].getCanvas();
                }

                @Override
                public void end() {
                    pdf.finishPage(cur[0]);
                }
            }, p);
            pdf.writeTo(os);
        } finally {
            pdf.close();
        }
    }

    static void render(Sheets.Book book, boolean letter, PageSink sink, DocRender.Progress p) throws IOException {
        float pw = letter ? 612 : 595.3f, ph = letter ? 792 : 841.9f;
        boolean any = false;
        for (Sheets.Sheet s : book.sheets) {
            if (s.maxRow < 0 || s.maxCol < 0) continue;
            any = true;
            if (p != null) p.onProgress("Paginando “" + s.name + "”…");
            SheetPainter sp = new SheetPainter(s, 0, 0);
            float usedW = sp.usedWidth();
            // regras de impressão do Excel: orientação, margens e escala gravadas no arquivo
            float mL = s.mLeft >= 0 ? s.mLeft : 50.4f, mR = s.mRight >= 0 ? s.mRight : 50.4f;
            float mT = s.mTop >= 0 ? s.mTop : 54, mB = s.mBottom >= 0 ? s.mBottom : 54;
            boolean land = s.landscape;
            float w = land ? ph : pw, h = land ? pw : ph;
            float cw = w - mL - mR, ch = h - mT - mB;
            float scale = s.printScale;
            if (s.fitToWidth) scale = Math.min(1f, cw / Math.max(1, usedW));
            // faixas de colunas que cabem na largura
            List<int[]> colBands = new ArrayList<int[]>();
            int c = 0;
            while (c <= s.maxCol) {
                int start = c;
                float acc = 0;
                while (c <= s.maxCol && (acc + sp.colX[c + 1] - sp.colX[c]) * scale <= cw + 0.5f) {
                    acc += sp.colX[c + 1] - sp.colX[c];
                    c++;
                }
                if (c == start) c++; // coluna maior que a página
                colBands.add(new int[]{start, c - 1});
            }
            List<int[]> rowBands = new ArrayList<int[]>();
            int r = 0;
            while (r <= s.maxRow) {
                int start = r;
                float acc = 0;
                while (r <= s.maxRow && (acc + sp.rowY[r + 1] - sp.rowY[r]) * scale <= ch + 0.5f) {
                    acc += sp.rowY[r + 1] - sp.rowY[r];
                    r++;
                }
                if (r == start) r++;
                rowBands.add(new int[]{start, r - 1});
            }
            // ordem do Excel: abaixo, depois acima
            for (int[] cb : colBands) {
                for (int[] rb : rowBands) {
                    Canvas cv = sink.begin(w, h);
                    cv.drawColor(0xFFFFFFFF);
                    cv.save();
                    cv.translate(mL, mT);
                    cv.scale(scale, scale);
                    cv.translate(-sp.colX[cb[0]], -sp.rowY[rb[0]]);
                    cv.clipRect(sp.colX[cb[0]] - 2, sp.rowY[rb[0]] - 2, sp.colX[cb[1] + 1] + 2, sp.rowY[rb[1] + 1] + 2);
                    sp.draw(cv, rb[0], rb[1], cb[0], cb[1], s.printGridlines);
                    cv.restore();
                    sink.end();
                }
            }
        }
        if (!any) {
            Canvas cv = sink.begin(pw, ph);
            cv.drawColor(0xFFFFFFFF);
            sink.end();
        }
    }
}
