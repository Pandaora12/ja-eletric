package br.pdfleitor.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

import br.pdfleitor.core.Format;
import br.pdfleitor.core.PdfText;

/** Leitor: porta de entrada de qualquer documento (PDF, Word, PowerPoint, ODT, RTF, EPUB…). */
public class ViewerActivity extends Activity {

    public static final String EXTRA_NAME = "name";
    public static final String EXTRA_INTERNAL = "internal";

    private PdfView pdfView;
    private PdfDoc doc;
    private LinearLayout topBar, bottomBar;
    private TextView titleView, subtitleView, pageChip;
    private SeekBar seek;
    private FrameLayout root;
    private boolean barsVisible = true;
    private String storedUri, name;
    private Uri openUri;
    /** Arquivo original (o que é compartilhado/convertido); openUri pode ser a versão paginada. */
    private Uri srcUri;
    private Format srcFormat = Format.PDF;
    private Opening opening;
    private History.Entry entry;
    private PdfText textIndex;
    private boolean seeking;
    /** Documento protegido aberto com senha: nada dele fica guardado depois de fechar. */
    private volatile boolean unlocked;
    /** O erro mostrado é de arquivo não compatível. */
    private boolean invalidFormat;
    private final List<File> privateFiles = new ArrayList<File>();

    public static void open(Activity a, Uri uri, String name) {
        // planilhas e plantas vão direto ao leitor delas
        Format f = Format.fromName(name == null ? "" : name, null);
        if (f != null && DocRender.isSheet(f)) {
            SheetActivity.open(a, uri, name, uri.toString());
            return;
        }
        if (f != null && f.isCad()) {
            CadActivity.open(a, uri, name, uri.toString());
            return;
        }
        Intent i = new Intent(a, ViewerActivity.class);
        i.setData(uri);
        i.putExtra(EXTRA_NAME, name);
        i.putExtra(EXTRA_INTERNAL, true);
        a.startActivity(i);
    }

    @Override
    protected void onCreate(Bundle state) {
        Ui.applyTheme(this);
        super.onCreate(state);
        buildUi();
        if (Prefs.keepScreenOn(this)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Uri u = getIntent().getData();
        if (u == null && Intent.ACTION_SEND.equals(getIntent().getAction())) {
            android.os.Parcelable p = getIntent().getParcelableExtra(Intent.EXTRA_STREAM);
            if (p instanceof Uri) u = (Uri) p;
        }
        final Uri uri = u;
        if (uri == null) {
            showError("Nenhum arquivo informado.");
            return;
        }
        name = getIntent().getStringExtra(EXTRA_NAME);
        if (name == null) name = Files.displayName(this, uri);
        showOpening(uri);
        boolean internal = getIntent().getBooleanExtra(EXTRA_INTERNAL, false);
        if (internal) {
            if (name == null) name = Files.displayName(this, uri);
            prepare(uri, uri.toString());
        } else if (quickReadable(uri)) {
            // aberto por outro app: abre na hora e copia para a biblioteca em paralelo
            prepare(uri, null);
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        final File f = Files.importToLibrary(ViewerActivity.this, uri, Files.displayName(ViewerActivity.this, uri));
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                imported(f);
                            }
                        });
                    } catch (Exception ignored) {
                    }
                }
            }).start();
        } else {
            // aberto por outro app: copia para a biblioteca para poder reabrir depois
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        final String n = Files.displayName(ViewerActivity.this, uri);
                        final File f = Files.importToLibrary(ViewerActivity.this, uri, n);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                name = f.getName();
                                Uri fu = Uri.fromFile(f);
                                prepare(fu, fu.toString());
                            }
                        });
                    } catch (final Exception e) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                // tenta abrir diretamente
                                name = Files.displayName(ViewerActivity.this, uri);
                                prepare(uri, null);
                            }
                        });
                    }
                }
            }).start();
        }
    }

    /** PDF e documentos paginados abrem direto do app de origem, sem esperar a cópia. */
    private boolean quickReadable(Uri uri) {
        String mime = null;
        try {
            mime = getContentResolver().getType(uri);
        } catch (Exception ignored) {
        }
        Format f = Format.fromName(name == null ? "" : name, mime);
        return f == Format.PDF || (f != null && DocRender.isPaged(f));
    }

    /** A cópia na biblioteca ficou pronta: registra no histórico. */
    private void imported(File f) {
        if (isFinishing()) return;
        storedUri = Uri.fromFile(f).toString();
        if (doc != null && entry == null) {
            entry = History.touch(this, storedUri, name, f.length());
            entry.pages = doc.count;
            entry.lastPage = pdfView.getCurrentPage();
            History.update(this, entry);
        }
    }

    /** Detecta o tipo e abre no leitor certo — nunca converte sozinho. */
    private void prepare(final Uri uri, final String stored) {
        srcUri = uri;
        storedUri = stored;
        titleView.setText(name);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    step("Identificando o formato…");
                    byte[] head = readHead(uri);
                    Format detected = DocRender.detect(ViewerActivity.this, uri, name, head);
                    byte[] opened = null;
                    if (detected == null && Format.isLegacyOffice(head)) {
                        // pode ser um Word/Excel/PowerPoint atual protegido por senha
                        byte[] all = Files.read(ViewerActivity.this, uri);
                        if (Unlock.isLocked(all)) {
                            step("Documento protegido por senha");
                            opened = Unlock.open(ViewerActivity.this, all, name, null, false).data;
                            unlocked = true;
                            detected = Format.sniff(opened, Format.fromName(name == null ? "" : name, null));
                            step("Senha aceita. Abrindo…");
                        }
                    }
                    final Format f = detected;
                    final long size = "file".equals(uri.getScheme()) ? new File(uri.getPath()).length() : Files.size(ViewerActivity.this, uri);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (opening != null) opening.setType(f, br.pdfleitor.core.Util.extension(name), size);
                        }
                    });
                    if (f == null && Format.isLegacyOffice(head)) {
                        throw br.pdfleitor.core.InvalidFormat.legacy();
                    }
                    if (f == null) throw br.pdfleitor.core.InvalidFormat.unknown();
                    if (opened == null && !Format.matches(f, head)) throw br.pdfleitor.core.InvalidFormat.mismatch(f);
                    srcFormat = f;
                    if (f == Format.PDF) {
                        step("Abrindo o PDF…");
                        // carimbos e assinaturas visíveis (gov.br, certificados) entram numa cópia de exibição
                        File flat = size <= Flat.SYNC_LIMIT ? flatCopy(uri, Flat.SYNC_LIMIT) : null;
                        final Uri show = flat != null ? Uri.fromFile(flat) : uri;
                        final boolean later = size > Flat.SYNC_LIMIT && size <= Flat.MAX;
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                start(show, stored);
                                if (later) flattenLater(uri);
                            }
                        });
                        return;
                    }
                    if (f.isCad()) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                CadActivity.open(ViewerActivity.this, uri, name, stored);
                                finish();
                                overridePendingTransition(0, 0);
                            }
                        });
                        return;
                    }
                    if (DocRender.isSheet(f)) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                SheetActivity.open(ViewerActivity.this, uri, name, stored);
                                finish();
                                overridePendingTransition(0, 0);
                            }
                        });
                        return;
                    }
                    if (!DocRender.isPaged(f)) {
                        throw br.pdfleitor.core.InvalidFormat.noReader(f);
                    }
                    step("Lendo o arquivo…");
                    final byte[] data = opened != null ? opened : Files.read(ViewerActivity.this, uri);
                    // protegido: não reaproveita nem deixa cópia aberta no aparelho
                    final File cached = unlocked ? null : DocRender.cached(ViewerActivity.this, data, f);
                    if (cached != null) {
                        // já aberto antes: o PDF pronto abre na hora
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                start(Uri.fromFile(cached), storedUri);
                            }
                        });
                        return;
                    }
                    // monta as páginas e mostra direto (sem gerar PDF antes)
                    Pages pages = Pages.build(ViewerActivity.this, data, f, name, new DocRender.Progress() {
                        @Override
                        public void onProgress(final String msg) {
                            step(msg);
                        }
                    });
                    final PdfDoc pd = PdfDoc.fromPages(pages);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            openUri = null;
                            show(pd);
                        }
                    });
                    // em segundo plano: o PDF (para a busca e para reabrir instantaneamente)
                    Thread bg = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                final File pdf;
                                if (unlocked) {
                                    pdf = Unlock.tempFile(ViewerActivity.this);
                                    synchronized (privateFiles) {
                                        privateFiles.add(pdf);
                                    }
                                    java.io.OutputStream os = new java.io.BufferedOutputStream(new java.io.FileOutputStream(pdf));
                                    try {
                                        DocRender.write(ViewerActivity.this, data, f, name, os, null);
                                    } finally {
                                        os.close();
                                    }
                                    if (isFinishing()) pdf.delete();
                                } else pdf = DocRender.toPdf(ViewerActivity.this, data, f, name, null);
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (openUri == null) openUri = Uri.fromFile(pdf);
                                    }
                                });
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                    bg.setPriority(Thread.MIN_PRIORITY);
                    bg.start();
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (t instanceof Unlock.Cancelled) {
                                finish();
                                return;
                            }
                            if (t instanceof br.pdfleitor.core.InvalidFormat) {
                                invalidFormat = true;
                                discardImport(uri);
                            }
                            showError(t instanceof OutOfMemoryError ? "O documento é grande demais para a memória deste aparelho."
                                    : t.getMessage() != null ? t.getMessage() : "Não foi possível abrir o documento.");
                        }
                    });
                }
            }
        }).start();
    }

    /** Arquivo não compatível recebido de outro app: não fica guardado na biblioteca. */
    private void discardImport(Uri uri) {
        try {
            if (entry != null || !"file".equals(uri.getScheme())) return;
            File f = new File(uri.getPath());
            String lib = Files.libraryDir(this).getCanonicalPath() + File.separator;
            if (!f.getCanonicalPath().startsWith(lib) || History.find(this, uri.toString()) != null) return;
            f.delete();
            File dir = f.getParentFile();
            if (dir != null) dir.delete(); // só apaga se ficou vazia
        } catch (Exception ignored) {
        }
    }

    private byte[] readHead(Uri uri) throws java.io.IOException {
        java.io.InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) throw new java.io.FileNotFoundException();
        try {
            byte[] b = new byte[4096];
            int n = 0, r;
            while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
            return java.util.Arrays.copyOf(b, n);
        } finally {
            in.close();
        }
    }

    private void start(final Uri uri, String stored) {
        openUri = uri;
        storedUri = stored;
        titleView.setText(name);
        PdfDoc.open(this, uri, new PdfDoc.OpenCallback() {
            @Override
            public void onOpened(PdfDoc d) {
                show(d);
            }

            @Override
            public void onError(final String message) {
                if (unlocked) {
                    showError(message);
                    return;
                }
                // alguns aparelhos não avisam que o PDF pede senha: confere antes de desistir
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        boolean locked = false;
                        try {
                            locked = Unlock.isLocked(Files.read(ViewerActivity.this, uri));
                        } catch (Throwable ignored) {
                        }
                        final boolean l = locked;
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (isFinishing()) return;
                                if (l) unlockPdf(uri);
                                else showError(message);
                            }
                        });
                    }
                }).start();
            }

            @Override
            public void onLocked() {
                unlockPdf(uri);
            }
        });
    }

    /** Cópia de exibição com as anotações desenhadas (null se o PDF não tem nenhuma). */
    private File flatCopy(Uri uri, long limit) {
        File f = Flat.of(this, uri, limit);
        if (f != null) {
            synchronized (privateFiles) {
                privateFiles.add(f);
            }
        }
        return f;
    }

    /** PDF grande: abre na hora e, se houver carimbos ou assinaturas, troca pela cópia de exibição. */
    private void flattenLater(final Uri uri) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                final File flat = flatCopy(uri, Flat.MAX);
                if (flat == null) return;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || unlocked) {
                            flat.delete();
                            return;
                        }
                        final Uri fu = Uri.fromFile(flat);
                        PdfDoc.open(ViewerActivity.this, fu, new PdfDoc.OpenCallback() {
                            @Override
                            public void onOpened(PdfDoc d) {
                                if (isFinishing() || doc == null || d.count != doc.count) {
                                    d.close();
                                    return;
                                }
                                PdfDoc old = doc;
                                doc = d;
                                d.onSizesChanged = old.onSizesChanged;
                                pdfView.replaceDocument(d);
                                old.close();
                                openUri = fu;
                                textIndex = null;
                            }

                            @Override
                            public void onError(String message) {
                            }

                            @Override
                            public void onLocked() {
                            }
                        });
                    }
                });
            }
        });
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /** PDF protegido: pede a senha e abre uma cópia temporária, apagada ao fechar. */
    private void unlockPdf(final Uri uri) {
        if (unlocked) {
            showError("Não foi possível abrir este PDF protegido.");
            return;
        }
        if (opening != null) opening.step("Documento protegido por senha");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] data = Files.read(ViewerActivity.this, uri);
                    final File plain = Unlock.tempFile(ViewerActivity.this);
                    synchronized (privateFiles) {
                        privateFiles.add(plain);
                    }
                    Unlock.open(ViewerActivity.this, data, name, plain, false);
                    data = null;
                    // a cópia aberta também recebe carimbos e assinaturas visíveis
                    if (plain.length() <= Flat.MAX) {
                        File flat = flatCopy(Uri.fromFile(plain), Flat.MAX);
                        if (flat != null && (!plain.delete() || !flat.renameTo(plain))) Files.copyFile(flat, plain);
                    }
                    step("Senha aceita. Abrindo…");
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                plain.delete();
                                return;
                            }
                            unlocked = true;
                            start(Uri.fromFile(plain), storedUri);
                        }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (t instanceof Unlock.Cancelled) {
                                finish();
                                return;
                            }
                            showError(t instanceof OutOfMemoryError ? "O documento é grande demais para a memória deste aparelho."
                                    : t.getMessage() != null ? t.getMessage() : "Não foi possível abrir o documento protegido.");
                        }
                    });
                }
            }
        }).start();
    }

    /** Exibe o documento aberto (PDF ou páginas desenhadas). */
    private void show(PdfDoc d) {
                if (isFinishing()) {
                    d.close();
                    return;
                }
                doc = d;
                d.onSizesChanged = new Runnable() {
                    @Override
                    public void run() {
                        pdfView.sizesChanged();
                    }
                };
                // as barras entram quando a tela de abertura termina
                if (opening != null && opening.getVisibility() == View.VISIBLE) {
                    opening.finish(new Runnable() {
                        @Override
                        public void run() {
                            showBars();
                        }
                    });
                } else showBars();
                int startPage = 0;
                if (storedUri != null) {
                    long size = "file".equals(srcUri.getScheme()) ? new File(srcUri.getPath()).length() : Files.size(ViewerActivity.this, srcUri);
                    entry = History.touch(ViewerActivity.this, storedUri, name, size);
                    entry.pages = d.count;
                    History.update(ViewerActivity.this, entry);
                    if (Prefs.resumeLastPage(ViewerActivity.this) && entry.lastPage < d.count) startPage = entry.lastPage;
                }
                seek.setMax(Math.max(0, d.count - 1));
                pdfView.setDocument(d, startPage);
                updatePage(startPage, d.count);
                if (startPage > 0) Ui.toast(ViewerActivity.this, "Continuando da página " + (startPage + 1));
    }

    private LinearLayout capsule() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setBackground(Ui.stroke(Ui.CARD, Ui.LINE, Math.max(1, Ui.dp(this, 0.8f)), Ui.dp(this, 30)));
        l.setElevation(Ui.dp(this, 10));
        return l;
    }

    private void buildUi() {
        getWindow().setStatusBarColor(Ui.VIEWER_BG);
        getWindow().setNavigationBarColor(Ui.VIEWER_BG);
        Snack.bottomOffsetDp = 110;
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.VIEWER_BG);
        pdfView = new PdfView(this);
        pdfView.setNight(Prefs.nightReading(this));
        root.addView(pdfView, new FrameLayout.LayoutParams(-1, -1));

        // cápsula superior
        topBar = capsule();
        topBar.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        ImageView back = Ui.circleButton(this, R.drawable.ic_back, Ui.CARD2, Ui.INK, 44, "Voltar");
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        topBar.addView(back);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 4), 0);
        titleView = Ui.text(this, "", 15.5f, Ui.INK, true);
        titleView.setSingleLine();
        titleView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        subtitleView = Ui.label(this, "Abrindo…", Ui.INK2);
        subtitleView.setPadding(0, Ui.dp(this, 5), 0, 0);
        titles.addView(titleView);
        titles.addView(subtitleView);
        topBar.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView search = Ui.iconButton(this, R.drawable.ic_search, Ui.INK, "Buscar");
        search.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                searchDialog();
            }
        });
        topBar.addView(search);
        final ImageView nightBtn = Ui.iconButton(this, R.drawable.ic_night, Ui.INK, "Modo noturno");
        nightBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean n = !pdfView.isNight();
                pdfView.setNight(n);
                Prefs.put(ViewerActivity.this, "night_reading", n);
                nightBtn.animate().rotationBy(360).setDuration(600).setInterpolator(Ui.EASE).start();
                Ui.toast(ViewerActivity.this, n ? "Modo noturno ligado" : "Modo noturno desligado");
            }
        });
        topBar.addView(nightBtn);
        final ImageView more = Ui.iconButton(this, R.drawable.ic_more, Ui.INK, "Mais opções");
        more.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                moreMenu(more);
            }
        });
        topBar.addView(more);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        int m = Ui.dp(this, 12);
        tlp.setMargins(m, m, m, 0);
        root.addView(topBar, tlp);
        pdfView.setTopInset(Ui.dp(this, 80));

        // cápsula inferior: página + régua
        bottomBar = capsule();
        bottomBar.setPadding(Ui.dp(this, 20), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        pageChip = Ui.display(this, "", 26);
        pageChip.setMinWidth(Ui.dp(this, 60));
        pageChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                goToDialog();
            }
        });
        bottomBar.addView(pageChip);
        seek = new SeekBar(this);
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.INK));
        seek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.INK3));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user && doc != null) {
                    pageChip.setText(Ui.rich((p + 1) + "*/" + doc.count + "*"));
                    pdfView.goToPage(p);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                seeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
            }
        });
        bottomBar.addView(seek, new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        blp.setMargins(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 16));
        root.addView(bottomBar, blp);

        pdfView.setListener(new PdfView.Listener() {
            @Override
            public void onPageChanged(int page, int count) {
                updatePage(page, count);
            }

            @Override
            public void onTap() {
                toggleBars();
            }
        });
        setContentView(root);
        // as barras entram depois da tela de abertura
        topBar.setTranslationY(-Ui.dp(this, 100));
        bottomBar.setTranslationY(Ui.dp(this, 120));
    }

    private void showOpening(Uri uri) {
        long size = -1;
        try {
            size = "file".equals(uri.getScheme()) ? new File(uri.getPath()).length() : Files.size(this, uri);
        } catch (Exception ignored) {
        }
        opening = new Opening(this, name, size);
        root.addView(opening, new FrameLayout.LayoutParams(-1, -1));
    }

    private void step(final String msg) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (opening != null) opening.step(msg);
            }
        });
    }

    private void showBars() {
        topBar.animate().translationY(0).setDuration(420).setStartDelay(0).setInterpolator(Ui.EASE).start();
        bottomBar.animate().translationY(0).setDuration(420).setStartDelay(40).setInterpolator(Ui.EASE).start();
    }

    private void updatePage(int page, int count) {
        subtitleView.setText(("Página " + (page + 1) + " de " + count).toUpperCase());
        pageChip.setText(Ui.rich((page + 1) + "*/" + count + "*"));
        if (!seeking) seek.setProgress(page);
        if (entry != null && entry.lastPage != page) {
            entry.lastPage = page;
        }
    }

    private void toggleBars() {
        barsVisible = !barsVisible;
        float dyTop = barsVisible ? 0 : -topBar.getHeight() - Ui.dp(this, 24);
        float dyBottom = barsVisible ? 0 : bottomBar.getHeight() + Ui.dp(this, 40);
        topBar.animate().translationY(dyTop).alpha(barsVisible ? 1f : 0f).setDuration(320).setInterpolator(Ui.EASE).start();
        bottomBar.animate().translationY(dyBottom).alpha(barsVisible ? 1f : 0f).setDuration(320).setInterpolator(Ui.EASE).start();
    }

    private void showError(String msg) {
        if (opening != null) opening.setVisibility(View.GONE);
        topBar.setTranslationY(0);
        subtitleView.setText("ERRO");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(Ui.dp(this, 28), 0, Ui.dp(this, 28), 0);
        box.addView(Ui.label(this, "Não foi possível abrir", Ui.ACCENT));
        TextView h = invalidFormat ? Ui.display(this, br.pdfleitor.core.InvalidFormat.HEADLINE + ".", 36)
                : Ui.display(this, "Algo deu\n*errado.*", 48);
        h.setPadding(0, Ui.dp(this, 14), 0, 0);
        box.addView(h);
        TextView t = Ui.text(this, msg, 16, Ui.INK2, false);
        t.setPadding(0, Ui.dp(this, 16), 0, 0);
        box.addView(t);
        TextView b = Ui.button(this, "Voltar", true);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        box.addView(b, Ui.lpMargins(-2, -2, 0, Ui.dp(this, 28), 0, 0));
        box.setBackgroundColor(Ui.BG);
        root.addView(box, new FrameLayout.LayoutParams(-1, -1));
        bottomBar.setVisibility(View.GONE);
        topBar.bringToFront();
        Ui.stagger(box, 80);
    }

    private void moreMenu(View anchor) {
        Ui.menu(this, name, new String[]{"Ir para página…", "Baixar", "Compartilhar", "Converter para outro formato", "Abrir em outro app", "Informações"}, new Ui.MenuCallback() {
            @Override
            public void onItem(int id) {
            switch (id) {
                case 1:
                    goToDialog();
                    break;
                case 2:
                    Download.start(ViewerActivity.this, srcUri, name, srcFormat.mime);
                    break;
                case 3:
                    if (srcUri != null) Files.share(ViewerActivity.this, shareableUri(), srcFormat.mime, name);
                    break;
                case 4: {
                    Intent i = new Intent(ViewerActivity.this, MainActivity.class);
                    i.setAction(MainActivity.ACTION_CONVERT);
                    i.setData(srcUri);
                    i.putExtra(EXTRA_NAME, name);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    startActivity(i);
                    break;
                }
                case 5: {
                    Intent i = new Intent(Intent.ACTION_VIEW);
                    i.setDataAndType(shareableUri(), srcFormat.mime);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try {
                        startActivity(Intent.createChooser(i, "Abrir com"));
                    } catch (Exception e) {
                        Ui.toast(ViewerActivity.this, "Nenhum outro app disponível.");
                    }
                    break;
                }
                case 6:
                    info();
                    break;
                default:
                    break;
            }
            }
        });
    }

    private Uri shareableUri() {
        if (srcUri != null && "file".equals(srcUri.getScheme())) return Files.shareUri(this, new File(srcUri.getPath()));
        return srcUri;
    }

    private void info() {
        if (doc == null) return;
        long size = "file".equals(srcUri.getScheme()) ? new File(srcUri.getPath()).length() : Files.size(this, srcUri);
        Sheet.facts(this, "Sobre este\n*documento*", new String[][]{
                {"Nome", name},
                {"Tipo", srcFormat.label},
                {"Páginas", String.valueOf(doc.count)},
                {"Tamanho", size > 0 ? Ui.size(size) : "—"},
                {"Formato", Math.round(doc.w[0] / 72f * 25.4f) + " × " + Math.round(doc.h[0] / 72f * 25.4f) + " mm"},
                {"Lendo", "Página " + (pdfView.getCurrentPage() + 1)}});
    }

    private void goToDialog() {
        if (doc == null) return;
        Sheet.input(this, "Ir para a\n*página*", "1 – " + doc.count, true, "Ir", new Sheet.TextCallback() {
            @Override
            public void onText(String s) {
                try {
                    pdfView.goToPage(Integer.parseInt(s) - 1);
                } catch (Exception ignored) {
                }
            }
        });
    }

    // ------------------------------------------------------------------ busca

    private void searchDialog() {
        if (doc == null) return;
        if (openUri == null) {
            Ui.toast(this, "Preparando a busca… tente de novo em alguns segundos.");
            return;
        }
        Sheet.input(this, "Buscar no\n*documento*", "Palavra ou frase", false, "Buscar", new Sheet.TextCallback() {
            @Override
            public void onText(String q) {
                runSearch(q);
            }
        });
    }

    static String fold(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase();
    }

    private void runSearch(final String query) {
        final Sheet progress = Sheet.loading(this, "Procurando \u201c" + query + "\u201d…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<int[]> hits = new ArrayList<int[]>();
                final List<String> snippets = new ArrayList<String>();
                String error = null;
                try {
                    if (textIndex == null) {
                        byte[] bytes = Files.read(ViewerActivity.this, openUri);
                        // PDF só com restrições (abre sem senha): a busca usa o conteúdo aberto
                        if (Unlock.isLocked(bytes)) bytes = Unlock.open(ViewerActivity.this, bytes, name, null, false).data;
                        textIndex = new PdfText(bytes);
                    }
                    if (textIndex.encrypted) error = "Este PDF é protegido e não permite busca de texto.";
                    String q = fold(query);
                    int total = 0;
                    for (int i = 0; i < textIndex.pageCount() && snippets.size() < 300; i++) {
                        String text = textIndex.pageText(i).replace('\n', ' ');
                        String f = fold(text);
                        int idx = f.indexOf(q);
                        while (idx >= 0 && snippets.size() < 300) {
                            total++;
                            int s = Math.max(0, idx - 40), e = Math.min(text.length(), idx + q.length() + 50);
                            String snip = (s > 0 ? "…" : "") + text.substring(s, Math.min(e, text.length())).trim() + (e < text.length() ? "…" : "");
                            hits.add(new int[]{i});
                            snippets.add("Pág. " + (i + 1) + "  ·  " + snip);
                            idx = f.indexOf(q, idx + q.length());
                        }
                    }
                } catch (Unlock.Cancelled c) {
                    error = "Busca cancelada.";
                } catch (Throwable t) {
                    error = "Não foi possível buscar: " + t.getMessage();
                }
                final String err = error;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        progress.dismiss();
                        if (isFinishing()) return;
                        if (err != null) {
                            Ui.toast(ViewerActivity.this, err);
                            return;
                        }
                        if (hits.isEmpty()) {
                            Sheet.info(ViewerActivity.this, "Nada\n*encontrado.*",
                                    "Nenhum resultado para \u201c" + query + "\u201d. Se o PDF for digitalizado (imagem), não há texto para buscar.");
                            return;
                        }
                        String[] heads = new String[snippets.size()];
                        String[] texts = new String[snippets.size()];
                        for (int k = 0; k < snippets.size(); k++) {
                            String sn = snippets.get(k);
                            int sep = sn.indexOf("  ·  ");
                            heads[k] = sn.substring(0, sep);
                            texts[k] = sn.substring(sep + 5);
                        }
                        Sheet.list(ViewerActivity.this, hits.size() + (hits.size() == 1 ? " resultado" : " resultados"),
                                "para \u201c" + query + "\u201d", heads, texts, new Ui.MenuCallback() {
                                    @Override
                                    public void onItem(int id) {
                                        pdfView.goToPage(hits.get(id - 1)[0]);
                                    }
                                });
                    }
                });
            }
        }).start();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        Download.onResult(this, req, res, data);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (entry != null) {
            entry.lastPage = pdfView.getCurrentPage();
            History.update(this, entry);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        pdfView.release();
        if (doc != null) doc.close();
        synchronized (privateFiles) {
            for (File f : privateFiles) {
                f.delete();
                new File(f.getPath() + ".part").delete();
            }
        }
    }
}
