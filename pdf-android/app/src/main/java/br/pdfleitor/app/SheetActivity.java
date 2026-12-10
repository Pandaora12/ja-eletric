package br.pdfleitor.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

import br.pdfleitor.core.Format;
import br.pdfleitor.core.Util;
import br.pdfleitor.core.rich.Sheets;

/** Leitor de planilhas (Excel, ODS, CSV) com abas, grade e zoom. */
public class SheetActivity extends Activity {

    public static final String EXTRA_STORED = "stored";

    private SheetView sheetView;
    private TextView titleView, subtitleView;
    private LinearLayout tabs, bottomBar, topBar;
    private Opening opening;
    private FrameLayout root;
    private Sheets.Book book;
    private boolean invalidFormat;
    private Uri srcUri;
    private String name;
    private int current;

    static void open(Activity a, Uri uri, String name, String stored) {
        Intent i = new Intent(a, SheetActivity.class);
        i.setData(uri);
        i.putExtra(ViewerActivity.EXTRA_NAME, name);
        i.putExtra(EXTRA_STORED, stored);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        a.startActivity(i);
    }

    @Override
    protected void onCreate(Bundle state) {
        Ui.applyTheme(this);
        super.onCreate(state);
        FontBook.init(this);
        getWindow().setStatusBarColor(Ui.VIEWER_BG);
        getWindow().setNavigationBarColor(Ui.VIEWER_BG);
        srcUri = getIntent().getData();
        name = getIntent().getStringExtra(ViewerActivity.EXTRA_NAME);
        if (name == null && srcUri != null) name = Files.displayName(this, srcUri);
        buildUi();
        if (srcUri == null) {
            error("Nenhum arquivo informado.");
            return;
        }
        final String stored = getIntent().getStringExtra(EXTRA_STORED);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    step("Lendo o arquivo…");
                    byte[] data = Files.read(SheetActivity.this, srcUri);
                    if (Unlock.isLocked(data)) {
                        step("Documento protegido por senha");
                        data = Unlock.open(SheetActivity.this, data, name, null, false).data;
                        step("Senha aceita. Abrindo…");
                    }
                    if (Format.isLegacyOffice(data)) {
                        throw br.pdfleitor.core.InvalidFormat.legacy();
                    }
                    Format f = DocRender.detect(SheetActivity.this, srcUri, name, data);
                    if (f == null) throw br.pdfleitor.core.InvalidFormat.unknown();
                    if (!Format.matches(f, data)) throw br.pdfleitor.core.InvalidFormat.mismatch(f);
                    step("Montando as abas e células…");
                    final Sheets.Book b = SheetRender.read(data, f, name);
                    step("Calculando o layout…");
                    final long size = data.length;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) return;
                            book = b;
                            if (stored != null) {
                                History.Entry e = History.touch(SheetActivity.this, stored, name, size);
                                e.pages = b.sheets.size();
                                History.update(SheetActivity.this, e);
                            }
                            buildTabs();
                            show(0);
                            opening.finish(new Runnable() {
                                @Override
                                public void run() {
                                    topBar.animate().translationY(0).setDuration(420).setInterpolator(Ui.EASE).start();
                                }
                            });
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
                            invalidFormat = t instanceof br.pdfleitor.core.InvalidFormat;
                            error(t.getMessage() != null ? t.getMessage() : "Não foi possível abrir a planilha.");
                        }
                    });
                }
            }
        }).start();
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
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.VIEWER_BG);
        sheetView = new SheetView(this);
        sheetView.setInsets(Ui.dp(this, 80), Ui.dp(this, 84));
        root.addView(sheetView, new FrameLayout.LayoutParams(-1, -1));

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
        titleView = Ui.text(this, name == null ? "" : name, 15.5f, Ui.INK, true);
        titleView.setSingleLine();
        titleView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        subtitleView = Ui.label(this, "Abrindo…", Ui.INK2);
        subtitleView.setPadding(0, Ui.dp(this, 5), 0, 0);
        titles.addView(titleView);
        titles.addView(subtitleView);
        topBar.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        Widgets.FileTag tag = new Widgets.FileTag(this, Util.extension(name == null ? "xlsx" : name));
        topBar.addView(tag, Ui.lpMargins(Ui.dp(this, 26), Ui.dp(this, 32), 0, 0, Ui.dp(this, 4), 0));
        ImageView more = Ui.iconButton(this, R.drawable.ic_more, Ui.INK, "Mais opções");
        more.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                menu();
            }
        });
        topBar.addView(more);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        int m = Ui.dp(this, 12);
        tlp.setMargins(m, m, m, 0);
        root.addView(topBar, tlp);

        bottomBar = capsule();
        bottomBar.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        hs.addView(tabs);
        bottomBar.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        blp.setMargins(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 16));
        root.addView(bottomBar, blp);
        bottomBar.setVisibility(View.GONE);

        long size = -1;
        try {
            if (srcUri != null) size = "file".equals(srcUri.getScheme()) ? new java.io.File(srcUri.getPath()).length() : Files.size(this, srcUri);
        } catch (Exception ignored) {
        }
        opening = new Opening(this, name, size);
        opening.set(0.22f);
        root.addView(opening, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        topBar.setTranslationY(-Ui.dp(this, 100));
    }

    private void step(final String msg) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (opening != null) opening.step(msg);
            }
        });
    }

    private void buildTabs() {
        tabs.removeAllViews();
        if (book.sheets.size() > 1) bottomBar.setVisibility(View.VISIBLE);
        else sheetView.setInsets(Ui.dp(this, 80), 0);
        for (int i = 0; i < book.sheets.size(); i++) {
            final int idx = i;
            TextView t = Ui.text(this, book.sheets.get(i).name, 14, Ui.INK, true);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine();
            t.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
            t.setMinHeight(Ui.dp(this, 42));
            t.setClickable(true);
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    show(idx);
                }
            });
            tabs.addView(t, Ui.lpMargins(-2, Ui.dp(this, 42), i == 0 ? 0 : Ui.dp(this, 4), 0, 0, 0));
        }
    }

    private void show(int idx) {
        current = idx;
        Sheets.Sheet s = book.sheets.get(idx);
        sheetView.setSheet(s);
        int r = Math.max(0, s.maxRow + 1), c = Math.max(0, s.maxCol + 1);
        subtitleView.setText(((book.sheets.size() > 1 ? "Aba " + (idx + 1) + " de " + book.sheets.size() + "  ·  " : "")
                + r + (r == 1 ? " linha" : " linhas") + "  ·  " + c + (c == 1 ? " coluna" : " colunas")).toUpperCase());
        int rad = Ui.dp(this, 21);
        for (int i = 0; i < tabs.getChildCount(); i++) {
            TextView t = (TextView) tabs.getChildAt(i);
            boolean sel = i == idx;
            t.setBackground(sel ? Ui.rounded(Ui.INK, rad) : null);
            t.setTextColor(sel ? Ui.BG : Ui.INK2);
        }
    }

    private void menu() {
        if (srcUri == null) return;
        Ui.menu(this, name, new String[]{"Baixar", "Converter", "Compartilhar", "Abrir em outro app", "Informações"}, new Ui.MenuCallback() {
            @Override
            public void onItem(int id) {
                Uri share = "file".equals(srcUri.getScheme()) ? Files.shareUri(SheetActivity.this, new File(srcUri.getPath())) : srcUri;
                String mime = Files.mimeOf(name);
                switch (id - 1) {
                    case 0:
                        Download.start(SheetActivity.this, srcUri, name, mime);
                        break;
                    case 1: {
                        Intent i = new Intent(SheetActivity.this, MainActivity.class);
                        i.setAction(MainActivity.ACTION_CONVERT);
                        i.setData(srcUri);
                        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(i);
                        break;
                    }
                    case 2:
                        Files.share(SheetActivity.this, share, mime, name);
                        break;
                    case 3: {
                        Intent i = new Intent(Intent.ACTION_VIEW);
                        i.setDataAndType(share, mime);
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        try {
                            startActivity(Intent.createChooser(i, "Abrir com"));
                        } catch (Exception e) {
                            Ui.toast(SheetActivity.this, "Nenhum outro app disponível.");
                        }
                        break;
                    }
                    case 4:
                        if (book != null) {
                            Sheets.Sheet s = book.sheets.get(current);
                            Sheets.Sheet sh = s;
                            Sheet.facts(SheetActivity.this, "Sobre esta\n*planilha*", new String[][]{
                                    {"Nome", name},
                                    {"Abas", String.valueOf(book.sheets.size())},
                                    {"Aba atual", sh.name},
                                    {"Células", String.valueOf(sh.cells.size())},
                                    {"Mesclagens", String.valueOf(sh.merges.size())}});
                        }
                        break;
                    default:
                        break;
                }
            }
        });
    }

    private void error(String msg) {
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
        topBar.bringToFront();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        Download.onResult(this, req, res, data);
    }
}
