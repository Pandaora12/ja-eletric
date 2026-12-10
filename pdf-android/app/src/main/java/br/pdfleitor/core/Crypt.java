package br.pdfleitor.core;

import java.io.IOException;
import java.security.MessageDigest;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Primitivas usadas para abrir documentos protegidos por senha (PDF e Office). */
public final class Crypt {

    /** A senha informada não abre o documento. */
    public static final class WrongPassword extends IOException {
        public WrongPassword() {
            super("Senha incorreta.");
        }
    }

    /** O documento usa uma proteção que não é por senha (ou é desconhecida). */
    public static final class Unsupported extends IOException {
        public Unsupported(String msg) {
            super(msg);
        }
    }

    private Crypt() {
    }

    static byte[] hash(String alg, byte[]... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance(alg);
            for (byte[] p : parts) md.update(p);
            return md.digest();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] md5(byte[]... parts) {
        return hash("MD5", parts);
    }

    static byte[] rc4(byte[] key, byte[] in, int off, int len) {
        int[] s = new int[256];
        for (int i = 0; i < 256; i++) s[i] = i;
        for (int i = 0, j = 0; i < 256; i++) {
            j = (j + s[i] + (key[i % key.length] & 0xFF)) & 0xFF;
            int t = s[i];
            s[i] = s[j];
            s[j] = t;
        }
        byte[] out = new byte[len];
        for (int n = 0, i = 0, j = 0; n < len; n++) {
            i = (i + 1) & 0xFF;
            j = (j + s[i]) & 0xFF;
            int t = s[i];
            s[i] = s[j];
            s[j] = t;
            out[n] = (byte) (in[off + n] ^ s[(s[i] + s[j]) & 0xFF]);
        }
        return out;
    }

    static byte[] rc4(byte[] key, byte[] in) {
        return rc4(key, in, 0, in.length);
    }

    /** AES sem preenchimento; iv == null usa o modo ECB. */
    static byte[] aes(boolean encrypt, byte[] key, byte[] iv, byte[] in, int off, int len) throws IOException {
        try {
            Cipher c = Cipher.getInstance(iv == null ? "AES/ECB/NoPadding" : "AES/CBC/NoPadding");
            int mode = encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE;
            if (iv == null) c.init(mode, new SecretKeySpec(key, "AES"));
            else c.init(mode, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return c.doFinal(in, off, len);
        } catch (Exception e) {
            throw new IOException("Não foi possível decifrar o documento neste aparelho.");
        }
    }

    static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int o = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, o, p.length);
            o += p.length;
        }
        return out;
    }

    static byte[] sub(byte[] b, int from, int to) {
        byte[] out = new byte[Math.max(0, to - from)];
        if (from < b.length) System.arraycopy(b, from, out, 0, Math.min(out.length, b.length - from));
        return out;
    }

    static boolean startsWith(byte[] a, byte[] prefix, int n) {
        if (a.length < n || prefix.length < n) return false;
        int diff = 0;
        for (int i = 0; i < n; i++) diff |= a[i] ^ prefix[i];
        return diff == 0;
    }

    static byte[] le32(int v) {
        return new byte[]{(byte) v, (byte) (v >> 8), (byte) (v >> 16), (byte) (v >> 24)};
    }
}
