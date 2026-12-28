package br.pdfleitor.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Incorpora ao conteúdo das páginas o que foi colocado "por cima" do PDF como
 * anotação: carimbos e assinaturas visíveis (gov.br, certificados), campos de
 * formulário preenchidos, marca-texto, caixas de texto, desenhos. O leitor do
 * Android não desenha anotações, então sem isso elas simplesmente somem.
 *
 * O resultado é uma cópia só para exibição; o arquivo original não muda (e a
 * assinatura digital dele continua válida).
 */
public final class PdfFlatten {

    private PdfFlatten() {
    }

    /** Devolve o PDF com as anotações desenhadas nas páginas, ou null se não houver nada a incorporar. */
    public static byte[] apply(byte[] data) {
        try {
            // sem /Annots à vista e sem objetos compactados: não há anotação nenhuma (evita ler o arquivo todo)
            if (PdfText.indexOf(data, "/Annots".getBytes(PdfText.ISO), 0) < 0
                    && PdfText.indexOf(data, "/ObjStm".getBytes(PdfText.ISO), 0) < 0) return null;
            return apply(new PdfText(data));
        } catch (Throwable t) {
            return null;
        }
    }

    static byte[] apply(PdfText pt) {
        try {
            if (pt.encrypted || pt.rootNum < 0) return null;
            byte[] src = pt.bytes();
            TreeMap<Integer, byte[]> objs = new TreeMap<Integer, byte[]>();
            int next = Math.max(pt.maxObjectNumber() + 1, (int) Math.min(Integer.MAX_VALUE - 1000000, declaredSize(src)));
            int open = -1;
            for (int i = 0; i < pt.pageCount(); i++) {
                int pageNum = pt.pageNum(i);
                Map<String, Object> page = pt.pageDict(i);
                if (pageNum < 0 || page == null) continue;
                List<Object> annots = pt.array(page.get("Annots"));
                if (annots == null || annots.isEmpty()) continue;
                Map<String, Object> xobjects = new LinkedHashMap<String, Object>();
                List<Object> keep = new ArrayList<Object>();
                StringBuilder draw = new StringBuilder("\nQ\n");
                int n = 0;
                for (Object a : annots) {
                    String cmd = null;
                    try {
                        cmd = place(pt, a, "PLAn" + n, xobjects, objs);
                    } catch (RuntimeException ignored) {
                    }
                    if (cmd == null) keep.add(a);
                    else {
                        draw.append(cmd);
                        n++;
                    }
                }
                if (n == 0) continue;
                if (open < 0) {
                    open = next++;
                    objs.put(open, PdfStrip.streamObject(new LinkedHashMap<String, Object>(), "q\n".getBytes(PdfText.ISO)));
                }
                int close = next++;
                objs.put(close, PdfStrip.streamObject(new LinkedHashMap<String, Object>(), draw.toString().getBytes(PdfText.ISO)));

                // a página: recursos com os novos desenhos, conteúdo original entre q/Q e as anotações por cima
                Map<String, Object> node = pt.dict(new PdfText.Ref(pageNum));
                if (node == null) continue;
                Map<String, Object> out = new LinkedHashMap<String, Object>(node);
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                Map<String, Object> inherited = pt.dict(page.get("Resources"));
                if (inherited != null) res.putAll(inherited);
                Map<String, Object> xo = new LinkedHashMap<String, Object>();
                Map<String, Object> oldXo = pt.dict(res.get("XObject"));
                if (oldXo != null) xo.putAll(oldXo);
                xo.putAll(xobjects);
                res.put("XObject", xo);
                out.put("Resources", res);
                if (page.get("MediaBox") != null) out.put("MediaBox", page.get("MediaBox"));
                List<Object> contents = new ArrayList<Object>();
                contents.add(new PdfText.Ref(open));
                Object c = node.get("Contents");
                Object cr = c instanceof PdfText.Ref ? pt.resolve(c) : c;
                if (cr instanceof List) contents.addAll((List<?>) cr);
                else if (c instanceof PdfText.Ref) contents.add(c);
                contents.add(new PdfText.Ref(close));
                out.put("Contents", contents);
                if (keep.isEmpty()) out.remove("Annots");
                else out.put("Annots", keep);
                StringBuilder sb = new StringBuilder();
                PdfStrip.value(sb, out);
                objs.put(pageNum, sb.toString().getBytes(PdfText.ISO));
            }
            if (open < 0) return null;
            return PdfStrip.update(src, pt.rootNum, objs);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Prepara uma anotação para ser desenhada na página. Devolve o comando de
     * desenho, ou null se ela não tem aparência própria (links, notas ocultas…).
     */
    private static String place(PdfText pt, Object ref, String name, Map<String, Object> xobjects, TreeMap<Integer, byte[]> objs) {
        Map<String, Object> a = pt.dict(ref);
        if (a == null) return null;
        String subtype = pt.nameOf(a.get("Subtype"));
        if (subtype == null || subtype.equals("Popup") || subtype.equals("Link")) return null;
        int flags = pt.intOf(a.get("F"), 0);
        if ((flags & 2) != 0 || (flags & 32) != 0) return null; // oculta / não exibir na tela
        if (a.get("OC") != null) return null; // camada opcional: não dá para saber se está ligada
        Map<String, Object> ap = pt.dict(a.get("AP"));
        if (ap == null) return null;
        Object n = ap.get("N");
        Object target = pt.resolve(n);
        if (target instanceof Map) {
            // um aspecto por estado (caixas de seleção, botões de opção)
            String state = pt.nameOf(a.get("AS"));
            if (state == null) return null;
            n = ((Map<?, ?>) target).get(state);
            target = pt.resolve(n);
        }
        if (!(n instanceof PdfText.Ref) || !(target instanceof PdfText.Stream)) return null;
        PdfText.Stream form = (PdfText.Stream) target;
        List<Object> bb = pt.array(form.dict.get("BBox")), rc = pt.array(a.get("Rect"));
        if (bb == null || bb.size() < 4 || rc == null || rc.size() < 4) return null;
        double[] b = new double[4], r = new double[4];
        for (int i = 0; i < 4; i++) {
            b[i] = pt.numR(bb.get(i), 0);
            r[i] = pt.numR(rc.get(i), 0);
        }
        double[] m = {1, 0, 0, 1, 0, 0};
        List<Object> mm = pt.array(form.dict.get("Matrix"));
        if (mm != null && mm.size() >= 6) for (int i = 0; i < 6; i++) m[i] = pt.numR(mm.get(i), m[i]);
        // caixa da aparência depois da matriz dela (ISO 32000, algoritmo 8.1)
        double x0 = Double.MAX_VALUE, y0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, y1 = -Double.MAX_VALUE;
        double[][] corners = {{b[0], b[1]}, {b[2], b[1]}, {b[2], b[3]}, {b[0], b[3]}};
        for (double[] p : corners) {
            double x = m[0] * p[0] + m[2] * p[1] + m[4], y = m[1] * p[0] + m[3] * p[1] + m[5];
            x0 = Math.min(x0, x);
            x1 = Math.max(x1, x);
            y0 = Math.min(y0, y);
            y1 = Math.max(y1, y);
        }
        double rx0 = Math.min(r[0], r[2]), rx1 = Math.max(r[0], r[2]), ry0 = Math.min(r[1], r[3]), ry1 = Math.max(r[1], r[3]);
        double w = x1 - x0, h = y1 - y0;
        if (!(w > 1e-6) || !(h > 1e-6) || !(rx1 - rx0 > 1e-6) || !(ry1 - ry0 > 1e-6)) return null;
        double sx = (rx1 - rx0) / w, sy = (ry1 - ry0) / h;
        double tx = rx0 - x0 * sx, ty = ry0 - y0 * sy;
        if (Double.isNaN(sx + sy + tx + ty) || Double.isInfinite(sx + sy + tx + ty)) return null;

        int num = ((PdfText.Ref) n).num;
        if (!"Form".equals(pt.nameOf(form.dict.get("Subtype"))) && !objs.containsKey(num)) {
            // aparência sem /Subtype /Form: só os leitores "de anotação" aceitam; regrava como desenho normal
            if (form.dict.get("Filter") != null && !decodable(pt, form.dict.get("Filter"))) return null;
            Map<String, Object> d = new LinkedHashMap<String, Object>(form.dict);
            d.put("Type", new PdfText.Name("XObject"));
            d.put("Subtype", new PdfText.Name("Form"));
            objs.put(num, PdfStrip.streamObject(d, pt.decode(form)));
        }
        xobjects.put(name, n);
        return String.format(Locale.ROOT, "q %s 0 0 %s %s %s cm /%s Do Q\n", f(sx), f(sy), f(tx), f(ty), name);
    }

    private static boolean decodable(PdfText pt, Object filter) {
        Object f = pt.resolve(filter);
        List<Object> list = new ArrayList<Object>();
        if (f instanceof List) list.addAll((List<?>) f);
        else list.add(f);
        for (Object o : list) {
            String n = pt.nameOf(o);
            if (n == null) return false;
            if (!(n.equals("FlateDecode") || n.equals("Fl") || n.equals("LZWDecode") || n.equals("LZW") || n.equals("ASCIIHexDecode")
                    || n.equals("AHx") || n.equals("ASCII85Decode") || n.equals("A85") || n.equals("RunLengthDecode") || n.equals("RL"))) return false;
        }
        return true;
    }

    private static String f(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e9) return String.valueOf((long) v);
        String s = String.format(Locale.ROOT, "%.5f", v);
        return s.contains(".") ? s.replaceAll("0+$", "").replaceAll("\\.$", "") : s;
    }

    /** Maior /Size declarado no arquivo (os números novos começam depois dele). */
    private static long declaredSize(byte[] src) {
        long size = 0;
        byte[] key = "/Size".getBytes(PdfText.ISO);
        int at = 0;
        int guard = 0;
        while ((at = PdfText.indexOf(src, key, at)) >= 0 && guard++ < 10000) {
            Object v = new PdfText.Lexer(src, at + 5, Math.min(src.length, at + 30)).token();
            if (v instanceof Long && (Long) v < 50000000L) size = Math.max(size, (Long) v);
            at += 5;
        }
        return size;
    }
}
