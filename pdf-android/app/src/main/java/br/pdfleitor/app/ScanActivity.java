package br.pdfleitor.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import br.pdfleitor.core.scan.ImagePdf;

/**
 * Scanner de documentos: fotografa (câmera do aparelho, sem pedir permissão)
 * ou escolhe da galeria, acha a folha, deixa ajustar os cantos, endireita,
 * aplica o filtro e junta as páginas num PDF que vai direto para a biblioteca.
 */
public class ScanActivity extends Activity {

    private static final int REQ_CAMERA = 51, REQ_GALLERY = 52;

    /** Uma página digitalizada. */
    private static final class Page {
        File photo;   // foto original (para recortar de novo)
        File warped;  // página endireitada (sem filtro)
        float[] quad; // cantos na foto carregada
        int filter = ScanImage.DOCUMENT;
        Bitmap thumb;
    }

    private final List<Page> pages = new ArrayList<Page>();
    private final List<File> queue = new ArrayList<File>(); // fotos aguardando recorte
    private File session, pendingPhoto;
    private int current = -1;
    private int editing = -1; // índice da página em recorte (-1 = nova)
    private File cropPhoto;
    private Bitmap cropBmp, previewBmp;
    private boolean cropMode, busy, launched;
    private int counter;

    private FrameLayout root;
    private CropView cropView;
    private ImageView preview;
    private LinearLayout topBar, cropBar, pagesBar, thumbs, filters, pagesPanel;
    private TextView titleView, subtitleView, saveBtn;
    private View loading;

    public static void open(Activity a) {
        a.startActivity(new Intent(a, ScanActivity.class));
    }

    @Override
    protected void onCreate(Bundle state) {
        Ui.applyTheme(this);
        super.onCreate(state);
        getWindow().setStatusBarColor(0xFF101010);
        getWindow().setNavigationBarColor(0xFF101010);
        buildUi();
        if (state != null && state.getString("session") != null) {
            restore(state);
        } else {
            session = new File(Files.tempDir(this), "scan_" + System.currentTimeMillis());
            session.mkdirs();
        }
        if (pages.isEmpty() && !cropMode && pendingPhoto == null && !launched) {
            launched = true;
            startCamera();
        }
    }

    // ================================================================== estado

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("session", session.getPath());
        out.putBoolean("launched", launched);
        out.putInt("counter", counter);
        out.putInt("current", current);
        if (pendingPhoto != null) out.putString("pending", pendingPhoto.getPath());
        if (cropMode && cropPhoto != null) {
            out.putString("crop", cropPhoto.getPath());
            out.putInt("editing", editing);
            if (cropView.getWidth() > 0 && cropBmp != null) out.putFloatArray("cropQuad", cropView.getQuad());
        }
        ArrayList<String> photos = new ArrayList<String>(), warped = new ArrayList<String>(), q = new ArrayList<String>();
        int[] fl = new int[pages.size()];
        for (int i = 0; i < pages.size(); i++) {
            Page p = pages.get(i);
            photos.add(p.photo.getPath());
            warped.add(p.warped.getPath());
            fl[i] = p.filter;
            out.putFloatArray("quad" + i, p.quad);
        }
        out.putStringArrayList("photos", photos);
        out.putStringArrayList("warped", warped);
        out.putIntArray("filters", fl);
        for (File f : queue) q.add(f.getPath());
        out.putStringArrayList("queue", q);
    }

    private void restore(Bundle s) {
        session = new File(s.getString("session"));
        session.mkdirs();
        launched = s.getBoolean("launched");
        counter = s.getInt("counter");
        ArrayList<String> photos = s.getStringArrayList("photos"), warped = s.getStringArrayList("warped");
        int[] fl = s.getIntArray("filters");
        if (photos != null && warped != null) {
            for (int i = 0; i < photos.size(); i++) {
                Page p = new Page();
                p.photo = new File(photos.get(i));
                p.warped = new File(warped.get(i));
                p.quad = s.getFloatArray("quad" + i);
                if (fl != null && i < fl.length) p.filter = fl[i];
                if (p.warped.exists()) pages.add(p);
            }
        }
        ArrayList<String> q = s.getStringArrayList("queue");
        if (q != null) for (String f : q) queue.add(new File(f));
        if (s.getString("pending") != null) pendingPhoto = new File(s.getString("pending"));
        current = Math.min(s.getInt("current", 0), pages.size() - 1);
        String crop = s.getString("crop");
        if (crop != null && new File(crop).exists()) {
            openCrop(new File(crop), s.getInt("editing", -1), s.getFloatArray("cropQuad"));
        } else if (!pages.isEmpty()) {
            showPages(Math.max(0, current));
            for (int i = 0; i < pages.size(); i++) makeThumb(i);
        }
    }

    // ================================================================== interface

    private LinearLayout capsule() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setBackground(Ui.stroke(Ui.CARD, Ui.LINE, Math.max(1, Ui.dp(this, 0.8f)), Ui.dp(this, 30)));
        l.setElevation(Ui.dp(this, 10));
        return l;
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

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF101010);

        cropView = new CropView(this);
        cropView.setInsets(Ui.dp(this, 84), Ui.dp(this, 104));
        cropView.setVisibility(View.GONE);
        root.addView(cropView, new FrameLayout.LayoutParams(-1, -1));

        // ---- páginas: prévia grande + filtros + miniaturas
        pagesPanel = new LinearLayout(this);
        pagesPanel.setOrientation(LinearLayout.VERTICAL);
        pagesPanel.setPadding(0, Ui.dp(this, 88), 0, Ui.dp(this, 104));
        pagesPanel.setVisibility(View.GONE);
        preview = new ImageView(this);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pp = Ui.dp(this, 18);
        preview.setPadding(pp, Ui.dp(this, 6), pp, Ui.dp(this, 10));
        pagesPanel.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
        HorizontalScrollView fs = new HorizontalScrollView(this);
        fs.setHorizontalScrollBarEnabled(false);
        filters = new LinearLayout(this);
        filters.setOrientation(LinearLayout.HORIZONTAL);
        filters.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        fs.addView(filters);
        pagesPanel.addView(fs, Ui.lpMargins(-1, -2, 0, 0, 0, Ui.dp(this, 10)));
        int[] order = {ScanImage.DOCUMENT, ScanImage.ORIGINAL, ScanImage.GRAY, ScanImage.BW};
        for (final int f : order) {
            TextView chip = Ui.text(this, ScanImage.FILTER_NAMES[f], 13.5f, 0xFFFFFFFF, true);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine();
            chip.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
            chip.setTag(f);
            chip.setClickable(true);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    setFilter(f);
                }
            });
            filters.addView(chip, Ui.lpMargins(-2, Ui.dp(this, 36), 0, 0, Ui.dp(this, 8), 0));
        }
        HorizontalScrollView ts = new HorizontalScrollView(this);
        ts.setHorizontalScrollBarEnabled(false);
        thumbs = new LinearLayout(this);
        thumbs.setOrientation(LinearLayout.HORIZONTAL);
        thumbs.setGravity(Gravity.CENTER_VERTICAL);
        thumbs.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        ts.addView(thumbs);
        pagesPanel.addView(ts, new LinearLayout.LayoutParams(-1, Ui.dp(this, 78)));
        root.addView(pagesPanel, new FrameLayout.LayoutParams(-1, -1));

        // ---- barra superior
        topBar = capsule();
        topBar.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        ImageView back = Ui.circleButton(this, R.drawable.ic_back, Ui.CARD2, Ui.INK, 44, "Voltar");
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onBackPressed();
            }
        });
        topBar.addView(back);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 4), 0);
        titleView = Ui.text(this, "Digitalizar", 15.5f, Ui.INK, true);
        titleView.setSingleLine();
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        subtitleView = Ui.label(this, "Abrindo a câmera…", Ui.INK2);
        subtitleView.setPadding(0, Ui.dp(this, 5), 0, 0);
        titles.addView(titleView);
        titles.addView(subtitleView);
        topBar.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        saveBtn = Ui.button(this, "Salvar PDF", true, true);
        saveBtn.setVisibility(View.GONE);
        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
            }
        });
        topBar.addView(saveBtn);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        int m = Ui.dp(this, 12);
        tlp.setMargins(m, m, m, 0);
        root.addView(topBar, tlp);

        // ---- barra do recorte
        cropBar = capsule();
        cropBar.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6));
        cropBar.addView(tool(R.drawable.ic_camera, "Refazer", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                retake();
            }
        }), new LinearLayout.LayoutParams(0, -2, 1));
        cropBar.addView(tool(R.drawable.ic_rotate, "Girar", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                rotate();
            }
        }), new LinearLayout.LayoutParams(0, -2, 1));
        cropBar.addView(tool(R.drawable.ic_fit, "Folha toda", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (cropBmp != null) cropView.setQuad(ScanImage.full(cropBmp.getWidth(), cropBmp.getHeight(), 0f));
            }
        }), new LinearLayout.LayoutParams(0, -2, 1));
        TextView use = Ui.button(this, "Usar  →", true, true);
        use.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmCrop();
            }
        });
        cropBar.addView(use, Ui.lpMargins(-2, -2, Ui.dp(this, 6), 0, Ui.dp(this, 2), 0));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        blp.setMargins(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 16));
        cropBar.setVisibility(View.GONE);
        root.addView(cropBar, blp);

        // ---- barra das páginas
        pagesBar = capsule();
        pagesBar.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6));
        pagesBar.addView(tool(R.drawable.ic_camera, "+ Página", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startCamera();
            }
        }), new LinearLayout.LayoutParams(0, -2, 1));
        pagesBar.addView(tool(R.drawable.ic_image, "Galeria", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickGallery();
            }
        }), new LinearLayout.LayoutParams(0, -2, 1));
        pagesBar.addView(tool(R.drawable.ic_crop, "Recortar", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (current >= 0 && current < pages.size() && !busy) {
                    Page p = pages.get(current);
                    openCrop(p.photo, current, p.quad);
                }
            }
        }), new LinearLayout.LayoutParams(0, -2, 1));
        pagesBar.addView(tool(R.drawable.ic_delete, "Excluir", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                deletePage();
            }
        }), new LinearLayout.LayoutParams(0, -2, 1));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        plp.setMargins(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 16));
        pagesBar.setVisibility(View.GONE);
        root.addView(pagesBar, plp);

        // ---- carregando
        LinearLayout lb = new LinearLayout(this);
        lb.setOrientation(LinearLayout.VERTICAL);
        lb.setGravity(Gravity.CENTER);
        lb.setBackgroundColor(0xCC101010);
        lb.setClickable(true);
        TextView lt = Ui.text(this, "Processando…", 16, 0xFFFFFFFF, true);
        lb.addView(lt);
        lb.addView(new Widgets.LineLoader(this), Ui.lpMargins(Ui.dp(this, 140), Ui.dp(this, 3), 0, Ui.dp(this, 16), 0, 0));
        lb.setVisibility(View.GONE);
        loading = lb;
        root.addView(lb, new FrameLayout.LayoutParams(-1, -1));
        topBar.bringToFront();
        setContentView(root);
    }

    private void busy(boolean b, String msg) {
        busy = b;
        loading.setVisibility(b ? View.VISIBLE : View.GONE);
        if (b && msg != null) ((TextView) ((LinearLayout) loading).getChildAt(0)).setText(msg);
    }

    private void setMode(boolean crop) {
        cropMode = crop;
        cropView.setVisibility(crop ? View.VISIBLE : View.GONE);
        cropBar.setVisibility(crop ? View.VISIBLE : View.GONE);
        pagesPanel.setVisibility(crop ? View.GONE : View.VISIBLE);
        pagesBar.setVisibility(crop ? View.GONE : View.VISIBLE);
        saveBtn.setVisibility(crop || pages.isEmpty() ? View.GONE : View.VISIBLE);
        if (crop) {
            titleView.setText("Ajustar cantos");
            subtitleView.setText("ARRASTE OS PONTOS ATÉ AS BORDAS DA FOLHA");
        } else {
            titleView.setText("Digitalização");
        }
    }

    // ================================================================== captura

    private void startCamera() {
        if (busy) return;
        pendingPhoto = new File(session, "foto_" + (++counter) + ".jpg");
        Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        Uri out = FilesProvider.uriFor(this, pendingPhoto);
        i.putExtra(MediaStore.EXTRA_OUTPUT, out);
        i.setClipData(ClipData.newRawUri("foto", out));
        i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_CAMERA);
        } catch (Exception e) {
            pendingPhoto = null;
            Ui.toast(this, "Nenhum app de câmera disponível. Escolha uma foto da galeria.");
            pickGallery();
        }
    }

    private void pickGallery() {
        if (busy) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, REQ_GALLERY);
        } catch (Exception e) {
            Ui.toast(this, "Não há galeria ou gerenciador de arquivos disponível.");
            if (pages.isEmpty() && !cropMode) finish();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, final Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_CAMERA) {
            File f = pendingPhoto;
            pendingPhoto = null;
            if (res == RESULT_OK && f != null && f.exists() && f.length() > 0) {
                openCrop(f, -1, null);
            } else {
                if (f != null) f.delete();
                if (pages.isEmpty() && !cropMode) {
                    // sem foto: oferece a galeria antes de sair
                    showEmpty();
                }
            }
        } else if (req == REQ_GALLERY) {
            if (res != RESULT_OK || data == null) {
                if (pages.isEmpty() && !cropMode) showEmpty();
                return;
            }
            final List<Uri> uris = new ArrayList<Uri>();
            ClipData clip = data.getClipData();
            if (clip != null) for (int k = 0; k < clip.getItemCount(); k++) uris.add(clip.getItemAt(k).getUri());
            else if (data.getData() != null) uris.add(data.getData());
            if (uris.isEmpty()) return;
            busy(true, "Importando…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final List<File> got = new ArrayList<File>();
                    for (Uri u : uris) {
                        try {
                            File f = new File(session, "foto_" + (++counter) + ".jpg");
                            Files.copy(ScanActivity.this, u, f);
                            if (f.length() > 0) got.add(f);
                        } catch (Exception ignored) {
                        }
                    }
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            busy(false, null);
                            if (got.isEmpty()) {
                                Ui.toast(ScanActivity.this, "Não foi possível abrir a imagem.");
                                if (pages.isEmpty() && !cropMode) showEmpty();
                                return;
                            }
                            queue.addAll(got);
                            nextInQueue();
                        }
                    });
                }
            }).start();
        }
    }

    private void nextInQueue() {
        if (queue.isEmpty()) return;
        File f = queue.remove(0);
        openCrop(f, -1, null);
    }

    /** Nada capturado ainda: tela com as duas opções. */
    private void showEmpty() {
        titleView.setText("Digitalizar");
        subtitleView.setText("NENHUMA PÁGINA AINDA");
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(Ui.dp(this, 32), 0, Ui.dp(this, 32), 0);
        box.setBackgroundColor(0xFF101010);
        TextView h = Ui.display(this, "Digitalize um\n*documento.*", 40);
        h.setTextColor(0xFFFFFFFF);
        h.setGravity(Gravity.CENTER);
        box.addView(h);
        TextView t = Ui.text(this, "Fotografe uma folha ou escolha uma foto. O app acha as bordas, endireita e salva em PDF.", 15, 0xFFBDBDBD, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(this, 14), 0, 0);
        box.addView(t);
        TextView cam = Ui.button(this, "Abrir a câmera", true, true);
        cam.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                root.removeView(box);
                startCamera();
            }
        });
        box.addView(cam, Ui.lpMargins(-2, -2, 0, Ui.dp(this, 26), 0, 0));
        TextView gal = Ui.button(this, "Escolher da galeria", false);
        gal.setTextColor(0xFFFFFFFF);
        gal.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                root.removeView(box);
                pickGallery();
            }
        });
        box.addView(gal, Ui.lpMargins(-2, -2, 0, Ui.dp(this, 12), 0, 0));
        root.addView(box, new FrameLayout.LayoutParams(-1, -1));
        topBar.bringToFront();
    }

    // ================================================================== recorte

    private void openCrop(final File photo, final int index, final float[] knownQuad) {
        busy(true, "Procurando a folha…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                Bitmap b = null;
                float[] q = null;
                try {
                    b = ScanImage.load(photo, 2600);
                    if (b != null) q = knownQuad != null ? knownQuad : ScanImage.detect(b);
                } catch (Throwable ignored) {
                }
                final Bitmap bmp = b;
                final float[] quad = q;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        busy(false, null);
                        if (isFinishing()) return;
                        if (bmp == null || quad == null) {
                            Ui.toast(ScanActivity.this, "Não foi possível abrir a foto.");
                            if (!queue.isEmpty()) nextInQueue();
                            else if (pages.isEmpty()) showEmpty();
                            return;
                        }
                        if (cropBmp != null && cropBmp != bmp) cropBmp.recycle();
                        cropBmp = bmp;
                        cropPhoto = photo;
                        editing = index;
                        cropView.setImage(bmp, quad);
                        setMode(true);
                    }
                });
            }
        }).start();
    }

    private void retake() {
        if (busy) return;
        if (editing < 0 && cropPhoto != null) cropPhoto.delete();
        // ao refazer uma página existente, a nova foto a substitui
        replaceIndex = editing;
        if (cropBmp != null) cropBmp.recycle();
        cropBmp = null;
        cropPhoto = null;
        editing = -1;
        queue.clear();
        startCameraFromCrop();
    }

    private int replaceIndex = -1;

    private void startCameraFromCrop() {
        setMode(false);
        pagesPanel.setVisibility(pages.isEmpty() ? View.GONE : View.VISIBLE);
        pagesBar.setVisibility(pages.isEmpty() ? View.GONE : View.VISIBLE);
        startCamera();
    }

    private void rotate() {
        if (busy || cropBmp == null || cropPhoto == null) return;
        busy(true, "Girando…");
        final Bitmap src = cropBmp;
        final File photo = cropPhoto;
        new Thread(new Runnable() {
            @Override
            public void run() {
                Bitmap r = null;
                float[] q = null;
                try {
                    r = ScanImage.transform(src, 90, 1f);
                    // grava já girada (sem EXIF) para as próximas leituras
                    OutputStream os = new BufferedOutputStream(new FileOutputStream(photo));
                    r.compress(Bitmap.CompressFormat.JPEG, 93, os);
                    os.close();
                    q = ScanImage.detect(r);
                } catch (Throwable ignored) {
                }
                final Bitmap bmp = r;
                final float[] quad = q;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        busy(false, null);
                        if (bmp == null || quad == null) return;
                        cropBmp = bmp;
                        cropView.setImage(bmp, quad);
                    }
                });
            }
        }).start();
    }

    private void confirmCrop() {
        if (busy || cropBmp == null) return;
        final float[] quad = cropView.getQuad();
        final Bitmap src = cropBmp;
        final File photo = cropPhoto;
        final int index = editing >= 0 ? editing : replaceIndex;
        replaceIndex = -1;
        busy(true, "Endireitando a página…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                Page p = null;
                try {
                    Bitmap page = ScanImage.warp(src, quad);
                    File out = new File(session, "pagina_" + System.nanoTime() + ".jpg");
                    OutputStream os = new BufferedOutputStream(new FileOutputStream(out));
                    page.compress(Bitmap.CompressFormat.JPEG, 93, os);
                    os.close();
                    page.recycle();
                    p = new Page();
                    p.photo = photo;
                    p.warped = out;
                    p.quad = quad;
                } catch (Throwable ignored) {
                }
                final Page np = p;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        busy(false, null);
                        if (isFinishing()) return;
                        if (np == null) {
                            Ui.toast(ScanActivity.this, "Não foi possível processar a foto (memória insuficiente).");
                            return;
                        }
                        int at;
                        if (index >= 0 && index < pages.size()) {
                            Page old = pages.get(index);
                            np.filter = old.filter;
                            old.warped.delete();
                            if (!old.photo.equals(np.photo)) old.photo.delete();
                            pages.set(index, np);
                            at = index;
                        } else {
                            if (!pages.isEmpty()) np.filter = pages.get(pages.size() - 1).filter;
                            pages.add(np);
                            at = pages.size() - 1;
                        }
                        cropBmp.recycle();
                        cropBmp = null;
                        cropPhoto = null;
                        editing = -1;
                        makeThumb(at);
                        if (!queue.isEmpty()) {
                            current = at;
                            nextInQueue();
                        } else showPages(at);
                    }
                });
            }
        }).start();
    }

    // ================================================================== páginas

    private void showPages(int index) {
        setMode(false);
        current = Math.max(0, Math.min(pages.size() - 1, index));
        rebuildThumbs();
        loadPreview();
    }

    private void updateHeader() {
        if (cropMode) return;
        subtitleView.setText(pages.isEmpty() ? "NENHUMA PÁGINA" : ("PÁGINA " + (current + 1) + " DE " + pages.size()));
        saveBtn.setVisibility(pages.isEmpty() ? View.GONE : View.VISIBLE);
        int f = current >= 0 && current < pages.size() ? pages.get(current).filter : -1;
        int rad = Ui.dp(this, 18);
        for (int i = 0; i < filters.getChildCount(); i++) {
            TextView chip = (TextView) filters.getChildAt(i);
            boolean sel = ((Integer) chip.getTag()) == f;
            chip.setBackground(sel ? Ui.rounded(Ui.ACCENT, rad) : Ui.stroke(0x00000000, 0x66FFFFFF, Math.max(1, Ui.dp(this, 1)), rad));
            chip.setTextColor(sel ? Ui.ON_ACCENT : 0xFFFFFFFF);
        }
    }

    private void rebuildThumbs() {
        thumbs.removeAllViews();
        for (int i = 0; i < pages.size(); i++) {
            final int idx = i;
            FrameLayout cell = new FrameLayout(this);
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (pages.get(i).thumb != null) iv.setImageBitmap(pages.get(i).thumb);
            iv.setBackgroundColor(0xFF2A2A2A);
            int b = Ui.dp(this, 2.5f);
            cell.setPadding(b, b, b, b);
            cell.setBackground(Ui.rounded(i == current ? Ui.ACCENT : 0x00000000, Ui.dp(this, 6)));
            cell.addView(iv, new FrameLayout.LayoutParams(-1, -1));
            TextView n = Ui.label(this, String.valueOf(i + 1), 0xFFFFFFFF);
            n.setBackground(Ui.rounded(0xAA000000, Ui.dp(this, 8)));
            n.setPadding(Ui.dp(this, 6), Ui.dp(this, 3), Ui.dp(this, 6), Ui.dp(this, 3));
            FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
            nlp.setMargins(0, 0, Ui.dp(this, 4), Ui.dp(this, 4));
            cell.addView(n, nlp);
            cell.setClickable(true);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (busy || idx == current) return;
                    current = idx;
                    rebuildThumbs();
                    loadPreview();
                }
            });
            thumbs.addView(cell, Ui.lpMargins(Ui.dp(this, 52), Ui.dp(this, 70), 0, 0, Ui.dp(this, 8), 0));
        }
        updateHeader();
    }

    private static Bitmap decodeSmall(File f, int maxSide) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0) return null;
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        return BitmapFactory.decodeFile(f.getPath(), o2);
    }

    private void makeThumb(final int index) {
        if (index < 0 || index >= pages.size()) return;
        final Page p = pages.get(index);
        final int filter = p.filter;
        new Thread(new Runnable() {
            @Override
            public void run() {
                Bitmap t = null;
                try {
                    Bitmap s = decodeSmall(p.warped, 260);
                    if (s != null) {
                        t = ScanImage.filter(s, filter);
                        s.recycle();
                    }
                } catch (Throwable ignored) {
                }
                final Bitmap thumb = t;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (thumb == null || isFinishing()) return;
                        p.thumb = thumb;
                        if (!cropMode) rebuildThumbs();
                    }
                });
            }
        }).start();
    }

    private int previewToken;

    private void loadPreview() {
        updateHeader();
        if (current < 0 || current >= pages.size()) {
            preview.setImageBitmap(null);
            return;
        }
        final Page p = pages.get(current);
        final int filter = p.filter;
        final int token = ++previewToken;
        new Thread(new Runnable() {
            @Override
            public void run() {
                Bitmap b = null;
                try {
                    Bitmap s = decodeSmall(p.warped, 1400);
                    if (s != null) {
                        b = ScanImage.filter(s, filter);
                        s.recycle();
                    }
                } catch (Throwable ignored) {
                }
                final Bitmap bmp = b;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (token != previewToken || isFinishing() || bmp == null) return;
                        preview.setImageBitmap(bmp);
                        if (previewBmp != null && previewBmp != bmp) previewBmp.recycle();
                        previewBmp = bmp;
                    }
                });
            }
        }).start();
    }

    private void setFilter(int f) {
        if (busy || current < 0 || current >= pages.size()) return;
        Page p = pages.get(current);
        if (p.filter == f) return;
        p.filter = f;
        loadPreview();
        makeThumb(current);
    }

    private void deletePage() {
        if (busy || current < 0 || current >= pages.size()) return;
        Sheet.confirm(this, "Excluir esta\n*página?*", "A página " + (current + 1) + " sai da digitalização.", "Excluir", true, new Runnable() {
            @Override
            public void run() {
                Page p = pages.remove(current);
                p.warped.delete();
                p.photo.delete();
                if (pages.isEmpty()) {
                    pagesPanel.setVisibility(View.GONE);
                    pagesBar.setVisibility(View.GONE);
                    saveBtn.setVisibility(View.GONE);
                    showEmpty();
                } else showPages(Math.min(current, pages.size() - 1));
            }
        });
    }

    // ================================================================== salvar

    private void save() {
        if (busy || pages.isEmpty()) return;
        busy(true, "Gerando o PDF…");
        final List<Page> list = new ArrayList<Page>(pages);
        new Thread(new Runnable() {
            @Override
            public void run() {
                File out = null;
                String err = null;
                try {
                    String name = "Digitalização " + new SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.ROOT).format(new Date());
                    out = Files.uniqueFile(Files.libraryDir(ScanActivity.this), name, "pdf");
                    OutputStream os = new BufferedOutputStream(new FileOutputStream(out));
                    try {
                        ImagePdf pdf = new ImagePdf(os);
                        for (int i = 0; i < list.size(); i++) {
                            final int n = i + 1;
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    ((TextView) ((LinearLayout) loading).getChildAt(0)).setText("Gerando o PDF… página " + n + " de " + list.size());
                                }
                            });
                            Page p = list.get(i);
                            Bitmap full = BitmapFactory.decodeFile(p.warped.getPath());
                            if (full == null) continue;
                            Bitmap f = ScanImage.filter(full, p.filter);
                            full.recycle();
                            ByteArrayOutputStream bos = new ByteArrayOutputStream();
                            f.compress(Bitmap.CompressFormat.JPEG, p.filter == ScanImage.ORIGINAL ? 85 : 80, bos);
                            pdf.addPage(bos.toByteArray(), f.getWidth(), f.getHeight());
                            f.recycle();
                        }
                        pdf.finish(name);
                    } finally {
                        os.close();
                    }
                } catch (Throwable t) {
                    err = t instanceof OutOfMemoryError ? "Memória insuficiente para gerar o PDF." : "Não foi possível salvar: " + t.getMessage();
                    if (out != null) out.delete();
                    out = null;
                }
                final File file = out;
                final String error = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        busy(false, null);
                        if (isFinishing()) return;
                        if (file == null) {
                            Ui.toast(ScanActivity.this, error != null ? error : "Não foi possível salvar.");
                            return;
                        }
                        Uri u = Uri.fromFile(file);
                        History.Entry e = History.touch(ScanActivity.this, u.toString(), file.getName(), file.length());
                        e.pages = list.size();
                        History.update(ScanActivity.this, e);
                        if (Prefs.saveToDownloads(ScanActivity.this)) {
                            new Thread(new Runnable() {
                                @Override
                                public void run() {
                                    Files.saveToDownloads(getApplicationContext(), file);
                                }
                            }).start();
                        }
                        Files.deleteRecursive(session);
                        ViewerActivity.open(ScanActivity.this, u, file.getName());
                        finish();
                    }
                });
            }
        }).start();
    }

    @Override
    public void onBackPressed() {
        if (busy) return;
        if (cropMode && !pages.isEmpty()) {
            // cancela o recorte e volta às páginas
            if (editing < 0 && cropPhoto != null) cropPhoto.delete();
            queue.clear();
            if (cropBmp != null) cropBmp.recycle();
            cropBmp = null;
            cropPhoto = null;
            editing = -1;
            showPages(current);
            return;
        }
        if (!pages.isEmpty()) {
            Sheet.confirm(this, "Descartar a\n*digitalização?*", pages.size() == 1 ? "A página digitalizada será perdida."
                    : "As " + pages.size() + " páginas digitalizadas serão perdidas.", "Descartar", true, new Runnable() {
                @Override
                public void run() {
                    Files.deleteRecursive(session);
                    finish();
                }
            });
            return;
        }
        Files.deleteRecursive(session);
        super.onBackPressed();
    }
}
