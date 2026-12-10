package br.pdfleitor.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

import br.pdfleitor.core.Doc;
import br.pdfleitor.core.Engine;
import br.pdfleitor.core.Format;
import br.pdfleitor.core.rich.DocxParser;
import br.pdfleitor.core.rich.RDoc;

/**
 * Transforma documentos (Word, PowerPoint, ODT, RTF, EPUB, HTML…) em páginas
 * PDF fiéis ao original. Usado pelo leitor (para exibir o documento como ele
 * é) e pelo conversor (X → PDF). O resultado fica em cache.
 */
public final class DocRender {

    /** Muda quando o motor de layout muda (invalida o cache). */
    static final int VERSION = 5;

    public interface Progress {
        void onProgress(String msg);
    }

    private DocRender() {
    }

    /** Formatos exibidos no leitor paginado. */
    public static boolean isPaged(Format f) {
        return f == Format.DOCX || f == Format.PPTX || f == Format.ODP || f == Format.ODT || f == Format.RTF
                || f == Format.EPUB || f == Format.HTML || f == Format.MD || f == Format.TXT;
    }

    /** Formatos exibidos no leitor de planilhas. */
    public static boolean isSheet(Format f) {
        return f == Format.XLSX || f == Format.ODS || f == Format.CSV;
    }

    public static File cacheDir(Context c) {
        File d = new File(c.getCacheDir(), "render");
        d.mkdirs();
        return d;
    }

    /** PDF já gerado antes para estes dados (ou null). */
    public static File cached(Context c, byte[] data, Format f) {
        String key = Files.sha1(VERSION + ":" + f + ":" + data.length + ":" + sha1(data));
        File out = new File(cacheDir(c), key + ".pdf");
        return out.exists() && out.length() > 0 ? out : null;
    }

    /** Renderiza (ou reaproveita do cache) e devolve o PDF. */
    public static File toPdf(Context c, byte[] data, Format f, String name, Progress p) throws Exception {
        String key = Files.sha1(VERSION + ":" + f + ":" + data.length + ":" + sha1(data));
        File out = new File(cacheDir(c), key + ".pdf");
        if (out.exists() && out.length() > 0) return out;
        File tmp = new File(cacheDir(c), key + ".tmp");
        OutputStream os = new BufferedOutputStream(new FileOutputStream(tmp));
        try {
            write(c, data, f, name, os, p);
        } catch (Exception e) {
            os.close();
            tmp.delete();
            throw e;
        }
        os.close();
        if (!tmp.renameTo(out)) {
            Files.copyFile(tmp, out);
            tmp.delete();
        }
        return out;
    }

    /** Escreve o PDF fiel no stream (sem cache). */
    public static void write(Context c, byte[] data, Format f, String name, OutputStream os, final Progress p) throws Exception {
        FontBook.init(c);
        if (Format.isLegacyOffice(data)) {
            throw br.pdfleitor.core.InvalidFormat.legacy();
        }
        f = Format.sniff(data, f);
        if (f == Format.DOCX) {
            if (p != null) p.onProgress("Lendo o documento…");
            RDoc doc = new DocxParser().parse(data);
            writeDocx(doc, os, p);
            return;
        }
        if (isSheet(f)) {
            SheetRender.write(c, data, f, name, os, p);
            return;
        }
        if (p != null) p.onProgress("Lendo o documento…");
        Doc doc = Engine.read(data, f, name);
        PdfDocWriter w = new PdfDocWriter();
        w.setPaper(Prefs.pageSize(c), Prefs.margins(c), doc.landscape);
        w.write(doc, os, p == null ? null : new PdfDocWriter.Progress() {
            @Override
            public void onProgress(String msg) {
                p.onProgress(msg);
            }
        });
    }

    static void writeDocx(RDoc doc, OutputStream os, final Progress p) throws IOException {
        final PdfDocument pdf = new PdfDocument();
        final PdfDocument.Page[] cur = new PdfDocument.Page[1];
        final int[] n = {0};
        try {
            new DocxRenderer(doc).render(new DocxRenderer.Sink() {
                @Override
                public Canvas begin(float w, float h) {
                    n[0]++;
                    PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(Math.round(w), Math.round(h), n[0]).create();
                    cur[0] = pdf.startPage(info);
                    return cur[0].getCanvas();
                }

                @Override
                public void end() {
                    pdf.finishPage(cur[0]);
                }
            }, p == null ? null : new DocxRenderer.Progress() {
                @Override
                public void onProgress(String msg) {
                    p.onProgress(msg);
                }
            });
            pdf.writeTo(os);
        } finally {
            pdf.close();
        }
    }

    static String sha1(byte[] d) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest(d)) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(java.util.Arrays.hashCode(d));
        }
    }

    /**
     * Confere se o arquivo é de um tipo que o leitor abre. Devolve null quando
     * é compatível, ou o motivo. Lê só o começo do arquivo.
     */
    public static br.pdfleitor.core.InvalidFormat incompatible(Context c, Uri uri, String name) {
        byte[] head;
        try {
            java.io.InputStream in = c.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            try {
                byte[] b = new byte[4096];
                int n = 0, r;
                while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
                head = java.util.Arrays.copyOf(b, n);
            } finally {
                in.close();
            }
        } catch (Exception e) {
            return null; // não deu para ler agora: o leitor explica o motivo ao abrir
        }
        Format f = detect(c, uri, name, head);
        if (f == null && Format.isLegacyOffice(head)) {
            // Word/Excel/PowerPoint atuais protegidos por senha usam o mesmo envelope dos antigos
            try {
                if (Unlock.isLocked(Files.read(c, uri))) return null;
            } catch (Throwable ignored) {
            }
            return br.pdfleitor.core.InvalidFormat.legacy();
        }
        if (f == null) return br.pdfleitor.core.InvalidFormat.unknown();
        if (f != Format.PDF && !isPaged(f) && !isSheet(f) && !f.isCad()) return br.pdfleitor.core.InvalidFormat.noReader(f);
        if (!Format.matches(f, head)) return br.pdfleitor.core.InvalidFormat.mismatch(f);
        return null;
    }

    /** Formato do arquivo a partir do nome, tipo MIME e conteúdo. */
    public static Format detect(Context c, Uri uri, String name, byte[] head) {
        String mime = null;
        try {
            mime = c.getContentResolver().getType(uri);
        } catch (Exception ignored) {
        }
        Format f = Format.fromName(name, mime);
        return Format.sniff(head, f);
    }
}
