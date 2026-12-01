package br.pdfleitor.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/** Extrai imagens (Image XObjects) de PDFs como JPEG ou PNG. */
final class PdfImages {

    private PdfImages() {
    }

    static PdfText.Img extract(PdfText pt, PdfText.Stream st) throws IOException {
        Map<String, Object> d = st.dict;
        int w = pt.intOf(d.get("Width"), 0), h = pt.intOf(d.get("Height"), 0);
        if (w <= 0 || h <= 0 || (long) w * h > 25000000L) return null;
        Object im = pt.resolve(d.get("ImageMask"));
        if (im != null && "true".equals(String.valueOf(im))) return null;
        String last = lastFilter(pt, d.get("Filter"));
        PdfText.Img out = new PdfText.Img();
        out.pw = w;
        out.ph = h;
        if ("DCTDecode".equals(last) || "DCT".equals(last)) {
            Object cs = pt.resolve(d.get("ColorSpace"));
            if (cs instanceof PdfText.Name && "DeviceCMYK".equals(((PdfText.Name) cs).v)) return null;
            out.data = pt.decode(st);
            out.mime = "image/jpeg";
            return out.data != null && out.data.length > 4 ? out : null;
        }
        if (last != null && !(last.equals("FlateDecode") || last.equals("Fl") || last.equals("LZWDecode")
                || last.equals("LZW") || last.equals("RunLengthDecode") || last.equals("RL")
                || last.equals("ASCIIHexDecode") || last.equals("AHx") || last.equals("ASCII85Decode") || last.equals("A85")))
            return null; // JPX, JBIG2, CCITT: não suportados
        int bpc = pt.intOf(d.get("BitsPerComponent"), 8);
        byte[] raw = pt.decode(st);
        if (raw == null) return null;
        Object cs = pt.resolve(d.get("ColorSpace"));
        int comps;
        byte[] palette = null;
        int palComps = 3;
        String csName = cs instanceof PdfText.Name ? ((PdfText.Name) cs).v : null;
        List<Object> csArr = pt.array(cs);
        if (csArr != null && !csArr.isEmpty()) csName = pt.nameOf(csArr.get(0));
        if (csName == null) csName = "DeviceRGB";
        if (csName.equals("DeviceGray") || csName.equals("CalGray") || csName.equals("G")) comps = 1;
        else if (csName.equals("DeviceRGB") || csName.equals("CalRGB") || csName.equals("RGB")) comps = 3;
        else if (csName.equals("DeviceCMYK") || csName.equals("CMYK")) comps = 4;
        else if (csName.equals("ICCBased") && csArr != null && csArr.size() > 1) {
            comps = pt.intOf(pt.dict(csArr.get(1)).get("N"), 3);
        } else if ((csName.equals("Indexed") || csName.equals("I")) && csArr != null && csArr.size() >= 4) {
            comps = 1;
            Object base = pt.resolve(csArr.get(1));
            String bn = base instanceof PdfText.Name ? ((PdfText.Name) base).v : null;
            List<Object> ba = pt.array(base);
            if (ba != null && !ba.isEmpty()) {
                bn = pt.nameOf(ba.get(0));
                if ("ICCBased".equals(bn) && ba.size() > 1) palComps = pt.intOf(pt.dict(ba.get(1)).get("N"), 3);
            }
            if ("DeviceGray".equals(bn) || "CalGray".equals(bn)) palComps = 1;
            else if ("DeviceCMYK".equals(bn)) palComps = 4;
            Object lk = pt.resolve(csArr.get(3));
            if (lk instanceof PdfText.Stream) palette = pt.decode((PdfText.Stream) lk);
            else if (lk instanceof PdfText.Str) palette = ((PdfText.Str) lk).b;
            if (palette == null) return null;
        } else return null;
        if (comps != 1 && comps != 3 && comps != 4) return null;
        if (bpc != 8 && !(comps == 1 && (bpc == 1 || bpc == 2 || bpc == 4))) return null;
        int rowBytes = (w * comps * bpc + 7) / 8;
        if (raw.length < (long) rowBytes * h) return null;
        // máscara suave (transparência)
        byte[] alpha = null;
        Object sm = pt.resolve(d.get("SMask"));
        if (sm instanceof PdfText.Stream) {
            PdfText.Stream ss = (PdfText.Stream) sm;
            int aw = pt.intOf(ss.dict.get("Width"), 0), ah = pt.intOf(ss.dict.get("Height"), 0);
            if (aw == w && ah == h && pt.intOf(ss.dict.get("BitsPerComponent"), 8) == 8) {
                byte[] a = pt.decode(ss);
                if (a != null && a.length >= w * h) alpha = a;
            }
        }
        boolean gray = comps == 1 && palette == null;
        int outC = gray ? (alpha != null ? 2 : 1) : (alpha != null ? 4 : 3);
        byte[] px = new byte[(w * outC + 1) * h];
        int o = 0;
        int max = (1 << bpc) - 1;
        for (int y = 0; y < h; y++) {
            px[o++] = 0; // filtro None
            int rs = y * rowBytes;
            for (int x = 0; x < w; x++) {
                if (comps == 1) {
                    int v;
                    if (bpc == 8) v = raw[rs + x] & 255;
                    else {
                        int bit = x * bpc;
                        v = (raw[rs + (bit >> 3)] >> (8 - bpc - (bit & 7))) & max;
                    }
                    if (palette != null) {
                        int pi = v * palComps;
                        int r, g, b;
                        if (pi + palComps > palette.length) r = g = b = 0;
                        else if (palComps == 1) r = g = b = palette[pi] & 255;
                        else if (palComps == 4) {
                            int[] c = cmyk(palette[pi] & 255, palette[pi + 1] & 255, palette[pi + 2] & 255, palette[pi + 3] & 255);
                            r = c[0];
                            g = c[1];
                            b = c[2];
                        } else {
                            r = palette[pi] & 255;
                            g = palette[pi + 1] & 255;
                            b = palette[pi + 2] & 255;
                        }
                        px[o++] = (byte) r;
                        px[o++] = (byte) g;
                        px[o++] = (byte) b;
                    } else {
                        px[o++] = (byte) (bpc == 8 ? v : v * 255 / max);
                    }
                } else if (comps == 3) {
                    int i = rs + x * 3;
                    px[o++] = raw[i];
                    px[o++] = raw[i + 1];
                    px[o++] = raw[i + 2];
                } else {
                    int i = rs + x * 4;
                    int[] c = cmyk(raw[i] & 255, raw[i + 1] & 255, raw[i + 2] & 255, raw[i + 3] & 255);
                    px[o++] = (byte) c[0];
                    px[o++] = (byte) c[1];
                    px[o++] = (byte) c[2];
                }
                if (alpha != null) px[o++] = alpha[y * w + x];
            }
        }
        int colorType = gray ? (alpha != null ? 4 : 0) : (alpha != null ? 6 : 2);
        out.data = png(w, h, colorType, px);
        out.mime = "image/png";
        return out;
    }

    private static int[] cmyk(int c, int m, int y, int k) {
        return new int[]{255 - Math.min(255, c + k), 255 - Math.min(255, m + k), 255 - Math.min(255, y + k)};
    }

    private static String lastFilter(PdfText pt, Object f) {
        f = pt.resolve(f);
        if (f instanceof PdfText.Name) return ((PdfText.Name) f).v;
        List<Object> l = pt.array(f);
        if (l != null && !l.isEmpty()) return pt.nameOf(l.get(l.size() - 1));
        return null;
    }

    static byte[] png(int w, int h, int colorType, byte[] filtered) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(filtered.length / 3 + 1024);
        bos.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
        ByteArrayOutputStream ih = new ByteArrayOutputStream();
        int32(ih, w);
        int32(ih, h);
        ih.write(8);
        ih.write(colorType);
        ih.write(0);
        ih.write(0);
        ih.write(0);
        chunk(bos, "IHDR", ih.toByteArray());
        Deflater def = new Deflater(6);
        def.setInput(filtered);
        def.finish();
        ByteArrayOutputStream z = new ByteArrayOutputStream(filtered.length / 3 + 64);
        byte[] buf = new byte[65536];
        while (!def.finished()) {
            int n = def.deflate(buf);
            z.write(buf, 0, n);
        }
        def.end();
        chunk(bos, "IDAT", z.toByteArray());
        chunk(bos, "IEND", new byte[0]);
        return bos.toByteArray();
    }

    private static void int32(ByteArrayOutputStream o, int v) {
        o.write(v >>> 24);
        o.write(v >>> 16);
        o.write(v >>> 8);
        o.write(v);
    }

    private static void chunk(ByteArrayOutputStream o, String type, byte[] data) throws IOException {
        int32(o, data.length);
        byte[] t = type.getBytes("ISO-8859-1");
        o.write(t);
        o.write(data);
        CRC32 crc = new CRC32();
        crc.update(t);
        crc.update(data);
        int32(o, (int) crc.getValue());
    }
}
