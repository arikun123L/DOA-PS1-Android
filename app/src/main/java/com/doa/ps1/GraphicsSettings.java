package com.doa.ps1;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.DisplayMetrics;
import android.view.WindowManager;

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
            "Widescreen",
            "Filter Tekstur",
            "Filter Layar",
            "PGXP (kurangi getar poligon)",
            "True Color (tanpa dithering)"
    };
    private static final String[][] LABELS = {
            {"1x (asli)", "2x", "3x", "4x", "5x"},
            {"Mati (4:3)", "16:9", "Penuh (ikut layar HP)"},
            {"Nearest (asli)", "Bilinear", "JINC2", "xBR"},
            {"Halus", "Tajam"},
            {"Mati", "Aktif"},
            {"Mati", "Aktif"}
    };
    private static final String[][] VALUES = {
            {"1", "2", "3", "4", "5"},
            {"false", "true", "full"},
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
        return selected(c, 1) != 0;
    }

    private static String aspectName(Context c) {
        int mode = selected(c, 1);
        if (mode == 0) return "4:3";
        if (mode == 1) return "16:9";

        DisplayMetrics m = new DisplayMetrics();
        WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        wm.getDefaultDisplay().getRealMetrics(m);
        float screen = (float) Math.max(m.widthPixels, m.heightPixels)
                / Math.min(m.widthPixels, m.heightPixels);

        String[] names = {"16:9", "19:9", "20:9", "21:9"};
        String best = names[0];
        for (String n : names) {
            if (Math.abs(toRatio(n) - screen) < Math.abs(toRatio(best) - screen)) best = n;
        }
        return best;
    }

    private static float toRatio(String name) {
        String[] p = name.split(":");
        return Float.parseFloat(p[0]) / Float.parseFloat(p[1]);
    }

    static float displayRatio(Context c) {
        return toRatio(aspectName(c));
    }

    static void applyAll(Context c, Applier applier) {
        for (int i = 0; i < KEYS.length; i++) {
            String value = VALUES[i][selected(c, i)];
            if (i == 1) value = isWidescreen(c) ? "true" : "false";
            applier.set(KEYS[i], value);
        }
        applier.set("swanstation_Display_AspectRatio", aspectName(c));
        // Mode tekstur memakai core Beetle, opsi widescreen-nya terpisah
        applier.set("beetle_psx_hw_widescreen_hack", isWidescreen(c) ? "enabled" : "disabled");
        if (isWidescreen(c)) {
            applier.set("beetle_psx_hw_widescreen_hack_aspect_ratio", aspectName(c));
        }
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
