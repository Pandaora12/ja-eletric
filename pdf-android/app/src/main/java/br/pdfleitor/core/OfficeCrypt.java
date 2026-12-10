package br.pdfleitor.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Abre arquivos do Word, Excel e PowerPoint (.docx, .xlsx, .pptx) protegidos
 * por senha. Com a senha certa devolve o documento decifrado, que segue para
 * o leitor normal.
 */
public final class OfficeCrypt {

    private static final Charset UTF16 = Charset.forName("UTF-16LE");

    private OfficeCrypt() {
    }

    /** É um arquivo do Office moderno protegido por senha? */
    public static boolean isEncrypted(byte[] data) {
        if (!Format.isLegacyOffice(data)) return false;
        try {
            Cfb c = new Cfb(data);
            return c.has("EncryptionInfo") && c.has("EncryptedPackage");
        } catch (Throwable t) {
            return false;
        }
    }

    /** Devolve o documento decifrado (um .docx/.xlsx/.pptx comum). */
    public static byte[] decrypt(byte[] data, String password) throws IOException {
        Cfb c = new Cfb(data);
        byte[] info = c.stream("EncryptionInfo"), pkg = c.stream("EncryptedPackage");
        if (info == null || pkg == null || info.length < 8 || pkg.length < 8) throw new IOException("Este arquivo não está protegido por senha.");
        int major = (info[0] & 0xFF) | (info[1] & 0xFF) << 8, minor = (info[2] & 0xFF) | (info[3] & 0xFF) << 8;
        byte[] pw = (password == null ? "" : password).getBytes(UTF16);
        try {
            if (major == 4 && minor == 4) return agile(new String(info, 8, info.length - 8, Util.UTF8), pkg, pw);
            if (minor == 2 && major >= 2 && major <= 4) return standard(info, pkg, pw);
        } catch (IndexOutOfBoundsException e) {
            throw new IOException("Arquivo protegido danificado.");
        }
        throw new Crypt.Unsupported("Este arquivo usa um tipo de proteção que o app ainda não conhece.");
    }

    // ------------------------------------------------------------------ Office 2010+ ("Agile")

    private static byte[] agile(String xml, byte[] pkg, byte[] pw) throws IOException {
        String keyData = element(xml, "keyData"), ek = element(xml, "encryptedKey");
        if (keyData == null || ek == null) throw new Crypt.Unsupported("Este arquivo é protegido por certificado, não por senha.");
        String hashAlg = alg(attr(ek, "hashAlgorithm"));
        check(ek);
        check(keyData);
        byte[] salt = Base64.decode(attr(ek, "saltValue"));
        int spin = Integer.parseInt(attr(ek, "spinCount")), keyBytes = Integer.parseInt(attr(ek, "keyBits")) / 8;
        int block = Integer.parseInt(attr(ek, "blockSize")), hashSize = Integer.parseInt(attr(ek, "hashSize"));
        if (spin < 0 || spin > 10000000) throw new IOException("Arquivo protegido danificado.");
        byte[] h = Crypt.hash(hashAlg, salt, pw);
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance(hashAlg);
            byte[] cnt = new byte[4];
            for (int i = 0; i < spin; i++) {
                cnt[0] = (byte) i;
                cnt[1] = (byte) (i >> 8);
                cnt[2] = (byte) (i >> 16);
                cnt[3] = (byte) (i >> 24);
                md.update(cnt);
                md.update(h);
                h = md.digest();
            }
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e.getMessage());
        }
        byte[] iv = fit(salt, block);
        byte[] in = agileDec(Base64.decode(attr(ek, "encryptedVerifierHashInput")), key(hashAlg, h, 0xfea7d2763b4b9e79L, keyBytes), iv);
        byte[] hv = agileDec(Base64.decode(attr(ek, "encryptedVerifierHashValue")), key(hashAlg, h, 0xd7aa0f6d3061344eL, keyBytes), iv);
        byte[] expect = Crypt.hash(hashAlg, Arrays.copyOf(in, Math.min(in.length, salt.length)));
        if (!Crypt.startsWith(hv, expect, Math.min(hashSize, expect.length))) throw new Crypt.WrongPassword();
        byte[] secret = Arrays.copyOf(agileDec(Base64.decode(attr(ek, "encryptedKeyValue")), key(hashAlg, h, 0x146e0be7abacd0d6L, keyBytes), iv), keyBytes);

        // conteúdo: blocos de 4096 bytes, cada um com seu próprio vetor inicial
        String dataHash = alg(attr(keyData, "hashAlgorithm"));
        byte[] dataSalt = Base64.decode(attr(keyData, "saltValue"));
        int dataBlock = Integer.parseInt(attr(keyData, "blockSize"));
        long size = (Cfb.le32(pkg, 0) & 0xFFFFFFFFL) | ((long) Cfb.le32(pkg, 4) << 32);
        if (size < 0 || size > pkg.length) size = pkg.length - 8;
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) size);
        for (int pos = 8, seg = 0; pos < pkg.length; pos += 4096, seg++) {
            int n = Math.min(4096, pkg.length - pos) / 16 * 16;
            if (n == 0) break;
            byte[] siv = fit(Crypt.hash(dataHash, dataSalt, Crypt.le32(seg)), dataBlock);
            out.write(Crypt.aes(false, secret, siv, pkg, pos, n), 0, n);
        }
        byte[] plain = out.toByteArray();
        return plain.length > size ? Arrays.copyOf(plain, (int) size) : plain;
    }

    private static void check(String el) throws IOException {
        String c = attr(el, "cipherAlgorithm"), m = attr(el, "cipherChaining");
        if (c == null || !c.equalsIgnoreCase("AES") || m == null || !m.equalsIgnoreCase("ChainingModeCBC")) {
            throw new Crypt.Unsupported("Este arquivo usa um tipo de proteção que o app ainda não conhece.");
        }
    }

    private static byte[] agileDec(byte[] enc, byte[] key, byte[] iv) throws IOException {
        return Crypt.aes(false, key, iv, enc, 0, enc.length / 16 * 16);
    }

    private static byte[] key(String hashAlg, byte[] h, long blockKey, int keyBytes) {
        byte[] bk = new byte[8];
        for (int i = 0; i < 8; i++) bk[i] = (byte) (blockKey >>> (56 - 8 * i));
        return fit(Crypt.hash(hashAlg, h, bk), keyBytes);
    }

    /** Ajusta ao tamanho pedido: corta ou completa com 0x36. */
    private static byte[] fit(byte[] b, int n) {
        byte[] out = new byte[n];
        Arrays.fill(out, (byte) 0x36);
        System.arraycopy(b, 0, out, 0, Math.min(n, b.length));
        return out;
    }

    private static String alg(String name) throws IOException {
        String n = name == null ? "" : name.toUpperCase(java.util.Locale.ROOT);
        if (n.equals("SHA1")) return "SHA-1";
        if (n.equals("SHA256")) return "SHA-256";
        if (n.equals("SHA384")) return "SHA-384";
        if (n.equals("SHA512")) return "SHA-512";
        if (n.equals("MD5")) return "MD5";
        throw new Crypt.Unsupported("Este arquivo usa um tipo de proteção que o app ainda não conhece.");
    }

    private static String element(String xml, String name) {
        Matcher m = Pattern.compile("<(?:\\w+:)?" + name + "\\s[^>]*>").matcher(xml);
        return m.find() ? m.group() : null;
    }

    private static String attr(String el, String name) {
        Matcher m = Pattern.compile("\\s" + name + "\\s*=\\s*\"([^\"]*)\"").matcher(el);
        return m.find() ? m.group(1) : null;
    }

    // ------------------------------------------------------------------ Office 2007 ("Standard")

    private static byte[] standard(byte[] info, byte[] pkg, byte[] pw) throws IOException {
        int headerSize = Cfb.le32(info, 8), hp = 12;
        int algId = Cfb.le32(info, hp + 8), keyBits = Cfb.le32(info, hp + 16);
        if (algId != 0x660E && algId != 0x660F && algId != 0x6610 && algId != 0) {
            throw new Crypt.Unsupported("Este arquivo usa um tipo de proteção antigo (RC4) que o app não abre.");
        }
        int keyBytes = keyBits == 0 ? 16 : keyBits / 8;
        int vp = hp + headerSize;
        int saltSize = Cfb.le32(info, vp);
        byte[] salt = Crypt.sub(info, vp + 4, vp + 4 + saltSize);
        byte[] encVerifier = Crypt.sub(info, vp + 4 + saltSize, vp + 20 + saltSize);
        int hashSize = Cfb.le32(info, vp + 20 + saltSize);
        byte[] encHash = Crypt.sub(info, vp + 24 + saltSize, vp + 56 + saltSize);
        byte[] h = Crypt.hash("SHA-1", salt, pw);
        for (int i = 0; i < 50000; i++) h = Crypt.hash("SHA-1", Crypt.le32(i), h);
        h = Crypt.hash("SHA-1", h, Crypt.le32(0));
        byte[] b1 = new byte[64], b2 = new byte[64];
        Arrays.fill(b1, (byte) 0x36);
        Arrays.fill(b2, (byte) 0x5C);
        for (int i = 0; i < h.length; i++) {
            b1[i] ^= h[i];
            b2[i] ^= h[i];
        }
        byte[] key = Arrays.copyOf(Crypt.concat(Crypt.hash("SHA-1", b1), Crypt.hash("SHA-1", b2)), keyBytes);
        byte[] verifier = Crypt.aes(false, key, null, encVerifier, 0, 16);
        byte[] hash = Crypt.aes(false, key, null, encHash, 0, 32);
        if (!Crypt.startsWith(hash, Crypt.hash("SHA-1", verifier), Math.min(20, Math.max(1, hashSize)))) throw new Crypt.WrongPassword();
        long size = (Cfb.le32(pkg, 0) & 0xFFFFFFFFL) | ((long) Cfb.le32(pkg, 4) << 32);
        int n = (pkg.length - 8) / 16 * 16;
        byte[] plain = Crypt.aes(false, key, null, pkg, 8, n);
        return size >= 0 && size < plain.length ? Arrays.copyOf(plain, (int) size) : plain;
    }
}
