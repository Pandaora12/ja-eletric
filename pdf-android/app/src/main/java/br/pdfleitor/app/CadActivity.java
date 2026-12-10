package br.pdfleitor.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;

import br.pdfleitor.core.Format;
import br.pdfleitor.core.Util;
import br.pdfleitor.core.cad.Cad;
import br.pdfleitor.core.cad.CadScene;

/** Leitor de plantas (AutoCAD DWG e DXF): zoom, arrastar, camadas e fundo claro/escuro. */
public class CadActivity extends Activity {

    private CadView cadView;
    private boolean invalidFormat;
    private TextView titleView, subtitleView;
    private LinearLayout topBar, bottomBar;
    private FrameLayout root;
    private Opening opening;
    private Uri srcUri;
    private String name;
    private Format format = Format.DWG;
    private Cad cad;
    private CadScene scene;
    private boolean barsVisible = true;

    static void open(Activity a, Uri uri, String name, String stored) {
        Intent i = new Intent(a, CadActivity.class);
        i.setData(uri);
        i.putExtra(ViewerActivity.EXTRA_NAME, name);
        i.putExtra(SheetActivity.EXTRA_STORED, stored);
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
        final String stored = getIntent().getStringExtra(SheetActivity.EXTRA_STORED);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    step("Lendo o arquivo…");
                    byte[] data = Files.read(CadActivity.this, srcUri);
                    Format f = Format.sniff(data, Format.fromName(name, null));
                    if (f == null || !f.isCad()) f = Format.DWG;
                    format = f;
                    step(f == Format.DWG ? "Decodificando o desenho (" + br.pdfleitor.core.cad.DwgReader.versionName(data) + ")…" : "Lendo o DXF…");
                    final Cad c = f == Format.DXF ? br.pdfleitor.core.cad.DxfReader.read(data) : br.pdfleitor.core.cad.DwgReader.read(data);
                    step("Montando blocos, camadas e cotas…");
                    final CadScene sc = CadScene.build(c);
                    if (sc.batches.isEmpty() && sc.fills.isEmpty() && sc.texts.isEmpty()) {
                        throw new IllegalStateException("A planta não tem elementos visíveis no espaço do modelo.");
                    }
                    final long size = data.length;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) return;
                            cad = c;
                            scene = sc;
                            if (stored != null) {
                                History.Entry e = History.touch(CadActivity.this, stored, name, size);
                                e.pages = 1;
                                History.update(CadActivity.this, e);
                            }
                            cadView.setScene(sc, FontBook.get("Arial", false, false));
                            subtitleView.setText((c.version + "  ·  " + sc.layerNames.size()
                                    + (sc.layerNames.size() == 1 ? " camada" : " camadas")).toUpperCase());
                            opening.finish(new Runnable() {
                                @Override
                                public void run() {
                                    topBar.animate().translationY(0).setDuration(420).setInterpolator(Ui.EASE).start();
                                    bottomBar.animate().translationY(0).setDuration(420).setStartDelay(40).setInterpolator(Ui.EASE).start();
                                }
                            });
                            if (sc.truncated) Snack.show(CadActivity.this, "Planta muito grande: parte dos detalhes foi simplificada.");
                        }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            invalidFormat = t instanceof br.pdfleitor.core.InvalidFormat;
                            error(t instanceof OutOfMemoryError ? "A planta é grande demais para a memória deste aparelho."
                                    : t.getMessage() != null ? t.getMessage() : "Não foi possível abrir a planta.");
                        }
                    });
                }
            }
        }).start();
    }

    private void step(final String msg) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (opening != null) opening.step(msg);
            }
        });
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
        root.setBackgroundColor(CadPainter.DARK_BG);
        cadView = new CadView(this);
        cadView.setDark(Prefs.get(this, "cad_dark", true));
        cadView.setInsets(Ui.dp(this, 80), Ui.dp(this, 84));
        cadView.setListener(new CadView.Listener() {
            @Override
            public void onTap() {
                toggleBars();
            }
        });
        root.addView(cadView, new FrameLayout.LayoutParams(-1, -1));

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
        Widgets.FileTag tag = new Widgets.FileTag(this, Util.extension(name == null ? "dwg" : name));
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

        // barra inferior: ajustar, camadas, fundo
        bottomBar = capsule();
        bottomBar.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6));
        bottomBar.addView(tool(R.drawable.ic_fit, "Ajustar", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cadView.fit();
            }
        }), new LinearLayout.LayoutParams(0, -2, 1));
        bottomBar.addView(tool(R.drawable.ic_layers, "Camadas", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                layers();
            }
        }), new LinearLayout.LayoutParams(0, -2, 1));
        bottomBar.addView(tool(R.drawable.ic_night, "Fundo", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean d = !cadView.isDark();
                cadView.setDark(d);
                root.setBackgroundColor(d ? CadPainter.DARK_BG : CadPainter.LIGHT_BG);
                Prefs.put(CadActivity.this, "cad_dark", d);
                Ui.toast(CadActivity.this, d ? "Fundo escuro (como no AutoCAD)" : "Fundo branco (como no papel)");
            }
        }), new LinearLayout.LayoutParams(0, -2, 1));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        blp.setMargins(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 16));
        root.addView(bottomBar, blp);

        long size = -1;
        try {
            if (srcUri != null) size = "file".equals(srcUri.getScheme()) ? new File(srcUri.getPath()).length() : Files.size(this, srcUri);
        } catch (Exception ignored) {
        }
        opening = new Opening(this, name, size);
        opening.setType(null, Util.extension(name == null ? "dwg" : name), size);
        opening.set(0.12f);
        root.addView(opening, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        topBar.setTranslationY(-Ui.dp(this, 100));
        bottomBar.setTranslationY(Ui.dp(this, 120));
    }

    private View tool(int icon, String label, View.OnClickListener l) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        b.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(Ui.icon(this, icon, Ui.INK));
        b.addView(iv, new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
        TextView t = Ui.label(this, label, Ui.INK2);
        t.setPadding(0, Ui.dp(this, 5), 0, 0);
        b.addView(t);
        b.setBackground(Ui.ripple(null, Ui.dp(this, 22)));
        b.setClickable(true);
        b.setContentDescription(label);
        b.setOnClickListener(l);
        return b;
    }

    private void toggleBars() {
        barsVisible = !barsVisible;
        float dyTop = barsVisible ? 0 : -topBar.getHeight() - Ui.dp(this, 24);
        float dyBottom = barsVisible ? 0 : bottomBar.getHeight() + Ui.dp(this, 40);
        topBar.animate().translationY(dyTop).alpha(barsVisible ? 1f : 0f).setDuration(320).setInterpolator(Ui.EASE).start();
        bottomBar.animate().translationY(dyBottom).alpha(barsVisible ? 1f : 0f).setDuration(320).setInterpolator(Ui.EASE).start();
    }

    /** Painel de camadas: liga/desliga cada uma. */
    private void layers() {
        if (scene == null) return;
        final Sheet s = new Sheet(this, "Camadas\n*da planta*", scene.layerNames.size() + " camadas · toque para mostrar ou esconder");
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        sv.addView(col);
        for (int i = 0; i < scene.layerNames.size(); i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8));
            View dot = new View(this);
            Cad.Layer l = cad.layersByName.get(scene.layerNames.get(i).toUpperCase());
            int col0 = l == null ? 0xFF888888 : l.rgb != 0 ? l.rgb : 0xFF000000 | Cad.aci(l.color);
            if ((col0 & 0xFFFFFF) == 0xFFFFFF) col0 = Ui.INK;
            dot.setBackground(Ui.rounded(col0, Ui.dp(this, 6)));
            row.addView(dot, Ui.lpMargins(Ui.dp(this, 12), Ui.dp(this, 12), 0, 0, Ui.dp(this, 14), 0));
            TextView t = Ui.text(this, scene.layerNames.get(i), 15, Ui.INK, false);
            t.setSingleLine();
            t.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
            Switch sw = new Switch(this);
            sw.setChecked(scene.layerOn[i]);
            sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton b, boolean on) {
                    scene.layerOn[idx] = on;
                    cadView.refresh();
                }
            });
            row.addView(sw);
            if (i > 0) col.addView(Ui.divider(this));
            col.addView(row);
        }
        int max = (int) (getResources().getDisplayMetrics().heightPixels * 0.55f);
        s.body().addView(new Sheet.MaxHeight(this, sv, max));
        s.show();
    }

    private void menu() {
        if (srcUri == null) return;
        Ui.menu(this, name, new String[]{"Baixar", "Converter para PDF ou imagem", "Compartilhar", "Abrir em outro app", "Informações"}, new Ui.MenuCallback() {
            @Override
            public void onItem(int id) {
                Uri share = "file".equals(srcUri.getScheme()) ? Files.shareUri(CadActivity.this, new File(srcUri.getPath())) : srcUri;
                String mime = format.mime;
                switch (id) {
                    case 1:
                        Download.start(CadActivity.this, srcUri, name, mime);
                        break;
                    case 2: {
                        Intent i = new Intent(CadActivity.this, MainActivity.class);
                        i.setAction(MainActivity.ACTION_CONVERT);
                        i.setData(srcUri);
                        i.putExtra(ViewerActivity.EXTRA_NAME, name);
                        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(i);
                        break;
                    }
                    case 3:
                        Files.share(CadActivity.this, share, mime, name);
                        break;
                    case 4: {
                        Intent i = new Intent(Intent.ACTION_VIEW);
                        i.setDataAndType(share, mime);
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        try {
                            startActivity(Intent.createChooser(i, "Abrir com"));
                        } catch (Exception e) {
                            Ui.toast(CadActivity.this, "Nenhum outro app disponível.");
                        }
                        break;
                    }
                    case 5:
                        if (cad != null && scene != null) {
                            int segs = 0;
                            for (CadScene.Batch b : scene.batches) segs += b.n / 4;
                            Sheet.facts(CadActivity.this, "Sobre esta\n*planta*", new String[][]{
                                    {"Nome", name},
                                    {"Formato", cad.version},
                                    {"Camadas", String.valueOf(scene.layerNames.size())},
                                    {"Blocos", String.valueOf(Math.max(cad.blocks.size(), cad.blocksByName.size()))},
                                    {"Elementos", String.valueOf(scene.entityCount)},
                                    {"Textos", String.valueOf(scene.texts.size())}});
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

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cadView.release();
    }
}
