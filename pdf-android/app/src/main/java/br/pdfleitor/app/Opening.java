package br.pdfleitor.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import br.pdfleitor.core.Format;
import br.pdfleitor.core.Util;

/**
 * Tela de abertura de um documento: etiqueta do tipo, nome, tipo/tamanho e uma
 * barra de progresso que acompanha as etapas reais (leitura, paginação, desenho).
 */
final class Opening extends FrameLayout {

    private final Widgets.FileTag tag;
    private final TextView nameView, typeView, stepView, pctView;
    private final Bar bar;
    private float shown, target;
    private ValueAnimator anim;
    private boolean finished;
    private long shownAt;
    /** Tempo mínimo na tela para o nome, o tipo e a barra serem percebidos (ms). */
    private static final long MIN_SHOWN = 750;

    Opening(Context c, String name, long size) {
        super(c);
        setBackgroundColor(Ui.BG);
        setClickable(true);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = Ui.dp(c, 32);
        col.setPadding(pad, 0, pad, 0);

        String ext = name == null ? "" : Util.extension(name);
        tag = new Widgets.FileTag(c, ext.length() > 0 ? ext : "doc");
        col.addView(tag, new LinearLayout.LayoutParams(Ui.dp(c, 76), Ui.dp(c, 96)));

        nameView = Ui.display(c, name == null ? "Documento" : Util.baseName(name), 30);
        nameView.setGravity(Gravity.CENTER);
        nameView.setMaxLines(3);
        nameView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        col.addView(nameView, Ui.lpMargins(-1, -2, 0, Ui.dp(c, 26), 0, 0));

        typeView = Ui.label(c, describe(Format.fromName(name == null ? "" : name, null), ext) + (size > 0 ? "  ·  " + Ui.size(size) : ""), Ui.INK2);
        typeView.setGravity(Gravity.CENTER);
        col.addView(typeView, Ui.lpMargins(-1, -2, 0, Ui.dp(c, 12), 0, 0));

        bar = new Bar(c);
        col.addView(bar, Ui.lpMargins(-1, Ui.dp(c, 6), 0, Ui.dp(c, 40), 0, 0));

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        stepView = Ui.label(c, "Abrindo…", Ui.INK2);
        stepView.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(stepView, new LinearLayout.LayoutParams(0, -2, 1));
        pctView = Ui.label(c, "0%", Ui.INK);
        row.addView(pctView);
        col.addView(row, Ui.lpMargins(-1, -2, 0, Ui.dp(c, 12), 0, 0));

        addView(col, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        // visível já no primeiro quadro (só um leve movimento de entrada, sem atraso)
        float dy = Ui.dp(c, 10);
        for (int i = 0; i < col.getChildCount(); i++) {
            View v = col.getChildAt(i);
            v.setTranslationY(dy);
            v.animate().translationY(0).setDuration(320).setInterpolator(Ui.EASE).start();
        }
        shownAt = android.os.SystemClock.uptimeMillis();
        set(0.06f);
    }

    /** Nome do tipo por extenso. */
    static String describe(Format f, String ext) {
        String e = ext == null ? "" : ext.toLowerCase(Locale.ROOT);
        if (e.equals("dwg")) return "Planta do AutoCAD (DWG)";
        if (e.equals("dxf")) return "Planta CAD (DXF)";
        if (f == null) return e.length() > 0 ? "Arquivo ." + e : "Documento";
        switch (f) {
            case PDF: return "Documento PDF";
            case DOCX: return "Documento do Word";
            case XLSX: return "Planilha do Excel";
            case PPTX: return "Apresentação do PowerPoint";
            case ODT: return "Texto OpenDocument";
            case ODS: return "Planilha OpenDocument";
            case ODP: return "Apresentação OpenDocument";
            case EPUB: return "Livro digital EPUB";
            case RTF: return "Documento RTF";
            case CSV: return "Planilha CSV";
            case MD: return "Texto Markdown";
            case HTML: return "Página HTML";
            case TXT: return "Texto simples";
            default: return f.label;
        }
    }

    void setType(Format f, String ext, long size) {
        typeView.setText((describe(f, ext) + (size > 0 ? "  ·  " + Ui.size(size) : "")).toUpperCase(Locale.ROOT));
        if (f != null && (ext == null || ext.length() == 0)) tag.set(f.ext);
    }

    private static final Pattern PAGE_OF = Pattern.compile("(\\d+) de (\\d+)");

    /** Interpreta as mensagens dos motores de leitura como avanço da barra. */
    void step(String msg) {
        if (finished || msg == null) return;
        stepView.setText(msg.toUpperCase(Locale.ROOT));
        String m = msg.toLowerCase(Locale.ROOT);
        Matcher pm = PAGE_OF.matcher(m);
        if (pm.find()) {
            float a = Float.parseFloat(pm.group(1)), b = Math.max(1, Float.parseFloat(pm.group(2)));
            set(0.35f + 0.55f * Math.min(1, a / b));
        } else if (m.startsWith("lendo")) {
            set(Math.max(target, 0.18f));
        } else if (m.startsWith("montando") || m.startsWith("paginando")) {
            set(Math.max(target, 0.32f));
        } else {
            // etapa sem total conhecido: avança uma parte do que falta
            set(target + (0.9f - target) * 0.25f);
        }
    }

    void set(float t) {
        target = Math.max(target, Math.min(1f, t));
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(shown, target);
        anim.setDuration(260);
        anim.setInterpolator(Ui.EASE);
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                shown = (Float) a.getAnimatedValue();
                bar.invalidate();
                pctView.setText(Math.round(shown * 100) + "%");
            }
        });
        anim.start();
    }

    /** Completa a barra e some, chamando done em seguida (respeitando o tempo mínimo de exibição). */
    void finish(final Runnable done) {
        if (finished) return;
        finished = true;
        long elapsed = android.os.SystemClock.uptimeMillis() - shownAt;
        long fill = Math.max(220, MIN_SHOWN - elapsed - 120);
        stepView.setText("PRONTO");
        // a barra corre até 100% no tempo que falta
        target = 1f;
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(shown, 1f);
        anim.setDuration(fill);
        anim.setInterpolator(Ui.EASE_IN_OUT);
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                shown = (Float) a.getAnimatedValue();
                bar.invalidate();
                pctView.setText(Math.round(shown * 100) + "%");
            }
        });
        anim.start();
        postDelayed(new Runnable() {
            @Override
            public void run() {
                animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        setVisibility(View.GONE);
                        if (done != null) done.run();
                    }
                }).start();
            }
        }, fill + 100);
    }

    private final class Bar extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        Bar(Context c) {
            super(c);
            track.setColor(Ui.LINE);
            fill.setColor(Ui.ACCENT);
        }

        @Override
        protected void onDraw(Canvas c) {
            float h = getHeight(), w = getWidth(), rad = h / 2;
            r.set(0, 0, w, h);
            c.drawRoundRect(r, rad, rad, track);
            r.set(0, 0, Math.max(h, w * shown), h);
            c.drawRoundRect(r, rad, rad, fill);
        }
    }
}
