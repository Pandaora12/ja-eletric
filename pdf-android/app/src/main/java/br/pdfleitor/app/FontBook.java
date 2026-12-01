package br.pdfleitor.app;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;

import java.util.Locale;

/**
 * Fontes de documento com as mesmas métricas das fontes do Office:
 * Carlito = Calibri, Caladea = Cambria, Liberation Sans = Arial,
 * Liberation Serif = Times New Roman, Liberation Mono = Courier New.
 * Assim as quebras de linha e de página ficam iguais às do Word.
 */
public final class FontBook {

    public static final int CARLITO = 0, CALADEA = 1, SANS = 2, SERIF = 3, MONO = 4;
    private static final String[] FILES = {"Carlito", "Caladea", "LiberationSans", "LiberationSerif", "LiberationMono"};
    /** Altura de linha "simples" do Word, em múltiplos do tamanho da fonte. */
    private static final float[] WORD_SINGLE = {1.2207f, 1.1719f, 1.1499f, 1.1499f, 1.1328f};
    private static final Typeface[][] faces = new Typeface[5][4];
    private static final float[] factor = new float[5];
    private static Context app;
    private static final String[] STYLES = {"Regular", "Bold", "Italic", "BoldItalic"};

    private FontBook() {
    }

    /** Só guarda o contexto: as fontes são carregadas na primeira vez que forem usadas. */
    public static synchronized void init(Context c) {
        if (app == null) app = c.getApplicationContext();
    }

    /** Carrega um estilo de uma família (sob demanda). */
    private static synchronized Typeface face(int f, int s) {
        Typeface t = faces[f][s];
        if (t != null) return t;
        if (app != null) {
            try {
                t = Typeface.createFromAsset(app.getAssets(), "docfonts/" + FILES[f] + "-" + STYLES[s] + ".ttf");
            } catch (Throwable ignored) {
            }
        }
        if (t == null) {
            // variações ausentes (ex.: Mono itálico): usa a regular/negrito com estilo sintético
            Typeface base;
            if (s == 0) base = f == SERIF || f == CALADEA ? Typeface.SERIF : f == MONO ? Typeface.MONOSPACE : Typeface.SANS_SERIF;
            else base = face(f, s == 3 ? 1 : 0);
            t = Typeface.create(base, s);
        }
        faces[f][s] = t;
        return t;
    }

    private static synchronized float factorOf(int f) {
        if (factor[f] > 0) return factor[f];
        Paint p = new Paint();
        p.setTypeface(face(f, 0));
        p.setTextSize(100);
        Paint.FontMetrics fm = p.getFontMetrics();
        float natural = fm.descent - fm.ascent;
        factor[f] = natural > 1 ? WORD_SINGLE[f] * 100f / natural : 1f;
        return factor[f];
    }

    public static int family(String name) {
        if (name == null) return SERIF;
        String n = name.toLowerCase(Locale.ROOT);
        if (n.startsWith("calibri") || n.startsWith("aptos") || n.startsWith("carlito") || n.startsWith("candara")
                || n.startsWith("corbel") || n.startsWith("segoe") || n.startsWith("source sans") || n.startsWith("open sans")
                || n.startsWith("lato") || n.startsWith("roboto")) return CARLITO;
        if (n.startsWith("cambria") || n.startsWith("caladea") || n.startsWith("constantia")) return CALADEA;
        if (n.startsWith("times") || n.startsWith("georgia") || n.startsWith("garamond") || n.startsWith("book antiqua")
                || n.startsWith("palatino") || n.startsWith("bookman") || n.startsWith("century schoolbook")
                || n.contains("serif") && !n.contains("sans") || n.startsWith("baskerville") || n.startsWith("minion")
                || n.startsWith("goudy") || n.startsWith("perpetua") || n.startsWith("sylfaen") || n.startsWith("bell mt")) return SERIF;
        if (n.startsWith("courier") || n.startsWith("consolas") || n.startsWith("lucida console") || n.contains("mono")
                || n.startsWith("menlo") || n.startsWith("monaco")) return MONO;
        return SANS;
    }

    public static Typeface get(String name, boolean bold, boolean italic) {
        int f = family(name);
        int s = (bold ? 1 : 0) | (italic ? 2 : 0);
        return face(f, s);
    }

    /** Multiplicador para transformar a altura natural do Android na altura "simples" do Word. */
    public static float lineFactor(String name) {
        return factorOf(family(name));
    }

    public static float wordSingle(String name) {
        return WORD_SINGLE[family(name)];
    }
}
