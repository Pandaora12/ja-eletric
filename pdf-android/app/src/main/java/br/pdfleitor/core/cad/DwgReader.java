package br.pdfleitor.core.cad;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Leitor de arquivos DWG (AutoCAD 2000, 2004, 2010, 2013 e 2018) escrito do
 * zero, a partir da especificação aberta do formato. Decodifica o mapa de
 * objetos e as entidades 2D usadas em plantas: linhas, arcos, círculos,
 * polilinhas, textos, blocos com atributos, cotas, hachuras, elipses,
 * splines, sólidos e camadas.
 */
public final class DwgReader {

    static final int R2000 = 1, R2004 = 2, R2007 = 3, R2010 = 4, R2013 = 5, R2018 = 6;
    private static final Charset CP1252 = Charset.forName("windows-1252");

    private final byte[] file;
    private int ver;
    private final Cad cad = new Cad();
    /** Dados dos objetos (R2000: o próprio arquivo; R2004+: seção AcDbObjects). */
    private byte[] objData;
    /** Classes (tipos >= 500): número → nome DXF. */
    private final Map<Integer, String> classes = new HashMap<Integer, String>();
    private int maint;

    private DwgReader(byte[] data) {
        this.file = data;
    }

    public static Cad read(byte[] data) throws Exception {
        return new DwgReader(data).parse();
    }

    /** Versão legível a partir da assinatura. */
    public static String versionName(byte[] d) {
        if (d == null || d.length < 6) return "";
        String v = new String(d, 0, 6, CP1252);
        if (v.equals("AC1015")) return "AutoCAD 2000";
        if (v.equals("AC1018")) return "AutoCAD 2004";
        if (v.equals("AC1021")) return "AutoCAD 2007";
        if (v.equals("AC1024")) return "AutoCAD 2010";
        if (v.equals("AC1027")) return "AutoCAD 2013";
        if (v.equals("AC1032")) return "AutoCAD 2018";
        if (v.equals("AC1014")) return "AutoCAD R14";
        if (v.equals("AC1012")) return "AutoCAD R13";
        return v;
    }

    private Cad parse() throws Exception {
        if (file.length < 0x100) throw new Exception("Arquivo DWG inválido.");
        String sig = new String(file, 0, 6, CP1252);
        cad.version = versionName(file);
        if (sig.equals("AC1015")) ver = R2000;
        else if (sig.equals("AC1018")) ver = R2004;
        else if (sig.equals("AC1021")) ver = R2007;
        else if (sig.equals("AC1024")) ver = R2010;
        else if (sig.equals("AC1027")) ver = R2013;
        else if (sig.equals("AC1032")) ver = R2018;
        else if (sig.startsWith("AC10")) {
            throw new UnsupportedOperationException("Esta planta usa um formato muito antigo do AutoCAD (" + cad.version + "). "
                    + "Salve no formato 2000 ou mais recente e abra novamente.");
        } else throw new Exception("Arquivo DWG inválido.");

        maint = file[0x0B] & 255;
        List<long[]> map; // {handle, offset}
        if (ver == R2000) {
            objData = file;
            map = objectMapR2000();
            try {
                int n = le32(file, 0x15);
                for (int i = 0, q = 0x19; i < n; i++, q += 9) {
                    if ((file[q] & 255) == 1) readClasses(file, le32(file, q + 1));
                }
            } catch (Throwable ignored) {
            }
        } else {
            Map<String, byte[]> sections = ver == R2007 ? Dwg2007.sections(file) : sectionsR2004();
            objData = sections.get("AcDb:AcDbObjects");
            byte[] handles = sections.get("AcDb:Handles");
            if (objData == null || handles == null) throw new Exception("Seções do DWG não encontradas.");
            map = objectMap(handles, 0, handles.length);
            byte[] cls = sections.get("AcDb:Classes");
            if (cls != null) {
                try {
                    readClasses(cls, 0);
                } catch (Throwable ignored) {
                }
            }
        }
        for (long[] m : map) {
            try {
                parseObject(m[0], (int) m[1]);
            } catch (Throwable t) {
                cad.skipped++;
            }
        }
        finish();
        return cad;
    }

    // ================================================================== bits

    /** Leitor de bits do formato DWG (pos e end em bits, relativos a base). */
    final class Bits {
        final byte[] b;
        final int base;
        long pos, end;

        Bits(byte[] b, int base, long endBits) {
            this.b = b;
            this.base = base;
            this.end = endBits;
        }

        Bits at(long p) {
            Bits n = new Bits(b, base, end);
            n.pos = p;
            return n;
        }

        int bit() {
            if (pos >= end) throw new IndexOutOfBoundsException();
            int i = base + (int) (pos >> 3);
            int v = (b[i] >> (7 - (int) (pos & 7))) & 1;
            pos++;
            return v;
        }

        int bb() {
            return (bit() << 1) | bit();
        }

        int rc() {
            if (pos + 8 > end) throw new IndexOutOfBoundsException();
            int i = base + (int) (pos >> 3), sh = (int) (pos & 7);
            int v;
            if (sh == 0) v = b[i] & 255;
            else v = (((b[i] & 255) << sh) | ((b[i + 1] & 255) >> (8 - sh))) & 255;
            pos += 8;
            return v;
        }

        int rs() {
            int a = rc();
            return a | (rc() << 8);
        }

        long rl() {
            long a = rs();
            return a | ((long) rs() << 16);
        }

        double rd() {
            long v = 0;
            for (int i = 0; i < 8; i++) v |= ((long) rc()) << (8 * i);
            return Double.longBitsToDouble(v);
        }

        int bs() {
            switch (bb()) {
                case 0:
                    return rs();
                case 1:
                    return rc();
                case 2:
                    return 0;
                default:
                    return 256;
            }
        }

        long bl() {
            switch (bb()) {
                case 0:
                    return rl();
                case 1:
                    return rc();
                case 2:
                    return 0;
                default:
                    return 256;
            }
        }

        long bll() {
            int len = (bb() << 1) | bit();
            long r = 0;
            for (int i = 0; i < len; i++) r |= ((long) rc()) << (8 * i);
            return r;
        }

        double bd() {
            switch (bb()) {
                case 0:
                    return rd();
                case 1:
                    return 1.0;
                default:
                    return 0.0;
            }
        }

        double dd(double def) {
            int code = bb();
            if (code == 0) return def;
            if (code == 3) return rd();
            long v = Double.doubleToRawLongBits(def);
            if (code == 2) {
                long b4 = rc(), b5 = rc();
                v = (v & ~(0xFFFFL << 32)) | (b4 << 32) | (b5 << 40);
            }
            long lo = 0;
            for (int i = 0; i < 4; i++) lo |= ((long) rc()) << (8 * i);
            v = (v & ~0xFFFFFFFFL) | lo;
            return Double.longBitsToDouble(v);
        }

        double bt() {
            return bit() == 1 ? 0.0 : bd();
        }

        /** Extrusão: (0,0,1) compactada em 1 bit. */
        double[] be() {
            if (bit() == 1) return new double[]{0, 0, 1};
            return new double[]{bd(), bd(), bd()};
        }

        double[] bd3() {
            return new double[]{bd(), bd(), bd()};
        }

        /** Handle: {código, valor}. */
        long[] h() {
            int c = rc();
            int size = c & 15, code = (c >> 4) & 15;
            long v = 0;
            for (int i = 0; i < size; i++) v = (v << 8) | rc();
            return new long[]{code, v};
        }

        int bot() {
            int code = bb();
            if (code == 0) return rc();
            if (code == 1) return rc() + 0x1f0;
            return rs();
        }

        String tv() {
            int len = bs();
            if (len <= 0) return "";
            if (len > 65535 || pos + len * 8L > end) throw new IndexOutOfBoundsException();
            byte[] s = new byte[len];
            for (int i = 0; i < len; i++) s[i] = (byte) rc();
            int n = len;
            while (n > 0 && s[n - 1] == 0) n--;
            return new String(s, 0, n, CP1252);
        }

        String tu() {
            int len = bs();
            if (len <= 0) return "";
            if (pos + len * 16L > end) throw new IndexOutOfBoundsException();
            char[] s = new char[len];
            for (int i = 0; i < len; i++) s[i] = (char) rs();
            int n = len;
            while (n > 0 && s[n - 1] == 0) n--;
            return new String(s, 0, n);
        }
    }

    /** Lê modular char sem sinal a partir de um índice de byte; devolve {valor, novoÍndice}. */
    private static long[] umc(byte[] d, int i) {
        long r = 0;
        int sh = 0;
        while (true) {
            int c = d[i++] & 255;
            r |= ((long) (c & 0x7f)) << sh;
            sh += 7;
            if ((c & 0x80) == 0 || sh > 56) break;
        }
        return new long[]{r, i};
    }

    /** Modular char com sinal (bit 0x40 do último byte). */
    private static long[] mc(byte[] d, int i) {
        long r = 0;
        int sh = 0;
        while (true) {
            int c = d[i++] & 255;
            if ((c & 0x80) == 0) {
                boolean neg = (c & 0x40) != 0;
                r |= ((long) (c & 0x3f)) << sh;
                return new long[]{neg ? -r : r, i};
            }
            r |= ((long) (c & 0x7f)) << sh;
            sh += 7;
            if (sh > 35) return new long[]{r, i};
        }
    }

    private static int le32(byte[] d, int i) {
        return (d[i] & 255) | (d[i + 1] & 255) << 8 | (d[i + 2] & 255) << 16 | (d[i + 3] & 255) << 24;
    }

    private static long le64(byte[] d, int i) {
        return (le32(d, i) & 0xFFFFFFFFL) | ((long) le32(d, i + 4) << 32);
    }

    // ================================================================== R2000

    private List<long[]> objectMapR2000() throws Exception {
        int n = le32(file, 0x15);
        if (n < 3 || n > 32) throw new Exception("Cabeçalho do DWG inválido.");
        int p = 0x19;
        int address = -1, size = 0;
        for (int i = 0; i < n; i++) {
            int num = file[p] & 255;
            int addr = le32(file, p + 1), sz = le32(file, p + 5);
            if (num == 2) {
                address = addr;
                size = sz;
            }
            p += 9;
        }
        if (address <= 0 || address >= file.length) throw new Exception("Mapa de objetos do DWG não encontrado.");
        return objectMap(file, address, Math.min(file.length, address + size));
    }

    /** Mapa de objetos: blocos de até 2032 bytes com pares (handle, posição) relativos. */
    private List<long[]> objectMap(byte[] d, int start, int end) {
        List<long[]> out = new ArrayList<long[]>();
        int p = start;
        while (p + 2 <= end) {
            int secSize = ((d[p] & 255) << 8) | (d[p + 1] & 255);
            if (secSize <= 2) break;
            int secEnd = p + secSize;
            int q = p + 2;
            long handle = 0, loc = 0;
            while (q < secEnd && q < d.length) {
                long[] a = umc(d, q);
                handle += a[0];
                long[] b = mc(d, (int) a[1]);
                loc += b[0];
                q = (int) b[1];
                out.add(new long[]{handle, loc});
            }
            p = secEnd + 2; // CRC
        }
        return out;
    }

    // ================================================================== classes

    private void readClasses(byte[] d, int start) {
        int p = start + 16; // sentinela
        long size = le32(d, p) & 0xFFFFFFFFL;
        p += 4;
        if ((ver >= R2010 && maint > 3) || ver >= R2018) p += 4;
        long bitsize = 0;
        if (ver >= R2007) {
            bitsize = le32(d, p) & 0xFFFFFFFFL;
            p += 4;
        }
        if (size <= 0 || p + size > d.length) size = d.length - p;
        Bits b = new Bits(d, p, size * 8);
        Bits str = null;
        if (ver >= R2007) {
            long st = bitsize + ((ver == R2007 || (ver == R2010 && maint < 3)) ? 159 : 191);
            Bits s0 = new Bits(d, start, (long) (d.length - start) * 8);
            s0.pos = st;
            if (s0.bit() == 1) {
                st -= 16;
                s0.pos = st;
                long ds = s0.rs();
                if ((ds & 0x8000) != 0) {
                    st -= 16;
                    s0.pos = st;
                    long hi = s0.rs();
                    ds = (ds & 0x7fff) | (hi << 15);
                }
                st -= ds;
                str = new Bits(d, start, (long) (d.length - start) * 8);
                str.pos = st;
            }
        }
        int count = Integer.MAX_VALUE;
        if (ver >= R2004) {
            int maxNum = b.bs();
            b.rc();
            b.rc();
            b.bit();
            count = Math.max(0, maxNum - 499);
        }
        for (int i = 0; i < count && b.pos + 40 < b.end; i++) {
            int num = b.bs();
            b.bs();
            String dxf;
            if (ver >= R2007) {
                if (str == null) return;
                str.tu();
                str.tu();
                dxf = str.tu();
            } else {
                b.tv();
                b.tv();
                dxf = b.tv();
            }
            b.bit();
            b.bs();
            if (ver >= R2004) {
                b.bl();
                b.bs();
                b.bs();
                b.bl();
                b.bl();
            }
            classes.put(num, dxf.toUpperCase());
        }
    }

    // ================================================================== R2004+

    private static final class Page {
        int number;
        long address, size;
    }

    private Map<String, byte[]> sectionsR2004() throws Exception {
        byte[] h = new byte[0x6c];
        long seed = 1;
        for (int i = 0; i < h.length; i++) {
            seed = (seed * 0x343fd + 0x269ec3) & 0xFFFFFFFFL;
            h[i] = (byte) (file[0x80 + i] ^ (seed >> 16));
        }
        if (!new String(h, 0, 11, CP1252).equals("AcFssFcAJMB")) throw new Exception("Cabeçalho do DWG inválido.");
        int sectionMapId = le32(h, 0x50);
        long sectionMapAddr = le64(h, 0x54) + 0x100;
        int sectionInfoId = le32(h, 0x5c);
        // ---- mapa de páginas
        int sm = (int) sectionMapAddr;
        if (sm + 20 > file.length || le32(file, sm) != 0x41630e3b) throw new Exception("Mapa de seções do DWG não encontrado.");
        int decomp = le32(file, sm + 4), comp = le32(file, sm + 8);
        byte[] mapData = decompress(file, sm + 20, comp, decomp);
        Map<Integer, Page> pages = new HashMap<Integer, Page>();
        long addr = 0x100;
        int q = 0;
        while (q + 8 <= mapData.length) {
            int num = le32(mapData, q);
            long sz = le32(mapData, q + 4) & 0xFFFFFFFFL;
            q += 8;
            Page pg = new Page();
            pg.number = num;
            pg.address = addr;
            pg.size = sz;
            if (num >= 0) pages.put(num, pg);
            addr += sz;
            if (num < 0) q += 16;
        }
        Page mapPg = pages.get(sectionMapId);
        if (mapPg != null) mapPg.address = sectionMapAddr;
        // ---- informações das seções
        Page info = pages.get(sectionInfoId);
        if (info == null) throw new Exception("Índice de seções do DWG não encontrado.");
        int ia = (int) info.address;
        if (le32(file, ia) != 0x4163003b) throw new Exception("Índice de seções do DWG inválido.");
        byte[] infoData = decompress(file, ia + 20, le32(file, ia + 8), le32(file, ia + 4));
        int numDesc = le32(infoData, 0);
        Map<String, byte[]> out = new HashMap<String, byte[]>();
        int p = 20;
        for (int i = 0; i < numDesc && p + 96 <= infoData.length; i++) {
            long size = le64(infoData, p);
            int numPages = le32(infoData, p + 8);
            int maxDecomp = le32(infoData, p + 12);
            int compressed = le32(infoData, p + 20);
            int n = 0;
            while (n < 64 && infoData[p + 32 + n] != 0) n++;
            String name = new String(infoData, p + 32, n, CP1252);
            p += 96;
            boolean wanted = name.equals("AcDb:AcDbObjects") || name.equals("AcDb:Handles") || name.equals("AcDb:Classes");
            byte[] buf = null;
            if (wanted && size > 0 && size < 0x40000000L && numPages >= 0 && maxDecomp > 0) {
                buf = new byte[(int) Math.max(size, (long) numPages * maxDecomp)];
            }
            for (int j = 0; j < numPages && p + 16 <= infoData.length; j++) {
                int pageNum = le32(infoData, p);
                int dataSize = le32(infoData, p + 4);
                p += 16;
                if (buf == null) continue;
                Page pg = pages.get(pageNum);
                if (pg == null) continue;
                int a = (int) pg.address;
                // cabeçalho da página, cifrado com o endereço
                int mask = 0x4164536b ^ a;
                int compSize = le32(file, a + 8) ^ mask;
                if (compressed == 2) {
                    byte[] dec = decompress(file, a + 32, compSize, maxDecomp);
                    System.arraycopy(dec, 0, buf, j * maxDecomp, Math.min(dec.length, buf.length - j * maxDecomp));
                } else {
                    int len = Math.min(dataSize, buf.length - j * maxDecomp);
                    System.arraycopy(file, a + 32, buf, j * maxDecomp, Math.max(0, Math.min(len, file.length - a - 32)));
                }
            }
            if (buf != null) out.put(name, buf);
        }
        return out;
    }

    /** Descompressão LZ77 das seções do DWG 2004+. */
    static byte[] decompress(byte[] src, int start, int compSize, int decompSize) {
        byte[] dst = new byte[Math.max(0, decompSize)];
        int[] sp = {start};
        int end = Math.min(src.length, start + compSize);
        int d = 0;
        int[] op = {0};
        int lit = literal(src, sp, op);
        for (int i = 0; i < lit && d < dst.length && sp[0] < src.length; i++) dst[d++] = src[sp[0]++];
        int opcode1 = 0;
        while (sp[0] < end && d < dst.length) {
            if (opcode1 == 0) opcode1 = src[sp[0]++] & 255;
            int compBytes, compOffset;
            int[] litLen = {0};
            if (opcode1 >= 0x40) {
                compBytes = ((opcode1 & 0xF0) >> 4) - 1;
                int opcode2 = src[sp[0]++] & 255;
                compOffset = (opcode2 << 2) | ((opcode1 & 0x0C) >> 2);
                if ((opcode1 & 3) != 0) {
                    litLen[0] = opcode1 & 3;
                    opcode1 = 0;
                } else {
                    litLen[0] = literal(src, sp, op);
                    opcode1 = op[0];
                }
            } else if (opcode1 >= 0x21 && opcode1 <= 0x3F) {
                compBytes = opcode1 - 0x1E;
                compOffset = twoByte(src, sp, litLen);
                if (litLen[0] != 0) opcode1 = 0;
                else {
                    litLen[0] = literal(src, sp, op);
                    opcode1 = op[0];
                }
            } else if (opcode1 == 0x20) {
                compBytes = longOffset(src, sp) + 0x21;
                compOffset = twoByte(src, sp, litLen);
                if (litLen[0] != 0) opcode1 = 0;
                else {
                    litLen[0] = literal(src, sp, op);
                    opcode1 = op[0];
                }
            } else if (opcode1 >= 0x12 && opcode1 <= 0x1F) {
                compBytes = (opcode1 & 0x0F) + 2;
                compOffset = twoByte(src, sp, litLen) + 0x3FFF;
                if (litLen[0] != 0) opcode1 = 0;
                else {
                    litLen[0] = literal(src, sp, op);
                    opcode1 = op[0];
                }
            } else if (opcode1 == 0x10) {
                compBytes = longOffset(src, sp) + 9;
                compOffset = twoByte(src, sp, litLen) + 0x3FFF;
                if (litLen[0] != 0) opcode1 = 0;
                else {
                    litLen[0] = literal(src, sp, op);
                    opcode1 = op[0];
                }
            } else {
                break; // 0x11 = fim; outros = erro
            }
            int s = d - compOffset - 1;
            if (s < 0) break;
            for (int i = 0; i < compBytes && d < dst.length; i++) dst[d++] = dst[s++];
            for (int i = 0; i < litLen[0] && d < dst.length && sp[0] < src.length; i++) dst[d++] = src[sp[0]++];
        }
        return dst;
    }

    private static int literal(byte[] src, int[] sp, int[] opcode) {
        opcode[0] = 0;
        int b = src[sp[0]++] & 255;
        if (b >= 0x01 && b <= 0x0F) return b + 3;
        if (b == 0) {
            int total = 0x0F;
            while (sp[0] < src.length && (b = src[sp[0]++] & 255) == 0) total += 0xFF;
            return total + b + 3;
        }
        if ((b & 0xF0) != 0) opcode[0] = b;
        return 0;
    }

    private static int longOffset(byte[] src, int[] sp) {
        int total = 0;
        int b = src[sp[0]++] & 255;
        if (b == 0) {
            total = 0xFF;
            while (sp[0] < src.length && (b = src[sp[0]++] & 255) == 0) total += 0xFF;
        }
        return total + b;
    }

    private static int twoByte(byte[] src, int[] sp, int[] litLen) {
        int first = src[sp[0]++] & 255, second = src[sp[0]++] & 255;
        litLen[0] = first & 3;
        return (first >> 2) | (second << 6);
    }

    // ================================================================== objetos

    private boolean isEntity(int t) {
        if (t >= 500) return classKind(t) != 0;
        return (t >= 1 && t <= 41) || t == 44 || t == 45 || t == 46 || t == 47 || t == 77 || t == 78;
    }

    /** 1 = tabela (como INSERT), 2 = cota (bloco anônimo), 0 = outra. */
    private int classKind(int t) {
        String n = classes.get(t);
        if (n == null) return 0;
        if (n.equals("ACAD_TABLE") && ver < R2010) return 1;
        if (n.equals("ARC_DIMENSION") || n.equals("LARGE_RADIAL_DIMENSION")) return 2;
        if (n.equals("MULTILEADER")) return 3;
        return 0;
    }

    private boolean wanted(int t) {
        if (t >= 500) return classKind(t) != 0;
        return t == 1 || t == 2 || t == 7 || t == 8 || t == 10 || t == 11 || t == 15 || t == 16
                || (t >= 17 && t <= 27) || t == 31 || t == 32 || t == 35 || t == 36 || t == 44 || t == 45
                || t == 77 || t == 78 || t == 49 || t == 51;
    }

    /** Contexto de um objeto: dados, handles e strings. */
    private final class Obj {
        Bits d, hd, str;
        long handle;
        int type;

        String t() {
            if (ver >= R2007) return str != null ? str.tu() : "";
            return d.tv();
        }

        long ref() {
            long[] h = hd.h();
            int code = (int) h[0];
            long v = h[1];
            switch (code) {
                case 6:
                    return handle + 1;
                case 8:
                    return handle - 1;
                case 0xA:
                    return handle + v;
                case 0xC:
                    return handle - v;
                default:
                    return v;
            }
        }
    }

    private void parseObject(long mapHandle, int offset) {
        byte[] data = objData;
        if (offset < 0 || offset >= data.length) return;
        // tamanho (MS) e, no 2010+, tamanho do fluxo de handles (UMC)
        int p = offset;
        int size = 0;
        {
            int w = (data[p] & 255) | (data[p + 1] & 255) << 8;
            p += 2;
            if ((w & 0x8000) != 0) {
                int w2 = (data[p] & 255) | (data[p + 1] & 255) << 8;
                p += 2;
                size = (w & 0x7fff) | ((w2 & 0x7fff) << 15);
            } else size = w;
        }
        long hsize = 0;
        if (ver >= R2010) {
            long[] u = umc(data, p);
            hsize = u[0];
            p = (int) u[1];
        }
        if (size <= 0 || p + size > data.length) return;
        Obj o = new Obj();
        o.d = new Bits(data, p, size * 8L);
        o.type = ver >= R2010 ? o.d.bot() : o.d.bs();
        if (!wanted(o.type)) return;
        long bitsize;
        if (ver >= R2010) bitsize = size * 8L - hsize;
        else bitsize = o.d.rl();
        if (bitsize <= 0 || bitsize > size * 8L) bitsize = size * 8L;
        o.hd = new Bits(data, p, size * 8L);
        o.hd.pos = bitsize;
        if (ver >= R2007) o.str = stringStream(data, p, size, bitsize);
        o.handle = o.d.h()[1];
        if (o.handle == 0) o.handle = mapHandle;
        // dados estendidos (EED)
        int guard = 0;
        int sz;
        while ((sz = o.d.bs()) != 0 && guard++ < 1000) {
            o.d.h();
            o.d.pos += sz * 8L;
        }
        if (isEntity(o.type)) parseEntity(o);
        else parseTableObject(o);
    }

    private Bits stringStream(byte[] data, int base, int size, long bitsize) {
        Bits s = new Bits(data, base, size * 8L);
        long start = bitsize - 1;
        if (start < 16) return null;
        s.pos = start;
        if (s.bit() == 0) return null;
        s.pos = start - 16;
        long ds = s.rs();
        if ((ds & 0x8000) != 0) {
            s.pos = start - 32;
            long hi = s.rs();
            ds = (ds & 0x7fff) | (hi << 15);
        }
        long p = start - 16 - ds;
        if (p < 0) return null;
        Bits r = new Bits(data, base, start);
        r.pos = p;
        return r;
    }

    // ------------------------------------------------------------------ objetos de tabela

    private void parseTableObject(Obj o) {
        Bits d = o.d;
        d.bl(); // reatores
        if (ver >= R2004) d.bit();
        if (ver >= R2013) d.bit();
        if (o.type == 49) {
            Cad.Block b = new Cad.Block();
            b.handle = o.handle;
            b.name = o.t();
            if (ver <= R2004) {
                d.bit();
                d.bs();
                d.bit();
            } else d.bs();
            d.bit(); // anônimo
            d.bit(); // tem atributos
            boolean xref = d.bit() == 1;
            boolean overlay = d.bit() == 1;
            b.xref = xref || overlay;
            d.bit(); // carregado
            if (ver >= R2004) d.bl();
            double[] base = d.bd3();
            b.bx = base[0];
            b.by = base[1];
            cad.blocks.put(b.handle, b);
            cad.blocksByName.put(b.name.toUpperCase(), b);
        } else if (o.type == 51) {
            Cad.Layer l = new Cad.Layer();
            l.name = o.t();
            if (ver <= R2004) {
                d.bit();
                d.bs();
                d.bit();
            } else d.bs();
            int flags = d.bs();
            l.frozen = (flags & 1) != 0;
            l.on = (flags & 2) == 0;
            // cor (CMC)
            int idx = d.bs();
            l.color = idx;
            if (ver >= R2004) {
                long rgb = d.bl();
                int fl = d.rc();
                if ((fl & 1) != 0) o.t();
                if ((fl & 2) != 0) o.t();
                int method = (int) ((rgb >>> 24) & 0xff);
                if (method == 0xC2) l.rgb = 0xFF000000 | (int) (rgb & 0xFFFFFF);
                else if (method == 0xC3) l.color = (int) (rgb & 0xff);
            }
            if (l.color < 0) {
                l.on = false;
                l.color = -l.color;
            }
            cad.layers.put(o.handle, l);
            cad.layersByName.put(l.name.toUpperCase(), l);
        }
    }

    // ------------------------------------------------------------------ entidades

    private void parseEntity(Obj o) {
        Bits d = o.d;
        if (d.bit() == 1) { // pré-visualização gráfica
            long n = ver >= R2010 ? d.bll() : d.rl();
            d.pos += n * 8;
        }
        int entmode = d.bb();
        long numReactors = d.bl();
        boolean xdicMissing = false, nolinks = true;
        if (ver >= R2004) xdicMissing = d.bit() == 1;
        if (ver < R2004) nolinks = d.bit() == 1;
        if (ver >= R2013) d.bit();
        int color, rgb = 0;
        boolean colorHandle = false;
        if (ver >= R2004) {
            int raw = d.bs();
            int flags = raw >> 8;
            color = raw & 0x1ff;
            if ((flags & 0x20) != 0) d.bl();
            if ((flags & 0x40) != 0) colorHandle = true;
            else if ((flags & 0x80) != 0) {
                long v = d.bl();
                int method = (int) ((v >>> 24) & 0xff);
                if (method == 0xC2 || method == 0) rgb = 0xFF000000 | (int) (v & 0xFFFFFF);
                else if (method == 0xC3) color = (int) (v & 0xff);
                else if (method == 0xC0) color = 256;
                else if (method == 0xC1) color = 0;
            }
            if ((flags & 0x41) == 0x41) o.t();
            if ((flags & 0x42) == 0x42) o.t();
        } else {
            color = d.bs();
        }
        d.bd(); // escala do tipo de linha
        int ltFlags = d.bb();
        int psFlags = d.bb();
        int matFlags = 0, shadow = 0, vs = 0;
        if (ver >= R2007) {
            matFlags = d.bb();
            shadow = d.rc();
        }
        if (ver >= R2010) {
            vs += d.bit();
            vs += d.bit();
            vs += d.bit();
        }
        int invisible = d.bs();
        d.rc(); // espessura da linha

        // ---- handles comuns
        Bits h = o.hd;
        long owner = 0, layer = 0, next = 0;
        if (colorHandle) o.ref();
        if (entmode == 0) owner = o.ref();
        for (long i = 0; i < numReactors && i < 10000; i++) o.ref();
        if (!xdicMissing) o.ref();
        if (ver < R2004 && !nolinks) {
            o.ref();
            next = o.ref();
        }
        layer = o.ref();
        if (ltFlags == 3) o.ref();
        if (ver >= R2007) {
            if (matFlags == 3) o.ref();
            if (shadow == 3) o.ref();
        }
        if (psFlags == 3) o.ref();
        for (int i = 0; i < vs; i++) o.ref();
        if (nolinks && ver < R2004) next = o.handle + 1;

        Cad.Ent e = entity(o);
        if (e == null) return;
        e.handle = o.handle;
        e.entmode = entmode;
        e.owner = owner;
        e.layer = layer;
        e.next = next;
        e.color = color;
        if (rgb != 0) {
            e.color = -1;
            e.rgb = rgb;
        }
        e.invisible = (invisible & 1) != 0;
        cad.add(e);
    }

    private static void ocs(Cad.Ent e, double[] n) {
        if (n == null) return;
        e.nx = n[0];
        e.ny = n[1];
        e.nz = n[2];
    }

    private Cad.Ent entity(Obj o) {
        Bits d = o.d;
        int type = o.type;
        if (type >= 500) {
            int k = classKind(type);
            if (k == 3) return mleader(o);
            type = k == 1 ? 7 : 20;
        }
        switch (type) {
            case 1:
            case 2:
                return text(o);
            case 7:
            case 8: {
                Cad.Insert in = new Cad.Insert();
                double[] p = d.bd3();
                in.x = p[0];
                in.y = p[1];
                int sf = d.bb();
                if (sf == 3) {
                    in.sx = in.sy = 1;
                } else if (sf == 1) {
                    in.sx = 1;
                    in.sy = d.dd(1.0);
                    d.dd(1.0);
                } else if (sf == 2) {
                    in.sx = in.sy = d.rd();
                } else {
                    in.sx = d.rd();
                    in.sy = d.dd(in.sx);
                    d.dd(in.sx);
                }
                in.rot = d.bd();
                ocs(in, d.bd3());
                in.hasAttribs = d.bit() == 1;
                long owned = 0;
                if (ver >= R2004 && in.hasAttribs) owned = d.bl();
                if (o.type == 8) {
                    in.cols = Math.max(1, d.bs());
                    in.rows = Math.max(1, d.bs());
                    in.colSp = d.bd();
                    in.rowSp = d.bd();
                }
                in.block = o.ref();
                if (in.hasAttribs) {
                    if (ver < R2004) {
                        in.attribHandles.add(o.ref());
                        in.attribHandles.add(o.ref());
                    } else {
                        for (long i = 0; i < owned && i < 10000; i++) in.attribHandles.add(o.ref());
                    }
                }
                return in;
            }
            case 10: { // vértice 2D
                Cad.Poly v = new Cad.Poly();
                d.rc();
                double[] p = d.bd3();
                double sw = d.bd();
                double ew = sw < 0 ? -sw : d.bd();
                double bulge = d.bd();
                v.xy = new double[]{p[0], p[1]};
                v.bulge = new double[]{bulge};
                v.width = Math.max(Math.abs(sw), ew);
                return v;
            }
            case 11: { // vértice 3D
                Cad.Poly v = new Cad.Poly();
                d.rc();
                double[] p = d.bd3();
                v.xy = new double[]{p[0], p[1]};
                v.wcs = true;
                return v;
            }
            case 15: { // polilinha 2D
                Cad.Poly pl = new Cad.Poly();
                int flag = d.bs();
                d.bs();
                double sw = d.bd(), ew = d.bd();
                d.bt();
                d.bd();
                ocs(pl, d.be());
                pl.closed = (flag & 1) != 0;
                pl.width = Math.max(sw, ew);
                pl.bulge = new double[0];
                vertexLinks(o, pl);
                return pl;
            }
            case 16: { // polilinha 3D
                Cad.Poly pl = new Cad.Poly();
                d.rc();
                int flag = d.rc();
                pl.closed = (flag & 1) != 0;
                pl.wcs = true;
                vertexLinks(o, pl);
                return pl;
            }
            case 17: {
                Cad.Arc a = new Cad.Arc();
                double[] c = d.bd3();
                a.cx = c[0];
                a.cy = c[1];
                a.r = d.bd();
                d.bt();
                ocs(a, d.be());
                a.a0 = d.bd();
                a.a1 = d.bd();
                return a;
            }
            case 18: {
                Cad.Circle c = new Cad.Circle();
                double[] p = d.bd3();
                c.cx = p[0];
                c.cy = p[1];
                c.r = d.bd();
                d.bt();
                ocs(c, d.be());
                return c;
            }
            case 19: {
                Cad.Line l = new Cad.Line();
                boolean zZero = d.bit() == 1;
                l.x1 = d.rd();
                l.x2 = d.dd(l.x1);
                l.y1 = d.rd();
                l.y2 = d.dd(l.y1);
                if (!zZero) {
                    double z = d.rd();
                    d.dd(z);
                }
                return l;
            }
            case 20:
            case 21:
            case 22:
            case 23:
            case 24:
            case 25:
            case 26: { // cotas: desenhadas pelo bloco anônimo
                Cad.Insert in = new Cad.Insert();
                in.dimension = true;
                o.ref(); // estilo de cota
                in.block = o.ref();
                return in;
            }
            case 27: {
                Cad.Point pt = new Cad.Point();
                pt.x = d.bd();
                pt.y = d.bd();
                return pt;
            }
            case 31:
            case 32: {
                Cad.Solid s = new Cad.Solid();
                d.bt();
                d.bd();
                for (int i = 0; i < 8; i++) s.xy[i] = d.rd();
                ocs(s, d.be());
                return s;
            }
            case 35: {
                Cad.Ellipse el = new Cad.Ellipse();
                double[] c = d.bd3(), m = d.bd3();
                d.bd3();
                el.cx = c[0];
                el.cy = c[1];
                el.mx = m[0];
                el.my = m[1];
                el.ratio = d.bd();
                el.t0 = d.bd();
                el.t1 = d.bd();
                return el;
            }
            case 36:
                return spline(o);
            case 44:
                return mtext(o);
            case 45: {
                Cad.Poly pl = new Cad.Poly();
                d.bit();
                d.bs();
                d.bs();
                long n = d.bl();
                if (n > 100000) return null;
                pl.xy = new double[(int) n * 2];
                for (int i = 0; i < n; i++) {
                    double[] p = d.bd3();
                    pl.xy[i * 2] = p[0];
                    pl.xy[i * 2 + 1] = p[1];
                }
                pl.wcs = true;
                return pl;
            }
            case 77:
                return lwpoly(o);
            case 78:
                return hatch(o);
            default:
                return null;
        }
    }

    /** MULTILEADER: linhas de chamada, seta e texto. */
    private Cad.Ent mleader(Obj o) {
        Bits d = o.d;
        Cad.Multi mu = new Cad.Multi();
        if (ver >= R2010) d.bs();
        long nl = d.bl();
        if (nl > 5000) return null;
        List<double[]> lines = new ArrayList<double[]>();
        List<double[]> doglegs = new ArrayList<double[]>();
        double arrow = 0;
        for (int i = 0; i < nl; i++) {
            boolean hasLast = d.bit() == 1, hasDog = d.bit() == 1;
            double[] last = hasLast ? d.bd3() : null;
            double[] dog = hasDog ? d.bd3() : null;
            long nb = d.bl();
            for (long k = 0; k < nb && k < 5000; k++) {
                d.bd3();
                d.bd3();
            }
            d.bl();
            double dogLen = d.bd();
            if (last != null && dog != null && dogLen != 0) {
                doglegs.add(new double[]{last[0], last[1], last[0] + dog[0] * dogLen, last[1] + dog[1] * dogLen});
            }
            long nlines = d.bl();
            for (long k = 0; k < nlines && k < 5000; k++) {
                long np = d.bl();
                if (np > 10000) return null;
                double[] xy = new double[(int) np * 2 + (last != null ? 2 : 0)];
                for (int q = 0; q < np; q++) {
                    double[] p = d.bd3();
                    xy[q * 2] = p[0];
                    xy[q * 2 + 1] = p[1];
                }
                if (last != null) {
                    xy[(int) np * 2] = last[0];
                    xy[(int) np * 2 + 1] = last[1];
                }
                long nbr = d.bl();
                for (long q = 0; q < nbr && q < 5000; q++) {
                    d.bd3();
                    d.bd3();
                }
                d.bl();
                if (ver >= R2010) {
                    d.bs();
                    cmc(o);
                    d.bl();
                    double as = d.bd();
                    if (as > 0) arrow = as;
                    d.bl();
                }
                lines.add(xy);
            }
            if (ver >= R2010) d.bs();
        }
        // contexto
        d.bd();
        d.bd3();
        double textH = d.bd();
        double ctxArrow = d.bd();
        if (arrow == 0) arrow = ctxArrow;
        d.bd();
        d.bs();
        d.bs();
        d.bs();
        d.bs();
        boolean hasText = d.bit() == 1;
        Cad.Text t = null;
        if (hasText) {
            t = new Cad.Text();
            t.mtext = true;
            t.text = Cad.plain(o.t(), true);
            d.bd3();
            double[] loc = d.bd3();
            double[] dir = d.bd3();
            d.bd();
            t.rectW = d.bd();
            d.bd();
            d.bd();
            d.bs();
            cmc(o);
            int align = d.bs();
            t.x = loc[0];
            t.y = loc[1];
            t.rot = Math.atan2(dir[1], dir[0]);
            t.h = textH > 0 ? textH : 2.5;
            t.attach = align == 2 ? 2 : align == 3 ? 3 : 1;
        }
        for (double[] xy : lines) {
            if (xy.length < 4) continue;
            Cad.Poly pl = new Cad.Poly();
            pl.wcs = true;
            pl.xy = xy;
            mu.parts.add(pl);
            if (arrow > 0) {
                double dx = xy[2] - xy[0], dy = xy[3] - xy[1], len = Math.hypot(dx, dy);
                if (len > 1e-9) {
                    dx /= len;
                    dy /= len;
                    double bx = xy[0] + dx * arrow, by = xy[1] + dy * arrow, w = arrow / 6;
                    Cad.Solid ar = new Cad.Solid();
                    ar.xy = new double[]{xy[0], xy[1], bx - dy * w, by + dx * w, bx + dy * w, by - dx * w, bx + dy * w, by - dx * w};
                    mu.parts.add(ar);
                }
            }
        }
        for (double[] dl : doglegs) {
            Cad.Line l = new Cad.Line();
            l.x1 = dl[0];
            l.y1 = dl[1];
            l.x2 = dl[2];
            l.y2 = dl[3];
            mu.parts.add(l);
        }
        if (t != null && t.text.trim().length() > 0) mu.parts.add(t);
        return mu.parts.isEmpty() ? null : mu;
    }

    /** Cor completa (CMC) das versões 2004+: índice, RGB, flags e nomes. */
    private void cmc(Obj o) {
        Bits d = o.d;
        d.bs();
        if (ver >= R2004) {
            d.bl();
            int fl = d.rc();
            if ((fl & 1) != 0) o.t();
            if ((fl & 2) != 0) o.t();
        }
    }

    private void vertexLinks(Obj o, Cad.Poly pl) {
        // vértices: entidades próprias (owner = polilinha); a ordem vem do mapa de objetos
        if (ver >= R2004) o.d.bl();
    }

    private Cad.Text text(Obj o) {
        Bits d = o.d;
        Cad.Text t = new Cad.Text();
        int df = d.rc();
        if ((df & 1) == 0) d.rd();
        t.x = d.rd();
        t.y = d.rd();
        t.ax = t.x;
        t.ay = t.y;
        if ((df & 2) == 0) {
            t.ax = d.dd(t.x);
            t.ay = d.dd(t.y);
        }
        ocs(t, d.be());
        d.bt();
        if ((df & 4) == 0) d.rd();
        if ((df & 8) == 0) t.rot = d.rd();
        t.h = d.rd();
        if ((df & 0x10) == 0) t.wf = d.rd();
        t.text = Cad.plain(o.t(), false);
        if ((df & 0x20) == 0) d.bs();
        if ((df & 0x40) == 0) t.ha = d.bs();
        if ((df & 0x80) == 0) t.va = d.bs();
        if (o.type == 2) {
            // atributo: tag e flags (1 = invisível)
            try {
                if (ver >= R2010) d.rc();
                boolean multi = false;
                if (ver >= R2018) multi = d.rc() > 1;
                if (!multi) {
                    o.t();
                    d.bs();
                    int fl = d.rc();
                    if ((fl & 1) != 0) return null;
                }
            } catch (RuntimeException ignored) {
            }
        }
        return t;
    }

    private Cad.Text mtext(Obj o) {
        Bits d = o.d;
        Cad.Text t = new Cad.Text();
        t.mtext = true;
        double[] p = d.bd3();
        t.x = p[0];
        t.y = p[1];
        d.bd3(); // extrusão
        double[] xd = d.bd3();
        t.rot = Math.atan2(xd[1], xd[0]);
        t.rectW = d.bd();
        if (ver >= R2007) d.bd();
        t.h = d.bd();
        t.attach = d.bs();
        d.bs();
        d.bd();
        d.bd();
        t.text = Cad.plain(o.t(), true);
        return t;
    }

    private Cad.Poly lwpoly(Obj o) {
        Bits d = o.d;
        Cad.Poly pl = new Cad.Poly();
        int flag = d.bs();
        if ((flag & 4) != 0) pl.width = d.bd();
        if ((flag & 8) != 0) d.bd();
        if ((flag & 2) != 0) d.bd();
        if ((flag & 1) != 0) ocs(pl, d.bd3());
        long n = d.bl();
        if (n < 0 || n > 200000) return null;
        long nb = (flag & 16) != 0 ? d.bl() : 0;
        long nid = 0;
        if (ver >= R2010 && (flag & 1024) != 0) nid = d.bl();
        long nw = (flag & 32) != 0 ? d.bl() : 0;
        pl.closed = (flag & 512) != 0;
        pl.xy = new double[(int) n * 2];
        for (int i = 0; i < n; i++) {
            if (i == 0) {
                pl.xy[0] = d.rd();
                pl.xy[1] = d.rd();
            } else {
                pl.xy[i * 2] = d.dd(pl.xy[i * 2 - 2]);
                pl.xy[i * 2 + 1] = d.dd(pl.xy[i * 2 - 1]);
            }
        }
        if (nb > 0 && nb <= 200000) {
            pl.bulge = new double[(int) n];
            for (int i = 0; i < nb; i++) {
                double b = d.bd();
                if (i < n) pl.bulge[i] = b;
            }
        }
        for (long i = 0; i < nid; i++) d.bl();
        for (long i = 0; i < nw && i < 200000; i++) {
            double a = d.bd(), b = d.bd();
            pl.width = Math.max(pl.width, Math.max(a, b));
        }
        return pl;
    }

    private Cad.Poly spline(Obj o) {
        Bits d = o.d;
        int scenario = (int) d.bl();
        if (ver >= R2013) {
            long sf = d.bl();
            long kp = d.bl();
            if ((sf & 1) != 0) scenario = 2;
            if (kp == 15) scenario = 1;
        }
        int degree = (int) d.bl();
        Cad.Poly pl = new Cad.Poly();
        pl.wcs = true;
        if ((scenario & 1) != 0) {
            boolean rational = d.bit() == 1;
            boolean closed = d.bit() == 1;
            d.bit();
            d.bd();
            d.bd();
            long nk = d.bl(), nc = d.bl();
            boolean weighted = d.bit() == 1;
            if (nk > 100000 || nc > 100000) return null;
            double[] knots = new double[(int) nk];
            for (int i = 0; i < nk; i++) knots[i] = d.bd();
            double[] cx = new double[(int) nc], cy = new double[(int) nc], w = new double[(int) nc];
            for (int i = 0; i < nc; i++) {
                double[] p = d.bd3();
                cx[i] = p[0];
                cy[i] = p[1];
                w[i] = weighted ? d.bd() : 1;
            }
            pl.xy = Curves.bspline(degree, knots, cx, cy, rational || weighted ? w : null);
            pl.closed = closed;
        } else {
            d.bd();
            d.bd3();
            d.bd3();
            long nf = d.bl();
            if (nf > 100000) return null;
            double[] xy = new double[(int) nf * 2];
            for (int i = 0; i < nf; i++) {
                double[] p = d.bd3();
                xy[i * 2] = p[0];
                xy[i * 2 + 1] = p[1];
            }
            pl.xy = Curves.catmull(xy);
        }
        return pl;
    }

    private Cad.Hatch hatch(Obj o) {
        Bits d = o.d;
        Cad.Hatch ht = new Cad.Hatch();
        if (ver >= R2004) {
            long grad = d.bl();
            d.bl();
            d.bd();
            d.bd();
            d.bl();
            d.bd();
            long nColors = d.bl();
            if (nColors > 1000) return null;
            for (long i = 0; i < nColors; i++) {
                d.bd();
                d.bs();
                d.bl();
                int fl = d.rc();
                if ((fl & 1) != 0) o.t();
                if ((fl & 2) != 0) o.t();
            }
            o.t(); // nome do gradiente
            if (grad != 0) ht.solid = true;
        }
        d.bd(); // elevação
        ocs(ht, d.bd3());
        o.t(); // nome do padrão
        boolean solid = d.bit() == 1;
        ht.solid = ht.solid || solid;
        d.bit();
        long np = d.bl();
        if (np > 10000) return null;
        boolean derived = false;
        for (int i = 0; i < np; i++) {
            long flag = d.bl();
            if ((flag & 4) != 0) derived = true;
            List<Double> pts = new ArrayList<Double>();
            if ((flag & 2) == 0) {
                long ns = d.bl();
                if (ns > 10000) return null;
                for (int s = 0; s < ns; s++) {
                    int type = d.rc();
                    if (type == 1) {
                        double x1 = d.rd(), y1 = d.rd(), x2 = d.rd(), y2 = d.rd();
                        addPt(pts, x1, y1);
                        addPt(pts, x2, y2);
                    } else if (type == 2) {
                        double cx = d.rd(), cy = d.rd(), r = d.bd(), a0 = d.bd(), a1 = d.bd();
                        boolean ccw = d.bit() == 1;
                        Curves.arcPoints(pts, cx, cy, r, r, 0, a0, a1, ccw);
                    } else if (type == 3) {
                        double cx = d.rd(), cy = d.rd(), ex = d.rd(), ey = d.rd(), ratio = d.bd(), a0 = d.bd(), a1 = d.bd();
                        boolean ccw = d.bit() == 1;
                        double r = Math.hypot(ex, ey);
                        Curves.arcPoints(pts, cx, cy, r, r * ratio, Math.atan2(ey, ex), a0, a1, ccw);
                    } else if (type == 4) {
                        int deg = (int) d.bl();
                        boolean rational = d.bit() == 1;
                        d.bit();
                        long nk = d.bl(), nc = d.bl();
                        if (nk > 10000 || nc > 10000) return null;
                        double[] knots = new double[(int) nk];
                        for (int k = 0; k < nk; k++) knots[k] = d.bd();
                        double[] cx = new double[(int) nc], cy = new double[(int) nc], w = new double[(int) nc];
                        for (int k = 0; k < nc; k++) {
                            cx[k] = d.rd();
                            cy[k] = d.rd();
                            w[k] = rational ? d.bd() : 1;
                        }
                        if (ver >= R2013) {
                            long nf = d.bl();
                            for (long k = 0; k < nf && k < 100000; k++) {
                                d.rd();
                                d.rd();
                            }
                        }
                        double[] xy = Curves.bspline(deg, knots, cx, cy, rational ? w : null);
                        for (int k = 0; k + 1 < xy.length; k += 2) addPt(pts, xy[k], xy[k + 1]);
                    } else return null;
                }
            } else {
                boolean bulges = d.bit() == 1;
                d.bit();
                long nv = d.bl();
                if (nv > 100000) return null;
                double[] xy = new double[(int) nv * 2], bl = new double[(int) nv];
                for (int k = 0; k < nv; k++) {
                    xy[k * 2] = d.rd();
                    xy[k * 2 + 1] = d.rd();
                    if (bulges) bl[k] = d.bd();
                }
                double[] f = Curves.bulgePoly(xy, bulges ? bl : null, true);
                for (int k = 0; k + 1 < f.length; k += 2) addPt(pts, f[k], f[k + 1]);
            }
            long nb = d.bl();
            for (long k = 0; k < nb && k < 10000; k++) o.ref();
            double[] loop = new double[pts.size()];
            for (int k = 0; k < loop.length; k++) loop[k] = pts.get(k);
            if (loop.length >= 6) ht.loops.add(loop);
        }
        d.bs();
        d.bs();
        if (!solid) {
            d.bd();
            d.bd();
            d.bit();
            int nl = d.bs();
            for (int i = 0; i < nl && i < 1000; i++) {
                double ang = d.bd(), x0 = d.bd(), y0 = d.bd(), dx = d.bd(), dy = d.bd();
                int nd = d.bs();
                double[] line = new double[5 + Math.min(nd, 64)];
                line[0] = ang;
                line[1] = x0;
                line[2] = y0;
                line[3] = dx;
                line[4] = dy;
                for (int k = 0; k < nd; k++) {
                    double v = d.bd();
                    if (k < 64) line[5 + k] = v;
                }
                ht.pattern.add(line);
            }
        }
        return ht;
    }

    private static void addPt(List<Double> pts, double x, double y) {
        int n = pts.size();
        if (n >= 2 && Math.abs(pts.get(n - 2) - x) < 1e-9 && Math.abs(pts.get(n - 1) - y) < 1e-9) return;
        pts.add(x);
        pts.add(y);
    }

    // ================================================================== montagem

    private void finish() {
        // entidades dos blocos (owner = handle do BLOCK_HEADER)
        for (Cad.Block b : cad.blocks.values()) {
            List<Cad.Ent> l = cad.owned.get(b.handle);
            if (l != null) b.ents.addAll(l);
            String n = b.name.toUpperCase();
            if (l != null && n.equals("*MODEL_SPACE")) cad.model.addAll(l);
            if (l != null && n.startsWith("*PAPER_SPACE")) cad.paper.addAll(l);
        }
        // vértices das polilinhas e atributos dos INSERTs
        resolveOwned(cad.model);
        resolveOwned(cad.paper);
        for (Cad.Block b : cad.blocks.values()) resolveOwned(b.ents);
    }

    private void resolveOwned(List<Cad.Ent> list) {
        for (Cad.Ent e : list) {
            List<Cad.Ent> kids = cad.owned.get(e.handle);
            if (kids == null) continue;
            if (e instanceof Cad.Poly) {
                Cad.Poly pl = (Cad.Poly) e;
                int n = 0;
                for (Cad.Ent k : kids) if (k instanceof Cad.Poly) n++;
                double[] xy = new double[n * 2], bl = new double[n];
                int i = 0;
                boolean anyBulge = false;
                for (Cad.Ent k : kids) {
                    if (!(k instanceof Cad.Poly)) continue;
                    Cad.Poly v = (Cad.Poly) k;
                    xy[i * 2] = v.xy[0];
                    xy[i * 2 + 1] = v.xy[1];
                    if (v.bulge != null && v.bulge.length > 0) {
                        bl[i] = v.bulge[0];
                        if (bl[i] != 0) anyBulge = true;
                    }
                    i++;
                }
                pl.xy = xy;
                pl.bulge = anyBulge ? bl : null;
            } else if (e instanceof Cad.Insert) {
                for (Cad.Ent k : kids) if (k instanceof Cad.Text) ((Cad.Insert) e).attribs.add(k);
            }
        }
    }
}
