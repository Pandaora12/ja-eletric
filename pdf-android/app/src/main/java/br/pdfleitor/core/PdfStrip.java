package br.pdfleitor.core;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Gera uma cópia do PDF sem os comandos que desenham texto (Tj, TJ, ', "),
 * mantendo logos, faixas coloridas, marcas d'água, linhas e imagens. Usado na
 * conversão PDF → Word: o fundo da página (ex.: papel timbrado) vira uma imagem
 * atrás do texto, que continua editável. É feita por atualização incremental:
 * os fluxos de conteúdo são redefinidos no fim do arquivo original.
 */
public final class PdfStrip {

    private PdfStrip() {
    }

    /** Devolve o PDF sem texto, ou null se não for possível. */
    public static byte[] withoutText(PdfText pt) {
        try {
            if (pt.encrypted || pt.rootNum < 0) return null;
            byte[] src = pt.bytes();
            TreeMap<Integer, byte[]> redefined = new TreeMap<Integer, byte[]>();
            Set<Integer> seen = new HashSet<Integer>();
            for (int i = 0; i < pt.pageCount(); i++) {
                Map<String, Object> page = pt.pageDict(i);
                if (page == null) continue;
                Object contents = page.get("Contents");
                List<Object> refs = new ArrayList<Object>();
                if (contents instanceof PdfText.Ref) refs.add(contents);
                else if (contents instanceof List) refs.addAll((List<?>) contents);
                for (Object r : refs) {
                    if (!(r instanceof PdfText.Ref)) continue;
                    int num = ((PdfText.Ref) r).num;
                    if (!seen.add(num)) continue;
                    Object o = pt.resolve(r);
                    if (!(o instanceof PdfText.Stream)) continue;
                    byte[] stripped = strip(pt.decode((PdfText.Stream) o));
                    redefined.put(num, streamObject(((PdfText.Stream) o).dict, stripped));
                }
                forms(pt, pt.dict(page.get("Resources")), redefined, seen, 0);
            }
            if (redefined.isEmpty()) return null;
            return update(src, pt.rootNum, redefined);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Form XObjects (recursivamente) também podem conter texto. */
    private static void forms(PdfText pt, Map<String, Object> res, TreeMap<Integer, byte[]> out, Set<Integer> seen, int depth) {
        if (res == null || depth > 6) return;
        Map<String, Object> xo = pt.dict(res.get("XObject"));
        if (xo == null) return;
        for (Object v : xo.values()) {
            if (!(v instanceof PdfText.Ref)) continue;
            int num = ((PdfText.Ref) v).num;
            if (!seen.add(num)) continue;
            Object o = pt.resolve(v);
            if (!(o instanceof PdfText.Stream)) continue;
            PdfText.Stream s = (PdfText.Stream) o;
            if (!"Form".equals(pt.nameOf(s.dict.get("Subtype")))) continue;
            byte[] content = pt.decode(s);
            byte[] stripped = strip(content);
            if (stripped.length != content.length) out.put(num, streamObject(s.dict, stripped));
            forms(pt, pt.dict(s.dict.get("Resources")), out, seen, depth + 1);
        }
    }

    private static boolean textOp(String v) {
        return v.equals("Tj") || v.equals("TJ") || v.equals("'") || v.equals("\"");
    }

    /** Remove os operadores de texto e seus operandos; o resto do fluxo fica intacto. */
    static byte[] strip(byte[] c) {
        PdfText.Lexer lx = new PdfText.Lexer(c, 0, c.length);
        ByteArrayOutputStream out = new ByteArrayOutputStream(c.length);
        int copyFrom = 0, groupStart = -1;
        int guard = 0;
        while (guard++ < 10000000) {
            int before = lx.pos;
            Object t = lx.token();
            if (t == PdfText.EOF) break;
            if (groupStart < 0) groupStart = before;
            if (t == PdfText.Op.class || t == Map.class) {
                lx.complete(t, false);
                continue;
            }
            if (!(t instanceof PdfText.Op)) continue;
            String v = ((PdfText.Op) t).v;
            if (v.equals("BI")) {
                // imagem embutida: pula até EI (mantida)
                int ei = lx.pos;
                while (ei + 2 < c.length) {
                    if (c[ei] == 'E' && c[ei + 1] == 'I' && (ei == 0 || PdfText.Lexer.ws(c[ei - 1] & 0xFF))
                            && (ei + 2 >= c.length || PdfText.Lexer.ws(c[ei + 2] & 0xFF))) break;
                    ei++;
                }
                lx.pos = Math.min(c.length, ei + 2);
            } else if (textOp(v)) {
                out.write(c, copyFrom, groupStart - copyFrom);
                out.write(' ');
                copyFrom = lx.pos;
            }
            groupStart = -1;
        }
        out.write(c, copyFrom, c.length - copyFrom);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ escrita

    private static byte[] streamObject(Map<String, Object> dict, byte[] data) {
        StringBuilder sb = new StringBuilder("<<");
        for (Map.Entry<String, Object> e : dict.entrySet()) {
            String k = e.getKey();
            if (k.equals("Filter") || k.equals("DecodeParms") || k.equals("Length") || k.equals("DL")) continue;
            sb.append('/').append(name(k)).append(' ');
            value(sb, e.getValue());
            sb.append(' ');
        }
        sb.append("/Length ").append(data.length).append(">>\nstream\n");
        ByteArrayOutputStream o = new ByteArrayOutputStream(data.length + 200);
        byte[] head = sb.toString().getBytes(PdfText.ISO);
        o.write(head, 0, head.length);
        o.write(data, 0, data.length);
        byte[] tail = "\nendstream".getBytes(PdfText.ISO);
        o.write(tail, 0, tail.length);
        return o.toByteArray();
    }

    private static String name(String n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n.length(); i++) {
            char ch = n.charAt(i);
            if (ch < 33 || ch > 126 || "#/()<>[]{}%".indexOf(ch) >= 0) sb.append('#').append(String.format("%02X", (int) ch & 0xFF));
            else sb.append(ch);
        }
        return sb.toString();
    }

    private static void value(StringBuilder sb, Object v) {
        if (v instanceof PdfText.Ref) sb.append(((PdfText.Ref) v).num).append(" 0 R");
        else if (v instanceof PdfText.Name) sb.append('/').append(name(((PdfText.Name) v).v));
        else if (v instanceof PdfText.Str) {
            sb.append('<');
            for (byte b : ((PdfText.Str) v).b) sb.append(String.format("%02X", b & 0xFF));
            sb.append('>');
        } else if (v instanceof Long) sb.append(v);
        else if (v instanceof Double) {
            double d = (Double) v;
            sb.append(d == Math.rint(d) ? String.valueOf((long) d) : String.format(java.util.Locale.ROOT, "%.6f", d));
        } else if (v instanceof Boolean) sb.append(v);
        else if (v instanceof List) {
            sb.append('[');
            for (Object x : (List<?>) v) {
                value(sb, x);
                sb.append(' ');
            }
            sb.append(']');
        } else if (v instanceof Map) {
            sb.append("<<");
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                sb.append('/').append(name(String.valueOf(e.getKey()))).append(' ');
                value(sb, e.getValue());
                sb.append(' ');
            }
            sb.append(">>");
        } else sb.append("null");
    }

    /** Anexa os objetos redefinidos + nova tabela de referências (clássica ou em fluxo). */
    private static byte[] update(byte[] src, int root, TreeMap<Integer, byte[]> objs) {
        int sx = PdfText.lastIndexOf(src, "startxref".getBytes(PdfText.ISO));
        if (sx < 0) return null;
        PdfText.Lexer lx = new PdfText.Lexer(src, sx + 9, Math.min(src.length, sx + 40));
        Object pv = lx.token();
        if (!(pv instanceof Long)) return null;
        long prev = (Long) pv;
        if (prev < 0 || prev >= src.length) return null;
        boolean classic = prev + 4 <= src.length && src[(int) prev] == 'x' && src[(int) prev + 1] == 'r' && src[(int) prev + 2] == 'e' && src[(int) prev + 3] == 'f';
        // /Size atual
        long size = 0;
        int si = src.length;
        while ((si = PdfText.lastIndexOf(src, "/Size".getBytes(PdfText.ISO), si - 1)) >= 0) {
            PdfText.Lexer l2 = new PdfText.Lexer(src, si + 5, Math.min(src.length, si + 30));
            Object sz = l2.token();
            if (sz instanceof Long) {
                size = Math.max(size, (Long) sz);
                break;
            }
        }
        size = Math.max(size, objs.lastKey() + 1);
        ByteArrayOutputStream out = new ByteArrayOutputStream(src.length + 4096);
        out.write(src, 0, src.length);
        out.write('\n');
        TreeMap<Integer, Integer> offsets = new TreeMap<Integer, Integer>();
        for (Map.Entry<Integer, byte[]> e : objs.entrySet()) {
            offsets.put(e.getKey(), out.size());
            byte[] h = (e.getKey() + " 0 obj\n").getBytes(PdfText.ISO);
            out.write(h, 0, h.length);
            out.write(e.getValue(), 0, e.getValue().length);
            byte[] t = "\nendobj\n".getBytes(PdfText.ISO);
            out.write(t, 0, t.length);
        }
        StringBuilder sb = new StringBuilder();
        int xrefAt = out.size();
        if (classic) {
            sb.append("xref\n");
            for (Map.Entry<Integer, Integer> e : offsets.entrySet()) {
                sb.append(e.getKey()).append(" 1\n").append(String.format(java.util.Locale.ROOT, "%010d 00000 n \n", e.getValue()));
            }
            sb.append("trailer\n<</Size ").append(size).append(" /Root ").append(root).append(" 0 R /Prev ").append(prev)
                    .append(">>\nstartxref\n").append(xrefAt).append("\n%%EOF\n");
            byte[] b = sb.toString().getBytes(PdfText.ISO);
            out.write(b, 0, b.length);
        } else {
            // tabela em fluxo (/Type /XRef), sem compressão: W [1 4 2]
            long xnum = size;
            offsets.put((int) xnum, xrefAt);
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            StringBuilder idx = new StringBuilder();
            for (Map.Entry<Integer, Integer> e : offsets.entrySet()) {
                idx.append(e.getKey()).append(" 1 ");
                int off = e.getValue();
                data.write(1);
                data.write(off >>> 24);
                data.write(off >>> 16);
                data.write(off >>> 8);
                data.write(off);
                data.write(0);
                data.write(0);
            }
            byte[] d = data.toByteArray();
            sb.append(xnum).append(" 0 obj\n<</Type /XRef /Size ").append(xnum + 1).append(" /Root ").append(root)
                    .append(" 0 R /Prev ").append(prev).append(" /W [1 4 2] /Index [").append(idx).append("] /Length ")
                    .append(d.length).append(">>\nstream\n");
            byte[] h = sb.toString().getBytes(PdfText.ISO);
            out.write(h, 0, h.length);
            out.write(d, 0, d.length);
            byte[] t = ("\nendstream\nendobj\nstartxref\n" + xrefAt + "\n%%EOF\n").getBytes(PdfText.ISO);
            out.write(t, 0, t.length);
        }
        return out.toByteArray();
    }
}
