package br.pdfleitor.app;

import android.content.Context;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

import br.pdfleitor.core.Format;
import br.pdfleitor.core.PdfFlatten;

/**
 * Cópia de exibição de um PDF com carimbos, assinaturas visíveis e campos
 * preenchidos desenhados nas páginas (o leitor do Android não desenha
 * anotações). É um arquivo temporário; o original não muda.
 */
final class Flat {

    /** Até este tamanho a cópia é preparada antes de abrir (não se nota a espera). */
    static final long SYNC_LIMIT = 20L << 20;
    /** Acima disto o arquivo não cabe com folga na memória: abre como está. */
    static final long MAX = 80L << 20;

    private Flat() {
    }

    /** Devolve a cópia de exibição, ou null se o PDF não tem nada a incorporar (ou é maior que o limite). */
    static File of(Context c, Uri uri, long limit) {
        try {
            long size = Files.size(c, uri);
            if (size > limit) return null;
            InputStream in = c.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            byte[] data;
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream(size > 0 ? (int) size : 1 << 16);
                byte[] buf = new byte[1 << 16];
                int n;
                boolean checked = false;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (!checked && bos.size() >= 1024) {
                        checked = true;
                        if (!Format.matches(Format.PDF, bos.toByteArray())) return null;
                    }
                    if (bos.size() > limit) return null;
                }
                data = bos.toByteArray();
            } finally {
                in.close();
            }
            return of(c, data);
        } catch (Throwable t) {
            return null;
        }
    }

    static File of(Context c, byte[] pdf) {
        try {
            byte[] out = PdfFlatten.apply(pdf);
            if (out == null) return null;
            File f = Unlock.tempFile(c);
            FileOutputStream fos = new FileOutputStream(f);
            try {
                fos.write(out);
            } finally {
                fos.close();
            }
            return f;
        } catch (Throwable t) {
            return null;
        }
    }
}
