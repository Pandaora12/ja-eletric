package br.pdfleitor.app;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;

import java.io.InputStream;
import java.io.OutputStream;

import br.pdfleitor.core.Util;

/**
 * "Baixar": guarda uma cópia do documento original (no formato dele) na pasta
 * Downloads/PDF Leitor. No Android 10+ não pede permissão; nas versões
 * anteriores o sistema pergunta onde salvar.
 */
final class Download {

    static final int REQ = 41;
    private static Uri pendingSrc;
    private static String pendingName;

    private Download() {
    }

    static void start(final Activity a, final Uri src, final String name, final String mime) {
        if (src == null) return;
        if (Build.VERSION.SDK_INT < 29) {
            pendingSrc = src;
            pendingName = name;
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType(mime != null ? mime : "application/octet-stream");
            i.putExtra(Intent.EXTRA_TITLE, name);
            try {
                a.startActivityForResult(i, REQ);
            } catch (Exception e) {
                Ui.toast(a, "Não há gerenciador de arquivos disponível.");
            }
            return;
        }
        Snack.show(a, "Baixando…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String msg;
                try {
                    ContentResolver cr = a.getContentResolver();
                    ContentValues v = new ContentValues();
                    v.put("_display_name", name);
                    v.put("mime_type", mime != null ? mime : Files.mimeOf(name));
                    v.put("relative_path", "Download/PDF Leitor");
                    v.put("is_pending", 1);
                    Uri dest = cr.insert(Uri.parse("content://media/external/downloads"), v);
                    if (dest == null) throw new IllegalStateException("sem acesso à pasta Downloads");
                    copy(a, src, dest);
                    ContentValues done = new ContentValues();
                    done.put("is_pending", 0);
                    cr.update(dest, done, null, null);
                    msg = "Salvo em Downloads/PDF Leitor";
                } catch (Exception e) {
                    msg = "Não foi possível baixar: " + e.getMessage();
                }
                final String m = msg;
                a.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Snack.show(a, m);
                    }
                });
            }
        }).start();
    }

    /** Chamado pelo onActivityResult das telas (Android 9 ou anterior). */
    static boolean onResult(final Activity a, int req, int res, Intent data) {
        if (req != REQ) return false;
        final Uri src = pendingSrc;
        pendingSrc = null;
        if (res != Activity.RESULT_OK || data == null || data.getData() == null || src == null) return true;
        final Uri dest = data.getData();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String msg;
                try {
                    copy(a, src, dest);
                    msg = "Arquivo salvo.";
                } catch (Exception e) {
                    msg = "Não foi possível salvar: " + e.getMessage();
                }
                final String m = msg;
                a.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Snack.show(a, m);
                    }
                });
            }
        }).start();
        return true;
    }

    private static void copy(Activity a, Uri src, Uri dest) throws Exception {
        ContentResolver cr = a.getContentResolver();
        InputStream in = "file".equals(src.getScheme()) ? new java.io.FileInputStream(src.getPath()) : cr.openInputStream(src);
        if (in == null) throw new java.io.FileNotFoundException("arquivo original não encontrado");
        OutputStream out = cr.openOutputStream(dest);
        try {
            Util.copy(in, out);
        } finally {
            in.close();
            if (out != null) out.close();
        }
    }
}
