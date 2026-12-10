package br.pdfleitor.app;

import android.app.Activity;
import android.content.Context;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import br.pdfleitor.core.Crypt;
import br.pdfleitor.core.Format;
import br.pdfleitor.core.OfficeCrypt;
import br.pdfleitor.core.PdfCrypt;

/**
 * Documentos protegidos por senha (PDF, Word, Excel, PowerPoint): pede a
 * senha num painel e entrega o conteúdo aberto para o leitor ou o conversor.
 * O arquivo original continua protegido; a senha fica só na memória, enquanto
 * o app estiver aberto.
 */
public final class Unlock {

    /** O usuário fechou o painel sem informar a senha. */
    public static final class Cancelled extends IOException {
        public Cancelled() {
            super("Abertura cancelada.");
        }
    }

    public static final class Result {
        /** Conteúdo aberto (null quando foi gravado em arquivo). */
        public byte[] data;
        /** O documento tinha proteção. */
        public boolean wasLocked;
        boolean owner = true, canCopy = true;
    }

    private static final int MAX_REMEMBERED = 24;
    private static final Map<String, String> SESSION = new LinkedHashMap<String, String>();

    private Unlock() {
    }

    /** O arquivo é um PDF ou documento do Office protegido? */
    public static boolean isLocked(byte[] data) {
        if (data == null || data.length < 8) return false;
        if (Format.isLegacyOffice(data)) return OfficeCrypt.isEncrypted(data);
        return isPdf(data) && PdfCrypt.isEncrypted(data);
    }

    private static boolean isPdf(byte[] d) {
        int n = Math.min(d.length - 4, 1024);
        for (int i = 0; i < n; i++) if (d[i] == '%' && d[i + 1] == 'P' && d[i + 2] == 'D' && d[i + 3] == 'F') return true;
        return false;
    }

    /**
     * Abre o documento, pedindo a senha se for preciso. Chamar fora da thread
     * principal: fica esperando a resposta do painel.
     *
     * @param act      tela que mostra o painel (null = nunca perguntar)
     * @param pdfOut   se informado, o PDF aberto é gravado neste arquivo
     * @param needCopy exige permissão de cópia do conteúdo (conversão)
     */
    public static Result open(Activity act, byte[] data, String name, File pdfOut, boolean needCopy) throws IOException {
        Result plain = new Result();
        plain.data = data;
        if (!isLocked(data)) return plain;
        boolean pdf = !Format.isLegacyOffice(data);
        String id = fingerprint(data);
        String remembered;
        synchronized (SESSION) {
            remembered = SESSION.get(id);
        }
        // PDFs só com restrições abrem com a senha vazia; depois, a senha já usada nesta sessão
        String[] silent = pdf ? new String[]{"", remembered} : new String[]{remembered};
        Result got = null;
        for (String pw : silent) {
            if (pw == null) continue;
            try {
                got = attempt(data, pdf, pw, pdfOut);
                if (!needCopy || got.canCopy) return got;
            } catch (Crypt.WrongPassword ignored) {
            }
        }
        String error = null;
        boolean restricted = got != null;
        while (true) {
            if (act == null) {
                throw new IOException(restricted ? "O autor deste PDF bloqueou a cópia do conteúdo, por isso ele não pode ser convertido."
                        : "Este documento é protegido por senha.");
            }
            String pw = ask(act, name, restricted, error);
            if (pw == null) throw new Cancelled();
            try {
                Result r = attempt(data, pdf, pw, pdfOut);
                if (needCopy && !r.canCopy) {
                    restricted = true;
                    error = "Essa senha abre o documento, mas não libera a cópia. Use a senha de permissões.";
                    continue;
                }
                synchronized (SESSION) {
                    SESSION.remove(id);
                    SESSION.put(id, pw);
                    if (SESSION.size() > MAX_REMEMBERED) SESSION.remove(SESSION.keySet().iterator().next());
                }
                return r;
            } catch (Crypt.WrongPassword e) {
                error = "Senha incorreta. Tente novamente.";
            }
        }
    }

    private static Result attempt(byte[] data, boolean pdf, String pw, File pdfOut) throws IOException {
        Result r = new Result();
        r.wasLocked = true;
        if (!pdf) {
            r.data = OfficeCrypt.decrypt(data, pw);
            return r;
        }
        PdfCrypt.Info info;
        if (pdfOut != null) {
            File tmp = new File(pdfOut.getPath() + ".part");
            OutputStream os = new BufferedOutputStream(new FileOutputStream(tmp), 1 << 16);
            try {
                info = PdfCrypt.decrypt(data, pw, os);
                os.close();
            } catch (IOException e) {
                os.close();
                tmp.delete();
                throw e;
            } catch (RuntimeException e) {
                os.close();
                tmp.delete();
                throw new IOException("Não foi possível abrir este PDF protegido.");
            }
            pdfOut.delete();
            if (!tmp.renameTo(pdfOut)) throw new IOException("Não foi possível preparar o documento.");
        } else {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(data.length + 1024);
            try {
                info = PdfCrypt.decrypt(data, pw, bos);
            } catch (RuntimeException e) {
                throw new IOException("Não foi possível abrir este PDF protegido.");
            }
            r.data = bos.toByteArray();
        }
        r.owner = info.owner;
        r.canCopy = info.canCopy();
        return r;
    }

    /** Mostra o painel de senha e espera a resposta (null = cancelou). */
    private static String ask(final Activity act, final String name, final boolean restricted, final String error) {
        final String[] out = {null};
        final CountDownLatch done = new CountDownLatch(1);
        act.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (act.isFinishing() || act.isDestroyed()) {
                    done.countDown();
                    return;
                }
                Sheet.password(act, name, restricted, error, new Sheet.TextCallback() {
                    @Override
                    public void onText(String s) {
                        out[0] = s;
                        done.countDown();
                    }
                });
            }
        });
        try {
            while (!done.await(1, TimeUnit.SECONDS)) {
                if (act.isDestroyed()) return null;
            }
        } catch (InterruptedException e) {
            return null;
        }
        return out[0];
    }

    /** Identifica o arquivo pelo conteúdo (o mesmo documento pode vir de lugares diferentes). */
    private static String fingerprint(byte[] d) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            md.update(d, 0, Math.min(d.length, 1 << 16));
            md.update(d, Math.max(0, d.length - 4096), Math.min(d.length, 4096));
            StringBuilder sb = new StringBuilder().append(d.length).append(':');
            for (byte b : md.digest()) sb.append(Integer.toHexString((b & 0xFF) | 0x100).substring(1));
            return sb.toString();
        } catch (Exception e) {
            return d.length + ":" + java.util.Arrays.hashCode(java.util.Arrays.copyOf(d, Math.min(d.length, 4096)));
        }
    }

    // ------------------------------------------------------------------ cópias abertas (temporárias)

    /** Arquivo temporário para a cópia aberta de um documento protegido. */
    public static File tempFile(Context c) {
        return new File(Files.tempDir(c), "aberto_" + System.nanoTime() + ".pdf");
    }

    /** Apaga cópias abertas que sobraram de sessões antigas (o app fechou sem limpar). */
    public static void purgeOld(Context c) {
        try {
            File[] fs = Files.tempDir(c).listFiles();
            if (fs == null) return;
            long limit = System.currentTimeMillis() - 6L * 60 * 60 * 1000;
            for (File f : fs) if (f.getName().startsWith("aberto_") && f.lastModified() < limit) f.delete();
        } catch (Exception ignored) {
        }
    }
}
