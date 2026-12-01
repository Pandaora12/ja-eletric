package br.pdfleitor.core.scan;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * Escreve um PDF em que cada página é uma imagem JPEG (digitalizações).
 * O JPEG entra no arquivo como está (DCTDecode), então o PDF fica compacto.
 */
public final class ImagePdf {

    private static final Charset ISO = Charset.forName("ISO-8859-1");
    private final OutputStream out;
    private long pos;
    private final List<Long> offsets = new ArrayList<Long>();
    private final List<Integer> pageObjs = new ArrayList<Integer>();

    public ImagePdf(OutputStream out) throws IOException {
        this.out = out;
        write("%PDF-1.4\n%âãÏÓ\n");
        // objetos 1 (catálogo) e 2 (árvore de páginas) são escritos no fim
        offsets.add(0L);
        offsets.add(0L);
    }

    private void write(String s) throws IOException {
        byte[] b = s.getBytes(ISO);
        out.write(b);
        pos += b.length;
    }

    private int begin() throws IOException {
        offsets.add(pos);
        int num = offsets.size();
        write(num + " 0 obj\n");
        return num;
    }

    /**
     * Acrescenta uma página com a imagem ocupando a folha inteira. A folha tem
     * a proporção da imagem (largura de um A4 em pé, ou de um A4 deitado).
     */
    public void addPage(byte[] jpeg, int w, int h) throws IOException {
        boolean gray = components(jpeg) == 1;
        float pw = w <= h ? 595.28f : 841.89f;
        float ph = pw * h / Math.max(1, w);
        // perto de um A4: usa o A4 exato
        float a4 = w <= h ? 841.89f : 595.28f;
        if (Math.abs(ph - a4) / a4 < 0.035f) ph = a4;
        int img = begin();
        write("<< /Type /XObject /Subtype /Image /Width " + w + " /Height " + h + " /ColorSpace "
                + (gray ? "/DeviceGray" : "/DeviceRGB") + " /BitsPerComponent 8 /Filter /DCTDecode /Length " + jpeg.length + " >>\nstream\n");
        out.write(jpeg);
        pos += jpeg.length;
        write("\nendstream\nendobj\n");
        String content = "q " + fmt(pw) + " 0 0 " + fmt(ph) + " 0 0 cm /Im0 Do Q\n";
        int cont = begin();
        write("<< /Length " + content.length() + " >>\nstream\n" + content + "endstream\nendobj\n");
        int page = begin();
        write("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + fmt(pw) + " " + fmt(ph) + "] /Resources << /XObject << /Im0 "
                + img + " 0 R >> >> /Contents " + cont + " 0 R >>\nendobj\n");
        pageObjs.add(page);
    }

    private static String fmt(float v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    /** Número de componentes de cor do JPEG (1 = tons de cinza). */
    static int components(byte[] d) {
        int i = 2;
        while (i + 9 < d.length) {
            if ((d[i] & 255) != 0xFF) {
                i++;
                continue;
            }
            int m = d[i + 1] & 255;
            if (m == 0xD8 || (m >= 0xD0 && m <= 0xD7) || m == 0x01 || m == 0xFF) {
                i += m == 0xFF ? 1 : 2;
                continue;
            }
            int len = ((d[i + 2] & 255) << 8) | (d[i + 3] & 255);
            if (m >= 0xC0 && m <= 0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) return d[i + 9] & 255;
            i += 2 + len;
        }
        return 3;
    }

    public void finish(String title) throws IOException {
        StringBuilder kids = new StringBuilder();
        for (int p : pageObjs) kids.append(p).append(" 0 R ");
        offsets.set(0, pos);
        write("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        offsets.set(1, pos);
        write("2 0 obj\n<< /Type /Pages /Kids [" + kids + "] /Count " + pageObjs.size() + " >>\nendobj\n");
        int info = begin();
        write("<< /Producer (PDF Leitor) /Title " + pdfString(title == null ? "" : title) + " >>\nendobj\n");
        long xref = pos;
        StringBuilder sb = new StringBuilder("xref\n0 " + (offsets.size() + 1) + "\n0000000000 65535 f \n");
        for (long o : offsets) sb.append(String.format(java.util.Locale.ROOT, "%010d 00000 n \n", o));
        sb.append("trailer\n<< /Size ").append(offsets.size() + 1).append(" /Root 1 0 R /Info ").append(info)
                .append(" 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        write(sb.toString());
        out.flush();
    }

    /** Texto como string hexadecimal UTF-16 (aceita acentos). */
    private static String pdfString(String s) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0xFE);
        b.write(0xFF);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.write(c >> 8);
            b.write(c & 255);
        }
        StringBuilder sb = new StringBuilder("<");
        for (byte x : b.toByteArray()) sb.append(String.format("%02X", x & 255));
        return sb.append('>').toString();
    }
}
