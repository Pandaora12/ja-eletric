package br.pdfleitor.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** Leitor mínimo de contêiner OLE2 (o "envelope" dos arquivos do Office protegidos por senha). */
final class Cfb {

    private final byte[] d;
    private final int secShift, miniShift, cutoff;
    private int[] fat = new int[0], miniFat = new int[0];
    private byte[] mini = new byte[0];
    /** nome → {setor inicial, tamanho}. */
    private final Map<String, long[]> streams = new HashMap<String, long[]>();

    Cfb(byte[] data) throws IOException {
        d = data;
        if (!Format.isLegacyOffice(d) || d.length < 512) throw new IOException("Arquivo inválido.");
        try {
            secShift = u16(0x1E);
            miniShift = u16(0x20);
            if (secShift < 7 || secShift > 16 || miniShift > secShift) throw new IOException("Arquivo inválido.");
            cutoff = i32(0x38);
            int per = (1 << secShift) / 4;
            // DIFAT: lista dos setores que guardam a FAT
            int nFat = i32(0x2C);
            int[] fatSecs = new int[Math.max(0, Math.min(nFat, d.length >> secShift))];
            int n = 0;
            for (int i = 0; i < 109 && n < fatSecs.length; i++) fatSecs[n++] = i32(0x4C + i * 4);
            int dif = i32(0x44);
            for (int guard = 0; dif >= 0 && n < fatSecs.length && guard < 100000; guard++) {
                int o = offset(dif);
                for (int i = 0; i < per - 1 && n < fatSecs.length; i++) fatSecs[n++] = i32(o + i * 4);
                dif = i32(o + (per - 1) * 4);
            }
            fat = new int[n * per];
            for (int i = 0; i < n; i++) {
                int o = offset(fatSecs[i]);
                for (int k = 0; k < per; k++) fat[i * per + k] = o + k * 4 + 4 <= d.length ? i32(o + k * 4) : -1;
            }
            byte[] dir = chain(i32(0x30), -1);
            long rootStart = -2, rootSize = 0;
            for (int e = 0; e + 128 <= dir.length; e += 128) {
                int type = dir[e + 0x42] & 0xFF;
                int nameLen = Math.max(0, Math.min(64, (dir[e + 0x40] & 0xFF) | (dir[e + 0x41] & 0xFF) << 8) - 2);
                String name = new String(dir, e, nameLen, "UTF-16LE");
                long start = le32(dir, e + 0x74), size = le32(dir, e + 0x78) & 0xFFFFFFFFL;
                if (type == 5) {
                    rootStart = start;
                    rootSize = size;
                } else if (type == 2) streams.put(name, new long[]{start, size});
            }
            byte[] mf = chain(i32(0x3C), -1);
            miniFat = new int[mf.length / 4];
            for (int i = 0; i < miniFat.length; i++) miniFat[i] = le32(mf, i * 4);
            mini = chain((int) rootStart, rootSize);
        } catch (IndexOutOfBoundsException e) {
            throw new IOException("Arquivo danificado.");
        }
    }

    boolean has(String name) {
        return streams.containsKey(name);
    }

    /** Conteúdo de um stream da raiz, ou null. */
    byte[] stream(String name) throws IOException {
        long[] s = streams.get(name);
        if (s == null) return null;
        try {
            if (s[1] >= cutoff) return chain((int) s[0], s[1]);
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) s[1]);
            int sec = (int) s[0], size = 1 << miniShift;
            for (int guard = 0; sec >= 0 && out.size() < s[1] && guard < 1 << 22; guard++) {
                int o = sec << miniShift;
                if (o + size > mini.length) break;
                out.write(mini, o, size);
                sec = sec < miniFat.length ? miniFat[sec] : -2;
            }
            byte[] b = out.toByteArray();
            // alguns programas gravam streams pequenos fora do mini-stream
            if (b.length < s[1]) return chain((int) s[0], s[1]);
            return b.length > s[1] ? java.util.Arrays.copyOf(b, (int) s[1]) : b;
        } catch (IndexOutOfBoundsException e) {
            throw new IOException("Arquivo danificado.");
        }
    }

    private byte[] chain(int sec, long size) {
        int secSize = 1 << secShift;
        ByteArrayOutputStream out = new ByteArrayOutputStream(size > 0 ? (int) Math.min(size, d.length) : 4096);
        for (int guard = 0; sec >= 0 && guard <= d.length >> secShift; guard++) {
            int o = offset(sec);
            if (o >= d.length) break;
            out.write(d, o, Math.min(secSize, d.length - o));
            if (size >= 0 && out.size() >= size) break;
            sec = sec < fat.length ? fat[sec] : -2;
        }
        byte[] b = out.toByteArray();
        return size >= 0 && b.length > size ? java.util.Arrays.copyOf(b, (int) size) : b;
    }

    private int offset(int sector) {
        return (sector + 1) << secShift;
    }

    private int u16(int p) {
        return (d[p] & 0xFF) | (d[p + 1] & 0xFF) << 8;
    }

    private int i32(int p) {
        return le32(d, p);
    }

    static int le32(byte[] b, int p) {
        return (b[p] & 0xFF) | (b[p + 1] & 0xFF) << 8 | (b[p + 2] & 0xFF) << 16 | (b[p + 3] & 0xFF) << 24;
    }
}
