package com.doa.ps1;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;

final class GraphicsSettings {
    interface Applier { void set(String key, String value); }

    private static final String PREFS = "doa_gfx";

    private static final String[] KEYS = {
            "swanstation_GPU_ResolutionScale",
            "swanstation_GPU_WidescreenHack",
            "swanstation_GPU_TextureFilter",
            "doa_filter",
            "swanstation_GPU_PGXPEnable",
            "swanstation_GPU_TrueColor"
    };
    private static final String[] TITLES = {
            "Resolusi Internal",
            "Widescreen Hack (16:9)",
            "Filter Tekstur",
            "Filter Layar",
            "PGXP (kurangi getar poligon)",
            "True Color (tanpa dithering)"
    };
    private static final String[][] LABELS = {
            {"1x (asli)", "2x", "3x", "4x", "5x"},
            {"Mati", "Aktif"},
            {"Nearest (asli)", "Bilinear", "JINC2", "xBR"},
            {"Halus", "Tajam"},
            {"Mati", "Aktif"},
            {"Mati", "Aktif"}
    };
    private static final String[][] VALUES = {
            {"1", "2", "3", "4", "5"},
            {"false", "true"},
            {"Nearest", "Bilinear", "JINC2", "xBR"},
            {"linear", "nearest"},
            {"false", "true"},
            {"false", "true"}
    };
    private static final int[] DEFAULTS = {1, 0, 0, 0, 0, 0};

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static int selected(Context c, int i) {
        String v = prefs(c).getString(KEYS[i], VALUES[i][DEFAULTS[i]]);
        for (int j = 0; j < VALUES[i].length; j++) {
            if (VALUES[i][j].equals(v)) return j;
        }
        return DEFAULTS[i];
    }

    static boolean isWidescreen(Context c) {
        return selected(c, 1) == 1;
    }

    static void applyAll(Context c, Applier applier) {
        for (int i = 0; i < KEYS.length; i++) {
            applier.set(KEYS[i], VALUES[i][selected(c, i)]);
        }
        applier.set("swanstation_Display_AspectRatio", isWidescreen(c) ? "16:9" : "4:3");
    }

    static void show(Activity a, Applier applier, Runnable onChanged) {
        String[] items = new String[KEYS.length];
        for (int i = 0; i < KEYS.length; i++) {
            items[i] = TITLES[i] + ": " + LABELS[i][selected(a, i)];
        }
        new AlertDialog.Builder(a)
                .setTitle("Setting Grafis")
                .setItems(items, (d, which) -> choose(a, which, applier, onChanged))
                .setNegativeButton("Tutup", null)
                .show();
    }

    private static void choose(Activity a, int i, Applier applier, Runnable onChanged) {
        new AlertDialog.Builder(a)
                .setTitle(TITLES[i])
                .setSingleChoiceItems(LABELS[i], selected(a, i), (d, j) -> {
                    prefs(a).edit().putString(KEYS[i], VALUES[i][j]).apply();
                    applyAll(a, applier);
                    if (onChanged != null) onChanged.run();
                    d.dismiss();
                    show(a, applier, onChanged);
                })
                .setNegativeButton("Batal", (d, w) -> show(a, applier, onChanged))
                .show();
    }
}
