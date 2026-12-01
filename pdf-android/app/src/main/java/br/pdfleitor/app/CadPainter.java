package br.pdfleitor.app;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.util.ArrayList;
import java.util.List;

import br.pdfleitor.core.cad.CadScene;

/**
 * Desenha uma planta (CadScene) num Canvas: usado pela tela, pelas miniaturas
 * e pela exportação para PDF/imagem. A transformação vai do sistema da cena
 * (Y para cima) para a tela (Y para baixo): tela = (x·s + tx, −y·s + ty).
 */
final class CadPainter {

    static final int DARK_BG = 0xFF1C2128, LIGHT_BG = 0xFFFFFFFF;
    /** Altura de maiúsculas / tamanho da fonte (Liberation Sans). */
    private static final float CAP = 0.69f;

    private final CadScene scene;
    private final Paint line = new Paint(), fill = new Paint(), text = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private Path[] paths;
    private final Matrix m = new Matrix();
    private final float[] pt = new float[2];

    CadPainter(CadScene scene, Typeface tf) {
        this.scene = scene;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.BUTT);
        fill.setStyle(Paint.Style.FILL);
        text.setTypeface(tf != null ? tf : Typeface.SANS_SERIF);
    }

    private void buildPaths() {
        paths = new Path[scene.fills.size()];
        for (int i = 0; i < paths.length; i++) {
            CadScene.Fill f = scene.fills.get(i);
            Path p = new Path();
            p.setFillType(Path.FillType.EVEN_ODD);
            for (float[] l : f.loops) {
                if (l.length < 6) continue;
                p.moveTo(l[0], l[1]);
                for (int k = 2; k + 1 < l.length; k += 2) p.lineTo(l[k], l[k + 1]);
                p.close();
            }
            paths[i] = p;
        }
    }

    static int color(int c, boolean dark) {
        if (c == CadScene.FG) return dark ? 0xFFF2F2F2 : 0xFF000000;
        if (!dark) {
            // cores muito claras ficam ilegíveis no papel branco
            int r = Color.red(c), g = Color.green(c), b = Color.blue(c);
            float lum = 0.299f * r + 0.587f * g + 0.114f * b;
            if (lum > 165) {
                float k = 0.68f;
                return Color.rgb((int) (r * k), (int) (g * k), (int) (b * k));
            }
        }
        return c | 0xFF000000;
    }

    /**
     * Desenha a cena. s = pixels por unidade; (tx, ty) = deslocamento;
     * lineWidth em pixels; visible = área da tela (para descartar textos fora dela).
     */
    void draw(Canvas c, float s, float tx, float ty, boolean dark, float lineWidth, RectF visible) {
        c.drawColor(dark ? DARK_BG : LIGHT_BG);
        if (paths == null) buildPaths();
        boolean[] on = scene.layerOn;
        m.reset();
        m.setValues(new float[]{s, 0, tx, 0, -s, ty, 0, 0, 1});
        c.save();
        c.concat(m);
        // áreas preenchidas
        fill.setAntiAlias(true);
        for (int i = 0; i < paths.length; i++) {
            CadScene.Fill f = scene.fills.get(i);
            if (on != null && f.layer < on.length && !on[f.layer]) continue;
            fill.setColor(color(f.color, dark));
            c.drawPath(paths[i], fill);
        }
        // linhas
        line.setAntiAlias(lineWidth > 0.9f);
        line.setStrokeWidth(lineWidth / s);
        for (CadScene.Batch b : scene.batches) {
            if (on != null && b.layer < on.length && !on[b.layer]) continue;
            line.setColor(color(b.color, dark));
            c.drawLines(b.segs, 0, b.n, line);
        }
        c.restore();
        // textos (no espaço da tela, nítidos)
        for (CadScene.Label l : scene.texts) {
            if (on != null && l.layer < on.length && !on[l.layer]) continue;
            float hpx = l.h * s;
            if (hpx < 1.5f) continue;
            float x = l.x * s + tx, y = -l.y * s + ty;
            float reach = hpx * 4 + (l.rectW > 0 ? l.rectW * s : hpx * l.text.length() * l.wf);
            if (visible != null && (x + reach < visible.left || x - reach > visible.right || y + reach < visible.top || y - reach > visible.bottom))
                continue;
            drawLabel(c, l, x, y, hpx, s, dark);
        }
    }

    private void drawLabel(Canvas c, CadScene.Label l, float x, float y, float hpx, float s, boolean dark) {
        text.setColor(color(l.color, dark));
        text.setTextSize(hpx / CAP);
        float wf = l.wf > 0 ? l.wf : 1;
        List<String> lines = new ArrayList<String>();
        float wrap = l.rectW > 0 ? l.rectW * s / wf : 0;
        for (String para : l.text.split("\n", -1)) {
            if (wrap <= 0 || text.measureText(para) <= wrap) {
                lines.add(para);
                continue;
            }
            StringBuilder cur = new StringBuilder();
            for (String w : para.split(" ")) {
                String tryLine = cur.length() == 0 ? w : cur + " " + w;
                if (cur.length() > 0 && text.measureText(tryLine) > wrap) {
                    lines.add(cur.toString());
                    cur.setLength(0);
                    cur.append(w);
                } else {
                    cur.setLength(0);
                    cur.append(tryLine);
                }
            }
            lines.add(cur.toString());
        }
        if (!l.mtext && lines.size() > 1) {
            String one = lines.get(0);
            lines.clear();
            lines.add(one);
        }
        float gap = hpx * 5f / 3f;
        float blockH = hpx + (lines.size() - 1) * gap;
        float base;
        if (l.mtext) {
            base = l.va == 3 ? hpx : l.va == 2 ? hpx - blockH / 2 : hpx - blockH;
        } else {
            base = l.va == 3 ? hpx : l.va == 2 ? hpx / 2 : l.va == 1 ? -hpx * 0.25f : 0;
        }
        c.save();
        c.translate(x, y);
        c.rotate((float) -Math.toDegrees(l.rot));
        if (l.mirror) c.scale(-1, 1);
        for (int i = 0; i < lines.size(); i++) {
            String ln = lines.get(i);
            float w = text.measureText(ln);
            float k = wf;
            if (l.fitW > 0 && w > 0 && lines.size() == 1) k = l.fitW * s / w;
            float lw = w * k;
            float dx = l.ha == 1 ? -lw / 2 : l.ha == 2 ? -lw : 0;
            c.save();
            c.translate(dx, base + i * gap);
            if (k != 1) c.scale(k, 1);
            c.drawText(ln, 0, 0, text);
            c.restore();
        }
        c.restore();
    }

    /** Escala e deslocamento para enquadrar a cena num retângulo (com margem). */
    static float[] fit(CadScene sc, float w, float h, float margin) {
        float fw = sc.fitMaxX - sc.fitMinX, fh = sc.fitMaxY - sc.fitMinY;
        float s = Math.min((w - 2 * margin) / Math.max(fw, 1e-9f), (h - 2 * margin) / Math.max(fh, 1e-9f));
        float cx = (sc.fitMinX + sc.fitMaxX) / 2, cy = (sc.fitMinY + sc.fitMaxY) / 2;
        return new float[]{s, w / 2 - cx * s, h / 2 + cy * s};
    }
}
