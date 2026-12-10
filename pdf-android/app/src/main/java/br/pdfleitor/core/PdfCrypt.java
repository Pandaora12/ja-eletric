package br.pdfleitor.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import br.pdfleitor.core.PdfText.Lexer;
import br.pdfleitor.core.PdfText.Name;
import br.pdfleitor.core.PdfText.Op;
import br.pdfleitor.core.PdfText.Ref;
import br.pdfleitor.core.PdfText.Str;

/**
 * Abre PDFs protegidos por senha (proteção padrão: RC4 40/128, AES-128 e
 * AES-256). Com a senha certa, grava uma cópia decifrada do arquivo — é ela
 * que o leitor, a busca e o conversor usam. O original nunca é alterado.
 */
public final class PdfCrypt {

    /** Resultado de uma abertura com senha. */
    public static final class Info {
        /** A senha informada é a de proprietário (libera tudo). */
        public boolean owner;
        /** Permissões gravadas no arquivo (campo /P). */
        public int perms;

        /** O autor permite copiar/extrair o conteúdo? */
        public boolean canCopy() {
            return owner || (perms & 16) != 0;
        }
    }

    private static final Charset ISO = PdfText.ISO;
    private static final byte[] PAD = {
            0x28, (byte) 0xBF, 0x4E, 0x5E, 0x4E, 0x75, (byte) 0x8A, 0x41, 0x64, 0x00, 0x4E, 0x56, (byte) 0xFF, (byte) 0xFA, 0x01, 0x08,
            0x2E, 0x2E, 0x00, (byte) 0xB6, (byte) 0xD0, 0x68, 0x3E, (byte) 0x80, 0x2F, 0x0C, (byte) 0xA9, (byte) 0xFE, 0x64, 0x53, 0x69, 0x7A};
    private static final int NONE = 0, RC4 = 1, AESV2 = 2, AESV3 = 3;

    private static final class Obj {
        int num, gen;
        Object val;
        int start = -1, len;
    }

    private final byte[] d;
    private int base;
    /** num → {tipo, a, b}: 1 = (posição, geração); 2 = (object stream, índice); 0 = livre. */
    private final TreeMap<Integer, long[]> xref = new TreeMap<Integer, long[]>();
    private final Map<String, Object> trailer = new LinkedHashMap<String, Object>();

    // parâmetros da proteção
    private int encNum = -1, rev, keyLen, perms;
    private int stmMethod = RC4, strMethod = RC4, effMethod = -1;
    private boolean encryptMetadata = true;
    private byte[] oKey, uKey, oe, ue, id0 = new byte[0], key;
    private Map<String, Object> cfs;

    private final Map<Integer, Object[]> objStms = new HashMap<Integer, Object[]>();

    private PdfCrypt(byte[] data) {
        d = data;
        int h = PdfText.indexOf(d, "%PDF-".getBytes(ISO), 0, Math.min(d.length, 2048));
        base = Math.max(0, h);
        try {
            readXref();
        } catch (Throwable t) {
            xref.clear();
            trailer.clear();
        }
        if (!trailer.containsKey("Root") || !plausible()) {
            xref.clear();
            trailer.clear();
            scan();
        }
    }

    /** O PDF está criptografado? */
    public static boolean isEncrypted(byte[] data) {
        if (data == null || data.length < 16 || PdfText.indexOf(data, "/Encrypt".getBytes(ISO), 0) < 0) return false;
        try {
            return new PdfCrypt(data).trailer.get("Encrypt") != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Grava em out a cópia decifrada do PDF. Lança WrongPassword se a senha
     * não abrir o arquivo. A senha vazia abre os PDFs que só têm restrições.
     */
    public static Info decrypt(byte[] data, String password, OutputStream out) throws IOException {
        PdfCrypt c = new PdfCrypt(data);
        Info info = c.unlock(password == null ? "" : password);
        c.write(out);
        return info;
    }

    // ================================================================== estrutura

    private void readXref() {
        int sx = PdfText.lastIndexOf(d, "startxref".getBytes(ISO));
        if (sx < 0) throw new IllegalStateException();
        Object t = new Lexer(d, sx + 9, d.length).token();
        if (!(t instanceof Long)) throw new IllegalStateException();
        long off = (Long) t;
        Set<Long> seen = new HashSet<Long>();
        while (off >= 0 && seen.add(off)) off = section((int) off + base, true);
    }

    /** Lê uma seção de referências (tabela ou stream) e devolve a posição da anterior. */
    @SuppressWarnings("unchecked")
    private long section(int pos, boolean follow) {
        if (pos < 0 || pos >= d.length) throw new IllegalStateException();
        Lexer lx = new Lexer(d, pos, d.length);
        int save = lx.pos;
        Object t = lx.token();
        Map<String, Object> tr;
        if (t instanceof Op && ((Op) t).v.equals("xref")) {
            List<Integer> free = new ArrayList<Integer>();
            while (true) {
                Object a = lx.token();
                if (a instanceof Op && ((Op) a).v.equals("trailer")) break;
                Object b = lx.token();
                if (!(a instanceof Long) || !(b instanceof Long)) throw new IllegalStateException();
                long first = (Long) a, count = (Long) b;
                for (long i = 0; i < count; i++) {
                    Object o = lx.token(), g = lx.token(), k = lx.token();
                    if (!(o instanceof Long) || !(g instanceof Long) || !(k instanceof Op)) throw new IllegalStateException();
                    int num = (int) (first + i);
                    if (xref.containsKey(num)) continue;
                    if (((Op) k).v.equals("n")) xref.put(num, new long[]{1, (Long) o + base, (Long) g});
                    else free.add(num);
                }
            }
            Object o = lx.object(true);
            if (!(o instanceof Map)) throw new IllegalStateException();
            tr = (Map<String, Object>) o;
            merge(tr);
            // arquivo híbrido: os objetos "livres" da tabela podem estar no stream de referências
            Object xs = tr.get("XRefStm");
            if (xs instanceof Long) {
                try {
                    section(((Long) xs).intValue() + base, false);
                } catch (RuntimeException ignored) {
                }
            }
            for (int num : free) if (!xref.containsKey(num)) xref.put(num, new long[]{0, 0, 0});
        } else {
            lx.pos = save;
            Obj o = parseAt(pos);
            if (o == null || o.start < 0) throw new IllegalStateException();
            tr = (Map<String, Object>) o.val;
            byte[] data = decode(tr, Arrays.copyOfRange(d, o.start, o.start + o.len));
            List<Object> w = list(tr.get("W"));
            if (w == null || w.size() < 3) throw new IllegalStateException();
            int w0 = toInt(w.get(0), 0), w1 = toInt(w.get(1), 0), w2 = toInt(w.get(2), 0);
            int rec = w0 + w1 + w2;
            if (rec <= 0) throw new IllegalStateException();
            List<Object> index = list(tr.get("Index"));
            if (index == null) {
                index = new ArrayList<Object>();
                index.add(0L);
                index.add((long) toInt(tr.get("Size"), 0));
            }
            int p = 0;
            for (int s = 0; s + 1 < index.size(); s += 2) {
                int first = toInt(index.get(s), 0), count = toInt(index.get(s + 1), 0);
                for (int i = 0; i < count && p + rec <= data.length; i++, p += rec) {
                    long type = w0 == 0 ? 1 : field(data, p, w0);
                    long f2 = field(data, p + w0, w1), f3 = field(data, p + w0 + w1, w2);
                    int num = first + i;
                    if (xref.containsKey(num)) continue;
                    if (type == 1) xref.put(num, new long[]{1, f2 + base, f3});
                    else if (type == 2) xref.put(num, new long[]{2, f2, f3});
                    else xref.put(num, new long[]{0, 0, 0});
                }
            }
            merge(tr);
        }
        Object prev = tr.get("Prev");
        return follow && prev instanceof Long ? (Long) prev : -1;
    }

    private static long field(byte[] b, int p, int n) {
        long v = 0;
        for (int i = 0; i < n; i++) v = v << 8 | (b[p + i] & 0xFF);
        return v;
    }

    private void merge(Map<String, Object> tr) {
        for (String k : new String[]{"Root", "Info", "ID", "Encrypt"}) {
            if (!trailer.containsKey(k) && tr.get(k) != null) trailer.put(k, tr.get(k));
        }
    }

    /** A tabela lida aponta mesmo para objetos? */
    private boolean plausible() {
        Object root = trailer.get("Root");
        if (!(root instanceof Ref)) return false;
        long[] e = xref.get(((Ref) root).num);
        if (e == null) return false;
        if (e[0] == 2) return true;
        Obj o = e[0] == 1 ? parseAt((int) e[1]) : null;
        return o != null && o.num == ((Ref) root).num;
    }

    /** Arquivo com a tabela danificada: localiza os objetos varrendo o conteúdo. */
    @SuppressWarnings("unchecked")
    private void scan() {
        byte[] pat = "obj".getBytes(ISO);
        int i = 0;
        while ((i = PdfText.indexOf(d, pat, i)) >= 0) {
            int after = i + 3;
            int j = i - 1;
            while (j >= 0 && Lexer.ws(d[j] & 0xFF)) j--;
            int genEnd = j;
            while (j >= 0 && d[j] >= '0' && d[j] <= '9') j--;
            int k = j;
            while (k >= 0 && Lexer.ws(d[k] & 0xFF)) k--;
            int numEnd = k;
            while (k >= 0 && d[k] >= '0' && d[k] <= '9') k--;
            boolean ok = j != genEnd && k != j && k != numEnd && numEnd - k <= 10
                    && (after >= d.length || Lexer.ws(d[after] & 0xFF) || Lexer.delim(d[after] & 0xFF))
                    && (k < 0 || Lexer.ws(d[k] & 0xFF) || Lexer.delim(d[k] & 0xFF));
            if (ok) {
                Obj o = parseAt(k + 1);
                if (o != null) {
                    xref.put(o.num, new long[]{1, k + 1, o.gen});
                    if (o.start >= 0 && "XRef".equals(name(((Map<String, Object>) o.val).get("Type")))) {
                        Map<String, Object> m = (Map<String, Object>) o.val;
                        for (String key : new String[]{"Root", "Info", "ID", "Encrypt"}) if (m.get(key) != null) trailer.put(key, m.get(key));
                    }
                }
            }
            i = after;
        }
        int t = -1, from = 0;
        byte[] tp = "trailer".getBytes(ISO);
        while ((from = PdfText.indexOf(d, tp, from)) >= 0) {
            t = from;
            Object o = new Lexer(d, t + 7, d.length).object(true);
            if (o instanceof Map) {
                Map<String, Object> m = (Map<String, Object>) o;
                for (String key : new String[]{"Root", "Info", "ID", "Encrypt"}) if (m.get(key) != null) trailer.put(key, m.get(key));
            }
            from += 7;
        }
        scanned = true;
    }

    private boolean scanned;

    @SuppressWarnings("unchecked")
    private Obj parseAt(int pos) {
        if (pos < 0 || pos >= d.length) return null;
        Lexer lx = new Lexer(d, pos, d.length);
        Object a = lx.token(), b = lx.token(), c = lx.token();
        if (!(a instanceof Long) || !(b instanceof Long) || !(c instanceof Op) || !((Op) c).v.equals("obj")) return null;
        Obj o = new Obj();
        o.num = ((Long) a).intValue();
        o.gen = ((Long) b).intValue();
        o.val = lx.object(true);
        if (o.val instanceof Map) {
            Object kw = lx.token();
            if (kw instanceof Op && ((Op) kw).v.equals("stream")) {
                int p = lx.pos;
                if (p < d.length && d[p] == '\r') p++;
                if (p < d.length && d[p] == '\n') p++;
                o.start = p;
                o.len = streamLength((Map<String, Object>) o.val, p);
            }
        }
        return o;
    }

    private int streamLength(Map<String, Object> dict, int p) {
        Object lo = dict.get("Length");
        int len = -1;
        if (lo instanceof Long) len = ((Long) lo).intValue();
        else if (lo instanceof Ref) {
            long[] e = xref.get(((Ref) lo).num);
            if (e != null && e[0] == 1 && e[1] != p) {
                Obj l = parseNumber((int) e[1]);
                if (l != null && l.val instanceof Long) len = ((Long) l.val).intValue();
            }
        }
        byte[] es = "endstream".getBytes(ISO);
        if (len >= 0 && p + len <= d.length) {
            int q = p + len;
            while (q < d.length && Lexer.ws(d[q] & 0xFF)) q++;
            if (PdfText.indexOf(d, es, q, Math.min(d.length, q + 9)) == q) return len;
        }
        int e = PdfText.indexOf(d, es, p);
        len = e < 0 ? d.length - p : e - p;
        if (len > 0 && d[p + len - 1] == '\n') len--;
        if (len > 0 && d[p + len - 1] == '\r') len--;
        return Math.max(0, len);
    }

    /** Objeto simples (número) em uma posição, sem tentar ler stream. */
    private Obj parseNumber(int pos) {
        Lexer lx = new Lexer(d, pos, d.length);
        Object a = lx.token(), b = lx.token(), c = lx.token();
        if (!(a instanceof Long) || !(b instanceof Long) || !(c instanceof Op)) return null;
        Obj o = new Obj();
        o.val = lx.token();
        return o;
    }

    // ================================================================== senha

    @SuppressWarnings("unchecked")
    private Info unlock(String password) throws IOException {
        Object e = trailer.get("Encrypt");
        if (e == null) throw new IOException("Este PDF não está protegido.");
        Map<String, Object> enc = null;
        if (e instanceof Ref) {
            encNum = ((Ref) e).num;
            long[] x = xref.get(encNum);
            Obj o = x != null && x[0] == 1 ? parseAt((int) x[1]) : null;
            if (o != null && o.val instanceof Map) enc = (Map<String, Object>) o.val;
        } else if (e instanceof Map) enc = (Map<String, Object>) e;
        if (enc == null) throw new IOException("Não foi possível ler a proteção deste PDF.");
        String filter = name(enc.get("Filter"));
        if (filter != null && !filter.equals("Standard")) {
            throw new Crypt.Unsupported("Este PDF é protegido por certificado digital, não por senha. "
                    + "Só o destinatário do certificado consegue abri-lo.");
        }
        int v = toInt(enc.get("V"), 0);
        rev = toInt(enc.get("R"), 2);
        perms = toInt(enc.get("P"), -1);
        oKey = bytes(enc.get("O"));
        uKey = bytes(enc.get("U"));
        oe = bytes(enc.get("OE"));
        ue = bytes(enc.get("UE"));
        if (enc.get("EncryptMetadata") instanceof Boolean) encryptMetadata = (Boolean) enc.get("EncryptMetadata");
        List<Object> id = list(trailer.get("ID"));
        if (id != null && !id.isEmpty()) id0 = bytes(id.get(0));
        int bits = toInt(enc.get("Length"), 40);
        if (v == 1) keyLen = 5;
        else if (v == 2 || v == 3) keyLen = Math.max(5, Math.min(16, bits / 8));
        else if (v == 4 || v == 5) {
            keyLen = v == 5 ? 32 : 16;
            cfs = enc.get("CF") instanceof Map ? (Map<String, Object>) enc.get("CF") : new HashMap<String, Object>();
            stmMethod = method(name(enc.get("StmF")));
            strMethod = method(name(enc.get("StrF")));
            if (enc.get("EFF") != null) effMethod = method(name(enc.get("EFF")));
        } else throw new Crypt.Unsupported("Este PDF usa um tipo de proteção que o app ainda não conhece.");
        if (rev < 2 || rev > 6) throw new Crypt.Unsupported("Este PDF usa um tipo de proteção que o app ainda não conhece.");

        Info info = new Info();
        info.perms = perms;
        for (byte[] pw : candidates(password)) {
            key = rev >= 5 ? userKey5(pw) : userKey(pad(pw));
            if (key != null) break;
            key = rev >= 5 ? ownerKey5(pw) : ownerKey(pw);
            if (key != null) {
                info.owner = true;
                break;
            }
        }
        if (key == null) throw new Crypt.WrongPassword();
        // a senha de usuário vazia também é aceita pela de proprietário? então não há restrição real
        return info;
    }

    @SuppressWarnings("unchecked")
    private int method(String filterName) throws IOException {
        if (filterName == null || filterName.equals("Identity")) return NONE;
        Object cf = cfs == null ? null : cfs.get(filterName);
        if (!(cf instanceof Map)) return NONE;
        String cfm = name(((Map<String, Object>) cf).get("CFM"));
        if (cfm == null || cfm.equals("None")) return NONE;
        if (cfm.equals("V2")) return RC4;
        if (cfm.equals("AESV2")) return AESV2;
        if (cfm.equals("AESV3")) return AESV3;
        throw new Crypt.Unsupported("Este PDF usa um tipo de proteção que o app ainda não conhece.");
    }

    /** A mesma senha em mais de uma codificação (acentos mudam de um programa para outro). */
    private List<byte[]> candidates(String password) {
        List<byte[]> out = new ArrayList<byte[]>();
        byte[] latin = password.getBytes(ISO), utf = password.getBytes(Util.UTF8);
        if (rev >= 5) {
            out.add(utf.length > 127 ? Arrays.copyOf(utf, 127) : utf);
            if (!Arrays.equals(latin, utf)) out.add(latin.length > 127 ? Arrays.copyOf(latin, 127) : latin);
        } else {
            out.add(latin);
            if (!Arrays.equals(latin, utf)) out.add(utf);
        }
        return out;
    }

    private static byte[] pad(byte[] pw) {
        byte[] out = new byte[32];
        int n = Math.min(32, pw.length);
        System.arraycopy(pw, 0, out, 0, n);
        System.arraycopy(PAD, 0, out, n, 32 - n);
        return out;
    }

    /** Chave do arquivo a partir da senha de usuário (revisões 2 a 4), ou null se não confere. */
    private byte[] userKey(byte[] padded) {
        byte[] h = Crypt.md5(padded, oKey.length > 32 ? Arrays.copyOf(oKey, 32) : oKey, Crypt.le32(perms), id0,
                rev >= 4 && !encryptMetadata ? new byte[]{-1, -1, -1, -1} : new byte[0]);
        if (rev >= 3) for (int i = 0; i < 50; i++) h = Crypt.md5(Arrays.copyOf(h, keyLen));
        byte[] k = Arrays.copyOf(h, keyLen);
        if (rev == 2) {
            return Crypt.startsWith(Crypt.rc4(k, PAD), uKey, 32) ? k : null;
        }
        byte[] x = Crypt.rc4(k, Crypt.md5(PAD, id0));
        for (int i = 1; i <= 19; i++) x = Crypt.rc4(xor(k, i), x);
        return Crypt.startsWith(x, uKey, 16) ? k : null;
    }

    private byte[] ownerKey(byte[] pw) {
        byte[] h = Crypt.md5(pad(pw));
        if (rev >= 3) for (int i = 0; i < 50; i++) h = Crypt.md5(h);
        byte[] k = Arrays.copyOf(h, keyLen);
        byte[] x = oKey.length > 32 ? Arrays.copyOf(oKey, 32) : oKey;
        if (rev == 2) x = Crypt.rc4(k, x);
        else for (int i = 19; i >= 0; i--) x = Crypt.rc4(xor(k, i), x);
        return userKey(pad(x));
    }

    private static byte[] xor(byte[] k, int v) {
        byte[] out = new byte[k.length];
        for (int i = 0; i < k.length; i++) out[i] = (byte) (k[i] ^ v);
        return out;
    }

    private byte[] userKey5(byte[] pw) throws IOException {
        if (uKey.length < 48 || ue.length < 32) return null;
        byte[] none = new byte[0];
        if (!Crypt.startsWith(hash5(pw, Crypt.sub(uKey, 32, 40), none), uKey, 32)) return null;
        return Crypt.aes(false, hash5(pw, Crypt.sub(uKey, 40, 48), none), new byte[16], ue, 0, 32);
    }

    private byte[] ownerKey5(byte[] pw) throws IOException {
        if (oKey.length < 48 || uKey.length < 48 || oe.length < 32) return null;
        byte[] u48 = Arrays.copyOf(uKey, 48);
        if (!Crypt.startsWith(hash5(pw, Crypt.sub(oKey, 32, 40), u48), oKey, 32)) return null;
        return Crypt.aes(false, hash5(pw, Crypt.sub(oKey, 40, 48), u48), new byte[16], oe, 0, 32);
    }

    /** Hash da senha: SHA-256 simples (revisão 5) ou o algoritmo 2.B do ISO 32000-2 (revisão 6). */
    private byte[] hash5(byte[] pw, byte[] salt, byte[] udata) throws IOException {
        byte[] k = Crypt.hash("SHA-256", pw, salt, udata);
        if (rev < 6) return k;
        int i = 0;
        byte[] e;
        do {
            byte[] unit = Crypt.concat(pw, k, udata);
            byte[] k1 = new byte[unit.length * 64];
            for (int n = 0; n < 64; n++) System.arraycopy(unit, 0, k1, n * unit.length, unit.length);
            e = Crypt.aes(true, Arrays.copyOf(k, 16), Crypt.sub(k, 16, 32), k1, 0, k1.length);
            int mod = 0;
            for (int n = 0; n < 16; n++) mod += e[n] & 0xFF;
            mod %= 3;
            k = Crypt.hash(mod == 0 ? "SHA-256" : mod == 1 ? "SHA-384" : "SHA-512", e);
            i++;
        } while (i < 64 || (e[e.length - 1] & 0xFF) > i - 32);
        return Arrays.copyOf(k, 32);
    }

    // ================================================================== decifragem

    private byte[] dec(int method, byte[] in, int off, int len, int num, int gen) throws IOException {
        if (method == NONE) return Arrays.copyOfRange(in, off, off + len);
        if (method == RC4) return Crypt.rc4(objKey(num, gen, false), in, off, len);
        byte[] k = method == AESV3 ? key : objKey(num, gen, true);
        if (len < 32) return new byte[0];
        int body = (len - 16) / 16 * 16;
        byte[] out = Crypt.aes(false, k, Arrays.copyOfRange(in, off, off + 16), in, off + 16, body);
        int padLen = out[out.length - 1] & 0xFF;
        if (padLen >= 1 && padLen <= 16 && padLen <= out.length) out = Arrays.copyOf(out, out.length - padLen);
        return out;
    }

    private byte[] objKey(int num, int gen, boolean aes) {
        byte[] n = {(byte) num, (byte) (num >> 8), (byte) (num >> 16), (byte) gen, (byte) (gen >> 8)};
        byte[] h = Crypt.md5(key, n, aes ? new byte[]{0x73, 0x41, 0x6C, 0x54} : new byte[0]);
        return Arrays.copyOf(h, Math.min(key.length + 5, 16));
    }

    @SuppressWarnings("unchecked")
    private Object plain(Object v, int num, int gen) throws IOException {
        if (v instanceof Str) {
            byte[] b = ((Str) v).b;
            return new Str(dec(strMethod, b, 0, b.length, num, gen));
        }
        if (v instanceof Map) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, Object> e : ((Map<String, Object>) v).entrySet()) out.put(e.getKey(), plain(e.getValue(), num, gen));
            return out;
        }
        if (v instanceof List) {
            List<Object> out = new ArrayList<Object>();
            for (Object o : (List<Object>) v) out.add(plain(o, num, gen));
            return out;
        }
        return v;
    }

    /** Conteúdo decifrado de um stream; ajusta o dicionário quando há filtro /Crypt. */
    private byte[] plainStream(Obj o, Map<String, Object> dict) throws IOException {
        int m = stmMethod;
        String type = name(dict.get("Type"));
        if ("Metadata".equals(type) && !encryptMetadata) m = NONE;
        if ("EmbeddedFile".equals(type) && effMethod >= 0) m = effMethod;
        Object f = dict.get("Filter");
        List<Object> fl = f instanceof List ? list(f) : null;
        boolean single = f instanceof Name && ((Name) f).v.equals("Crypt");
        int ci = -1;
        if (fl != null) for (int i = 0; i < fl.size(); i++) if ("Crypt".equals(name(fl.get(i)))) ci = i;
        if (single || ci >= 0) {
            Object parms = dict.get("DecodeParms");
            Object p = single ? parms : (parms instanceof List && ci < ((List<?>) parms).size() ? ((List<?>) parms).get(ci) : null);
            m = method(p instanceof Map ? name(((Map<?, ?>) p).get("Name")) : null);
            if (single) {
                dict.remove("Filter");
                dict.remove("DecodeParms");
            } else {
                List<Object> nf = new ArrayList<Object>(fl);
                nf.remove(ci);
                dict.put("Filter", nf);
                if (parms instanceof List && ci < ((List<?>) parms).size()) {
                    List<Object> np = new ArrayList<Object>((List<?>) parms);
                    np.remove(ci);
                    dict.put("DecodeParms", np);
                }
            }
        }
        return dec(m, d, o.start, o.len, o.num, o.gen);
    }

    /** Object stream decifrado e descompactado: {bytes, números, posições}. */
    @SuppressWarnings("unchecked")
    private Object[] objStm(int stmNum) throws IOException {
        if (objStms.containsKey(stmNum)) return objStms.get(stmNum);
        Object[] res = null;
        long[] e = xref.get(stmNum);
        Obj o = e != null && e[0] == 1 ? parseAt((int) e[1]) : null;
        if (o != null && o.start >= 0) {
            Map<String, Object> dict = new LinkedHashMap<String, Object>((Map<String, Object>) o.val);
            byte[] data = decode(dict, plainStream(o, dict));
            int n = toInt(dict.get("N"), 0), first = toInt(dict.get("First"), 0);
            int[] nums = new int[n], offs = new int[n];
            Lexer lx = new Lexer(data, 0, data.length);
            int count = 0;
            for (; count < n; count++) {
                Object a = lx.token(), b = lx.token();
                if (!(a instanceof Long) || !(b instanceof Long)) break;
                nums[count] = ((Long) a).intValue();
                offs[count] = first + ((Long) b).intValue();
            }
            res = new Object[]{data, Arrays.copyOf(nums, count), Arrays.copyOf(offs, count)};
        }
        objStms.put(stmNum, res);
        return res;
    }

    private Object fromObjStm(int stmNum, int index, int num) throws IOException {
        Object[] s = objStm(stmNum);
        if (s == null) return null;
        byte[] data = (byte[]) s[0];
        int[] nums = (int[]) s[1], offs = (int[]) s[2];
        int at = -1;
        if (index >= 0 && index < nums.length && nums[index] == num) at = index;
        else for (int i = 0; i < nums.length; i++) if (nums[i] == num) at = i;
        if (at < 0 || offs[at] >= data.length) return null;
        return new Lexer(data, offs[at], data.length).object(true);
    }

    // ================================================================== gravação

    @SuppressWarnings("unchecked")
    private void write(OutputStream os) throws IOException {
        if (scanned) {
            // sem a tabela original: objetos dentro de object streams que não existem soltos
            for (Integer num : new ArrayList<Integer>(xref.keySet())) {
                long[] e = xref.get(num);
                Obj o = e[0] == 1 ? parseAt((int) e[1]) : null;
                if (o == null || o.start < 0 || !"ObjStm".equals(name(((Map<String, Object>) o.val).get("Type")))) continue;
                Object[] s = objStm(num);
                if (s == null) continue;
                int[] nums = (int[]) s[1];
                for (int i = 0; i < nums.length; i++) if (!xref.containsKey(nums[i])) xref.put(nums[i], new long[]{2, num, i});
            }
        }
        Counter out = new Counter(os);
        out.write("%PDF-1.7\n%âãÏÓ\n".getBytes(ISO));
        TreeMap<Integer, Long> where = new TreeMap<Integer, Long>();
        for (Map.Entry<Integer, long[]> en : xref.entrySet()) {
            int num = en.getKey();
            long[] e = en.getValue();
            if (num <= 0 || num == encNum || e[0] == 0) continue;
            ByteArrayOutputStream bo = new ByteArrayOutputStream(256);
            byte[] stream = null;
            if (e[0] == 1) {
                Obj o = parseAt((int) e[1]);
                if (o == null || o.num != num) continue;
                if (o.start >= 0) {
                    Map<String, Object> dict = (Map<String, Object>) plain(o.val, o.num, o.gen);
                    String type = name(dict.get("Type"));
                    if ("XRef".equals(type) || "ObjStm".equals(type)) continue;
                    stream = plainStream(o, dict);
                    dict.put("Length", (long) stream.length);
                    ser(bo, dict);
                } else ser(bo, plain(o.val, o.num, o.gen));
            } else {
                Object v = fromObjStm((int) e[1], (int) e[2], num);
                if (v == null) continue;
                ser(bo, v);
            }
            where.put(num, out.count);
            out.write((num + " 0 obj\n").getBytes(ISO));
            bo.writeTo(out);
            if (stream != null) {
                out.write("\nstream\n".getBytes(ISO));
                out.write(stream);
                out.write("\nendstream".getBytes(ISO));
            }
            out.write("\nendobj\n".getBytes(ISO));
        }
        Object root = trailer.get("Root");
        if (!(root instanceof Ref) || !where.containsKey(((Ref) root).num)) {
            throw new IOException("Não foi possível abrir este PDF protegido (estrutura danificada).");
        }
        long xpos = out.count;
        StringBuilder sb = new StringBuilder("xref\n0 1\n0000000000 65535 f \n");
        List<Integer> nums = new ArrayList<Integer>(where.keySet());
        for (int i = 0; i < nums.size(); ) {
            int j = i;
            while (j + 1 < nums.size() && nums.get(j + 1) == nums.get(j) + 1) j++;
            sb.append(nums.get(i)).append(' ').append(j - i + 1).append('\n');
            for (int k = i; k <= j; k++) sb.append(String.format(java.util.Locale.ROOT, "%010d 00000 n \n", where.get(nums.get(k))));
            i = j + 1;
        }
        out.write(sb.toString().getBytes(ISO));
        Map<String, Object> tr = new LinkedHashMap<String, Object>();
        tr.put("Size", (long) (where.lastKey() + 1));
        tr.put("Root", root);
        Object info = trailer.get("Info");
        if (info instanceof Ref && where.containsKey(((Ref) info).num)) tr.put("Info", info);
        if (trailer.get("ID") instanceof List) tr.put("ID", trailer.get("ID"));
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        ser(bo, tr);
        out.write("trailer\n".getBytes(ISO));
        bo.writeTo(out);
        out.write(("\nstartxref\n" + xpos + "\n%%EOF\n").getBytes(ISO));
        out.flush();
    }

    private static final class Counter extends OutputStream {
        final OutputStream os;
        long count;

        Counter(OutputStream os) {
            this.os = os;
        }

        @Override
        public void write(int b) throws IOException {
            os.write(b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            os.write(b, off, len);
            count += len;
        }

        @Override
        public void flush() throws IOException {
            os.flush();
        }
    }

    @SuppressWarnings("unchecked")
    private static void ser(ByteArrayOutputStream o, Object v) {
        if (v instanceof Map) {
            put(o, "<<");
            for (Map.Entry<String, Object> e : ((Map<String, Object>) v).entrySet()) {
                serName(o, e.getKey());
                put(o, " ");
                ser(o, e.getValue());
                put(o, "\n");
            }
            put(o, ">>");
        } else if (v instanceof List) {
            put(o, "[");
            boolean first = true;
            for (Object x : (List<Object>) v) {
                if (!first) put(o, " ");
                first = false;
                ser(o, x);
            }
            put(o, "]");
        } else if (v instanceof Name) serName(o, ((Name) v).v);
        else if (v instanceof Str) serString(o, ((Str) v).b);
        else if (v instanceof Ref) put(o, ((Ref) v).num + " 0 R");
        else if (v instanceof Long) put(o, v.toString());
        else if (v instanceof Double) {
            double x = (Double) v;
            if (Double.isNaN(x) || Double.isInfinite(x)) put(o, "0");
            else if (x == Math.rint(x) && Math.abs(x) < 1e15) put(o, String.valueOf((long) x));
            else put(o, new BigDecimal(x).setScale(8, BigDecimal.ROUND_HALF_UP).stripTrailingZeros().toPlainString());
        } else if (v instanceof Boolean) put(o, v.toString());
        else if (v instanceof Op) put(o, ((Op) v).v);
        else put(o, "null");
    }

    private static void put(ByteArrayOutputStream o, String s) {
        byte[] b = s.getBytes(ISO);
        o.write(b, 0, b.length);
    }

    private static void serName(ByteArrayOutputStream o, String n) {
        o.write('/');
        for (int i = 0; i < n.length(); i++) {
            int c = n.charAt(i) & 0xFF;
            if (c < 33 || c > 126 || c == '#' || Lexer.delim(c)) put(o, String.format("#%02X", c));
            else o.write(c);
        }
    }

    private static void serString(ByteArrayOutputStream o, byte[] b) {
        boolean text = true;
        for (byte x : b) if (x < 32 || x > 126) text = false;
        if (text) {
            o.write('(');
            for (byte x : b) {
                if (x == '(' || x == ')' || x == '\\') o.write('\\');
                o.write(x);
            }
            o.write(')');
        } else {
            o.write('<');
            for (byte x : b) {
                o.write(Character.forDigit((x >> 4) & 15, 16));
                o.write(Character.forDigit(x & 15, 16));
            }
            o.write('>');
        }
    }

    // ================================================================== utilitários

    private static String name(Object o) {
        return o instanceof Name ? ((Name) o).v : null;
    }

    private static int toInt(Object o, int def) {
        if (o instanceof Long) return ((Long) o).intValue();
        if (o instanceof Double) return (int) ((Double) o).doubleValue();
        return def;
    }

    private static byte[] bytes(Object o) {
        return o instanceof Str ? ((Str) o).b : new byte[0];
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object o) {
        return o instanceof List ? (List<Object>) o : null;
    }

    /** Filtros de compactação de um stream de estrutura (tabela de referências, object stream). */
    @SuppressWarnings("unchecked")
    private static byte[] decode(Map<String, Object> dict, byte[] raw) {
        Object f = dict.get("Filter"), parms = dict.get("DecodeParms");
        List<Object> filters = new ArrayList<Object>(), params = new ArrayList<Object>();
        if (f instanceof List) {
            filters.addAll((List<Object>) f);
            if (parms instanceof List) params.addAll((List<Object>) parms);
        } else if (f != null) {
            filters.add(f);
            params.add(parms);
        }
        byte[] cur = raw;
        for (int i = 0; i < filters.size(); i++) {
            String n = name(filters.get(i));
            Object p = i < params.size() ? params.get(i) : null;
            if (n == null) continue;
            if (n.equals("FlateDecode") || n.equals("Fl")) cur = predictor(PdfText.inflate(cur), p);
            else if (n.equals("LZWDecode") || n.equals("LZW")) cur = predictor(PdfText.lzw(cur), p);
            else if (n.equals("ASCIIHexDecode") || n.equals("AHx")) cur = PdfText.asciiHex(cur);
            else if (n.equals("ASCII85Decode") || n.equals("A85")) cur = PdfText.ascii85(cur);
        }
        return cur;
    }

    @SuppressWarnings("unchecked")
    private static byte[] predictor(byte[] in, Object parms) {
        if (!(parms instanceof Map)) return in;
        Map<String, Object> p = (Map<String, Object>) parms;
        if (toInt(p.get("Predictor"), 1) < 10) return in;
        int colors = toInt(p.get("Colors"), 1), bpc = toInt(p.get("BitsPerComponent"), 8), cols = toInt(p.get("Columns"), 1);
        int bpp = Math.max(1, colors * bpc / 8), rowLen = (cols * colors * bpc + 7) / 8;
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length);
        byte[] prev = new byte[rowLen], row = new byte[rowLen];
        int i = 0;
        while (i < in.length) {
            int type = in[i++] & 0xFF;
            int n = Math.min(rowLen, in.length - i);
            if (n < rowLen) break;
            System.arraycopy(in, i, row, 0, n);
            i += n;
            for (int x = 0; x < rowLen; x++) {
                int a = x >= bpp ? row[x - bpp] & 0xFF : 0, b = prev[x] & 0xFF, c = x >= bpp ? prev[x - bpp] & 0xFF : 0;
                int v = row[x] & 0xFF;
                if (type == 1) v += a;
                else if (type == 2) v += b;
                else if (type == 3) v += (a + b) / 2;
                else if (type == 4) {
                    int pp = a + b - c, pa = Math.abs(pp - a), pb = Math.abs(pp - b), pc = Math.abs(pp - c);
                    v += (pa <= pb && pa <= pc) ? a : (pb <= pc ? b : c);
                }
                row[x] = (byte) v;
            }
            out.write(row, 0, rowLen);
            byte[] t = prev;
            prev = row;
            row = t;
        }
        return out.toByteArray();
    }
}
