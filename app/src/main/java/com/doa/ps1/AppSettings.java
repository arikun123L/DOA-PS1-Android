package com.doa.ps1;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;

final class AppSettings {
    private static final String[] KEYS = {
            "slot", "volume", "buffer", "overclock", "vibrate", "alpha", "scale", "fps"
    };
    private static final String[] TITLES = {
            "Slot Save", "Volume", "Buffer Audio", "Overclock CPU",
            "Getar Tombol", "Transparansi Tombol", "Ukuran Tombol", "Tampilkan FPS"
    };
    private static final String[][] LABELS = {
            {"1", "2", "3", "4", "5"},
            {"Mute", "25%", "50%", "75%", "100%"},
            {"40 ms", "80 ms", "120 ms", "200 ms"},
            {"100% (asli)", "150%", "200%"},
            {"Mati", "Aktif"},
            {"25%", "50%", "75%", "100%"},
            {"Kecil", "Normal", "Besar"},
            {"Mati", "Aktif"}
    };
    private static final int[][] VALUES = {
            {1, 2, 3, 4, 5},
            {0, 25, 50, 75, 100},
            {40, 80, 120, 200},
            {100, 150, 200},
            {0, 1},
            {25, 50, 75, 100},
            {80, 100, 115},
            {0, 1}
    };
    private static final int[] DEFAULTS = {1, 100, 80, 100, 1, 100, 100, 0};

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(GamepadView.PREFS, Context.MODE_PRIVATE);
    }

    private static int get(Context c, int i) {
        if (i == 4) return prefs(c).getBoolean("vibrate", true) ? 1 : 0;
        return prefs(c).getInt(KEYS[i], DEFAULTS[i]);
    }

    private static void put(Context c, int i, int value) {
        if (i == 4) prefs(c).edit().putBoolean("vibrate", value == 1).apply();
        else prefs(c).edit().putInt(KEYS[i], value).apply();
    }

    private static String label(Context c, int i) {
        int value = get(c, i);
        for (int j = 0; j < VALUES[i].length; j++) {
            if (VALUES[i][j] == value) return LABELS[i][j];
        }
        return String.valueOf(value);
    }

    static int slot(Context c) {
        return get(c, 0);
    }

    static boolean showFps(Context c) {
        return get(c, 7) == 1;
    }

    static void applyAll(Context c, RetroBridge bridge, GamepadView pad) {
        bridge.setVolume(get(c, 1));
        bridge.setBufferMs(get(c, 2));
        bridge.setOption("swanstation_CPU_Overclock", String.valueOf(get(c, 3)));
        pad.reload();
    }

    static void show(Activity a, RetroBridge bridge, GamepadView pad, Runnable onChanged) {
        String[] items = new String[KEYS.length];
        for (int i = 0; i < KEYS.length; i++) items[i] = TITLES[i] + ": " + label(a, i);
        new AlertDialog.Builder(a)
                .setTitle("Setting Aplikasi")
                .setItems(items, (d, i) -> choose(a, i, bridge, pad, onChanged))
                .setNegativeButton("Tutup", null)
                .show();
    }

    private static void choose(Activity a, int i, RetroBridge bridge, GamepadView pad,
                               Runnable onChanged) {
        int current = 0;
        for (int j = 0; j < VALUES[i].length; j++) {
            if (VALUES[i][j] == get(a, i)) current = j;
        }
        new AlertDialog.Builder(a)
                .setTitle(TITLES[i])
                .setSingleChoiceItems(LABELS[i], current, (d, j) -> {
                    put(a, i, VALUES[i][j]);
                    applyAll(a, bridge, pad);
                    onChanged.run();
                    d.dismiss();
                    show(a, bridge, pad, onChanged);
                })
                .show();
    }
}
