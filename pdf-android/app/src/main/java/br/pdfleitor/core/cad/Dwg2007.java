package br.pdfleitor.core.cad;

import java.util.HashMap;
import java.util.Map;

/**
 * Contêiner do DWG 2007 (AC1021): páginas intercaladas em blocos de 255 bytes
 * (codificação Reed-Solomon, usada aqui só para desintercalar) e compressão
 * LZ própria desta versão.
 */
final class Dwg2007 {

    private Dwg2007() {
    }

    private static long le64(byte[] d, int i) {
        long v = 0;
        for (int k = 7; k >= 0; k--) v = (v << 8) | (d[i + k] & 255);
        return v;
    }

    /** Desintercala blockCount blocos de dataSize bytes. */
    private static byte[] deinterleave(byte[] src, int off, int blockCount, int dataSize) {
        byte[] out = new byte[blockCount * dataSize];
        for (int i = 0; i < blockCount; i++) {
            for (int j = 0; j < dataSize; j++) {
                int s = off + i + j * blockCount;
                out[i * dataSize + j] = s < src.length ? src[s] : 0;
            }
        }
        return out;
    }

    static Map<String, byte[]> sections(byte[] f) throws Exception {
        // ---- cabeçalho (0x3d8 bytes em 0x80, 3 blocos de 239)
        byte[] pe = deinterleave(f, 0x80, 3, 239);
        int comprLen = (pe[24] & 255) | (pe[25] & 255) << 8 | (pe[26] & 255) << 16 | (pe[27] & 255) << 24;
        byte[] hdr = new byte[0x110];
        if (comprLen > 0) {
            byte[] h = decompress(pe, 32, Math.min(comprLen, pe.length - 32), hdr.length);
            System.arraycopy(h, 0, hdr, 0, hdr.length);
        } else System.arraycopy(pe, 32, hdr, 0, hdr.length);
        long[] H = new long[34];
        for (int i = 0; i < 34; i++) H[i] = le64(hdr, i * 8);
        long pagesMapCorrection = H[3], pagesMapOffset = H[7], pagesMapComp = H[10], pagesMapUncomp = H[11];
        long sectionsMapComp = H[22], sectionsMapId = H[24], sectionsMapUncomp = H[25], sectionsMapCorrection = H[27];
        // ---- mapa de páginas
        long pmAt = 0x480 + pagesMapOffset;
        if (pmAt <= 0 || pmAt >= f.length) throw new Exception("Mapa de páginas do DWG 2007 inválido.");
        byte[] pm = systemPage(f, (int) pmAt, pagesMapComp, pagesMapUncomp, pagesMapCorrection);
        Map<Long, long[]> pages = new HashMap<Long, long[]>(); // id → {offset, size}
        long offset = 0x480;
        for (int i = 0; i + 16 <= pm.length && i < pagesMapUncomp; i += 16) {
            long size = le64(pm, i), id = le64(pm, i + 8);
            pages.put(id, new long[]{offset, size});
            offset += size;
        }
        long[] smPage = pages.get(sectionsMapId);
        if (smPage == null) throw new Exception("Mapa de seções do DWG 2007 não encontrado.");
        byte[] sm = systemPage(f, (int) smPage[0], sectionsMapComp, sectionsMapUncomp, sectionsMapCorrection);
        // ---- seções
        Map<String, byte[]> out = new HashMap<String, byte[]>();
        int p = 0;
        while (p + 64 <= sm.length && p < sectionsMapUncomp) {
            long dataSize = le64(sm, p), nameLen = le64(sm, p + 32), numPages = le64(sm, p + 56);
            p += 64;
            if (nameLen < 0 || nameLen >= 48 || dataSize < 0 || dataSize > 0x40000000L) break;
            if (p >= sm.length) break;
            int nl = (int) nameLen;
            if ((nl & 1) != 0) nl++;
            StringBuilder name = new StringBuilder();
            for (int k = 0; k + 1 < nl && p + k + 1 < sm.length; k += 2) {
                char ch = (char) ((sm[p + k] & 255) | (sm[p + k + 1] & 255) << 8);
                if (ch != 0) name.append(ch);
            }
            p += nl;
            if (numPages <= 0 || numPages > 0xf0000) continue;
            String nm = name.toString();
            boolean wanted = nm.equals("AcDb:AcDbObjects") || nm.equals("AcDb:Handles") || nm.equals("AcDb:Classes");
            byte[] buf = wanted ? new byte[(int) dataSize] : null;
            for (int i = 0; i < numPages && p + 56 <= sm.length; i++) {
                long pOff = le64(sm, p), pId = le64(sm, p + 16), unc = le64(sm, p + 24), comp = le64(sm, p + 32);
                p += 56;
                if (buf == null) continue;
                long[] pg = pages.get(pId);
                if (pg == null || pOff < 0 || pOff + unc > buf.length) continue;
                int at = (int) pg[0];
                if (comp != unc) {
                    long pesize = (comp + 7) & ~7L;
                    int blocks = (int) ((pesize + 250) / 251);
                    byte[] ped = deinterleave(f, at, blocks, 251);
                    byte[] dec = decompress(ped, 0, (int) Math.min(ped.length, comp), (int) unc);
                    System.arraycopy(dec, 0, buf, (int) pOff, (int) Math.min(unc, dec.length));
                } else {
                    System.arraycopy(f, at, buf, (int) pOff, (int) Math.min(unc, f.length - at));
                }
            }
            if (buf != null) out.put(nm, buf);
        }
        return out;
    }

    private static byte[] systemPage(byte[] f, int at, long comp, long uncomp, long repeat) throws Exception {
        if (repeat <= 0 || comp <= 0 || uncomp <= 0 || uncomp > 0x10000000L) throw new Exception("Página de sistema inválida.");
        long pesize = ((comp + 7) & ~7L) * repeat;
        int blocks = (int) ((pesize + 238) / 239);
        byte[] ped = deinterleave(f, at, blocks, 239);
        if (comp < uncomp) return decompress(ped, 0, (int) Math.min(ped.length, comp), (int) uncomp);
        byte[] r = new byte[(int) uncomp];
        System.arraycopy(ped, 0, r, 0, Math.min(r.length, ped.length));
        return r;
    }

    // ================================================================== descompressão 2007

    private static int s, d;

    static synchronized byte[] decompress(byte[] src, int start, int srcSize, int dstSize) {
        byte[] dst = new byte[dstSize];
        int end = Math.min(src.length, start + srcSize);
        s = start;
        d = 0;
        int length = 0;
        int[] st = new int[3]; // opcode, offset, length
        try {
            int opcode = src[s++] & 255;
            if ((opcode & 0xf0) == 0x20) {
                s += 2;
                length = src[s++] & 7;
                if (length == 0) return dst;
            }
            while (s < end) {
                if (length == 0) length = literalLength(src, opcode);
                if (d + length > dst.length || s + length > src.length) break;
                copyCompressed(dst, src, length);
                d += length;
                s += length;
                length = 0;
                if (s >= end) break;
                st[0] = src[s++] & 255;
                instructions(src, st);
                opcode = st[0];
                while (true) {
                    int off = st[1], len = st[2];
                    if (d + len > dst.length || off > d) return dst;
                    for (int i = 0; i < len; i++) dst[d + i] = dst[d + i - off];
                    d += len;
                    length = opcode & 7;
                    if (length != 0 || s >= end) break;
                    opcode = src[s++] & 255;
                    if ((opcode >> 4) == 0) break;
                    if ((opcode >> 4) == 0x0f) opcode &= 0xf;
                    st[0] = opcode;
                    instructions(src, st);
                    opcode = st[0];
                }
            }
        } catch (ArrayIndexOutOfBoundsException ignored) {
        }
        return dst;
    }

    private static int literalLength(byte[] src, int opcode) {
        int length = opcode + 8;
        if (length == 0x17) {
            int n = src[s++] & 255;
            length += n;
            if (n == 0xff) {
                do {
                    n = (src[s] & 255) | (src[s + 1] & 255) << 8;
                    s += 2;
                    length += n;
                } while (n == 0xffff);
            }
        }
        return length;
    }

    /** st = {opcode, offset, length}. */
    private static void instructions(byte[] src, int[] st) {
        int opcode = st[0], offset, length;
        switch (opcode >> 4) {
            case 0:
                length = (opcode & 0xf) + 0x13;
                offset = src[s++] & 255;
                opcode = src[s++] & 255;
                length = ((opcode >> 3) & 0x10) + length;
                offset = ((opcode & 0x78) << 5) + 1 + offset;
                break;
            case 1:
                length = (opcode & 0xf) + 3;
                offset = src[s++] & 255;
                opcode = src[s++] & 255;
                offset = ((opcode & 0xf8) << 5) + 1 + offset;
                break;
            case 2:
                offset = src[s++] & 255;
                offset = ((src[s++] & 255) << 8) | offset;
                length = opcode & 7;
                if ((opcode & 8) == 0) {
                    opcode = src[s++] & 255;
                    length = (opcode & 0xf8) + length;
                } else {
                    offset++;
                    length = ((src[s++] & 255) << 3) + length;
                    opcode = src[s++] & 255;
                    length = (((opcode & 0xf8) << 8) + length) + 0x100;
                }
                break;
            default:
                length = opcode >> 4;
                offset = opcode & 15;
                opcode = src[s++] & 255;
                offset = (((opcode & 0xf8) << 1) + offset) + 1;
                break;
        }
        st[0] = opcode;
        st[1] = offset;
        st[2] = length;
    }

    // cópia de literais com a ordem peculiar de bytes do formato 2007
    private static void c1(byte[] dst, byte[] src, int off) {
        dst[d++] = src[s + off];
    }

    private static void c2(byte[] dst, byte[] src, int off) {
        dst[d++] = src[s + off + 1];
        dst[d++] = src[s + off];
    }

    private static void c3(byte[] dst, byte[] src, int off) {
        dst[d++] = src[s + off + 2];
        dst[d++] = src[s + off + 1];
        dst[d++] = src[s + off];
    }

    private static void cn(byte[] dst, byte[] src, int n, int off) {
        System.arraycopy(src, s + off, dst, d, n);
        d += n;
    }

    private static void c16(byte[] dst, byte[] src, int off) {
        System.arraycopy(src, s + off + 8, dst, d, 8);
        System.arraycopy(src, s + off, dst, d + 8, 8);
        d += 16;
    }

    /** Copia length bytes de literal (d e s não avançam ao final: o chamador avança). */
    private static void copyCompressed(byte[] dst, byte[] src, int length) {
        int d0 = d, s0 = s;
        while (length >= 32) {
            c16(dst, src, 16);
            c16(dst, src, 0);
            s += 32;
            length -= 32;
        }
        switch (length) {
            case 0:
                break;
            case 1:
                c1(dst, src, 0);
                break;
            case 2:
                c2(dst, src, 0);
                break;
            case 3:
                c3(dst, src, 0);
                break;
            case 4:
                cn(dst, src, 4, 0);
                break;
            case 5:
                c1(dst, src, 4);
                cn(dst, src, 4, 0);
                break;
            case 6:
                c1(dst, src, 5);
                cn(dst, src, 4, 1);
                c1(dst, src, 0);
                break;
            case 7:
                c2(dst, src, 5);
                cn(dst, src, 4, 1);
                c1(dst, src, 0);
                break;
            case 8:
                cn(dst, src, 8, 0);
                break;
            case 9:
                c1(dst, src, 8);
                cn(dst, src, 8, 0);
                break;
            case 10:
                c1(dst, src, 9);
                cn(dst, src, 8, 1);
                c1(dst, src, 0);
                break;
            case 11:
                c2(dst, src, 9);
                cn(dst, src, 8, 1);
                c1(dst, src, 0);
                break;
            case 12:
                cn(dst, src, 4, 8);
                cn(dst, src, 8, 0);
                break;
            case 13:
                c1(dst, src, 12);
                cn(dst, src, 4, 8);
                cn(dst, src, 8, 0);
                break;
            case 14:
                c1(dst, src, 13);
                cn(dst, src, 4, 9);
                cn(dst, src, 8, 1);
                c1(dst, src, 0);
                break;
            case 15:
                c2(dst, src, 13);
                cn(dst, src, 4, 9);
                cn(dst, src, 8, 1);
                c1(dst, src, 0);
                break;
            case 16:
                c16(dst, src, 0);
                break;
            case 17:
                cn(dst, src, 8, 9);
                c1(dst, src, 8);
                cn(dst, src, 8, 0);
                break;
            case 18:
                c1(dst, src, 17);
                c16(dst, src, 1);
                c1(dst, src, 0);
                break;
            case 19:
                c3(dst, src, 16);
                c16(dst, src, 0);
                break;
            case 20:
                cn(dst, src, 4, 16);
                c16(dst, src, 0);
                break;
            case 21:
                c1(dst, src, 20);
                cn(dst, src, 4, 16);
                c16(dst, src, 0);
                break;
            case 22:
                c2(dst, src, 20);
                cn(dst, src, 4, 16);
                c16(dst, src, 0);
                break;
            case 23:
                c3(dst, src, 20);
                cn(dst, src, 4, 16);
                c16(dst, src, 0);
                break;
            case 24:
                cn(dst, src, 8, 16);
                c16(dst, src, 0);
                break;
            case 25:
                cn(dst, src, 8, 17);
                c1(dst, src, 16);
                c16(dst, src, 0);
                break;
            case 26:
                c1(dst, src, 25);
                cn(dst, src, 8, 17);
                c1(dst, src, 16);
                c16(dst, src, 0);
                break;
            case 27:
                c2(dst, src, 25);
                cn(dst, src, 8, 17);
                c1(dst, src, 16);
                c16(dst, src, 0);
                break;
            case 28:
                cn(dst, src, 4, 24);
                cn(dst, src, 8, 16);
                c16(dst, src, 0);
                break;
            case 29:
                c1(dst, src, 28);
                cn(dst, src, 4, 24);
                cn(dst, src, 8, 16);
                c16(dst, src, 0);
                break;
            case 30:
                c2(dst, src, 28);
                cn(dst, src, 4, 24);
                cn(dst, src, 8, 16);
                c16(dst, src, 0);
                break;
            case 31:
                c1(dst, src, 30);
                cn(dst, src, 4, 26);
                cn(dst, src, 8, 18);
                c16(dst, src, 2);
                c2(dst, src, 0);
                break;
            default:
                break;
        }
        // o chamador avança d e s pelo total
        d = d0;
        s = s0;
    }
}
