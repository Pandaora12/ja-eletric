package br.pdfleitor.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Picture;

import java.util.ArrayList;
import java.util.List;

import br.pdfleitor.core.Doc;
import br.pdfleitor.core.Engine;
import br.pdfleitor.core.Format;
import br.pdfleitor.core.rich.DocxParser;
import br.pdfleitor.core.rich.RDoc;

/**
 * Páginas de um documento gravadas como Picture: o leitor as desenha direto
 * na tela, sem gerar um PDF antes (abertura muito mais rápida).
 */
final class Pages {

    final List<Picture> pics = new ArrayList<Picture>();
    final List<float[]> sizes = new ArrayList<float[]>();

    private static final ThreadLocal<Boolean> REC = new ThreadLocal<Boolean>();

    /** Durante a gravação, as imagens não podem ser recicladas (a Picture guarda a referência). */
    static boolean recording() {
        return Boolean.TRUE.equals(REC.get());
    }

    int count() {
        return pics.size();
    }

    private final class Target implements PdfDocWriter.PageTarget, DocxRenderer.Sink {
        private Picture cur;

        @Override
        public Canvas begin(float w, float h) {
            cur = new Picture();
            sizes.add(new float[]{w, h});
            return cur.beginRecording(Math.max(1, Math.round(w)), Math.max(1, Math.round(h)));
        }

        @Override
        public void end() {
            cur.endRecording();
            pics.add(cur);
            cur = null;
        }
    }

    /** Pagina o documento (Word, PowerPoint, ODT, EPUB, RTF, HTML, MD, TXT) gravando as páginas. */
    static Pages build(Context c, byte[] data, Format f, String name, final DocRender.Progress p) throws Exception {
        FontBook.init(c);
        if (Format.isLegacyOffice(data)) {
            throw new UnsupportedOperationException("Arquivos do Office 97-2003 (.doc, .xls, .ppt) usam um formato antigo que "
                    + "não é suportado. Abra no Office/WPS e salve como .docx, .xlsx ou .pptx.");
        }
        f = Format.sniff(data, f);
        Pages pages = new Pages();
        Target t = pages.new Target();
        REC.set(Boolean.TRUE);
        try {
            if (f == Format.DOCX) {
                if (p != null) p.onProgress("Lendo o documento…");
                RDoc doc = new DocxParser().parse(data);
                new DocxRenderer(doc).render(t, p == null ? null : new DocxRenderer.Progress() {
                    @Override
                    public void onProgress(String msg) {
                        p.onProgress(msg);
                    }
                });
            } else {
                if (p != null) p.onProgress("Lendo o documento…");
                Doc doc = Engine.read(data, f, name);
                PdfDocWriter w = new PdfDocWriter();
                w.setPaper(Prefs.pageSize(c), Prefs.margins(c), doc.landscape);
                w.render(doc, t, p == null ? null : new PdfDocWriter.Progress() {
                    @Override
                    public void onProgress(String msg) {
                        p.onProgress(msg);
                    }
                });
            }
        } finally {
            REC.remove();
        }
        if (pages.count() == 0) throw new IllegalStateException("O documento não tem páginas para exibir.");
        return pages;
    }
}
