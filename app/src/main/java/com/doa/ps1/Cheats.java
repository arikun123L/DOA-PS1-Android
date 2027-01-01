package com.doa.ps1;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Cheat GameShark: disimpan di SharedPreferences, dikirim ke core libretro. */
final class Cheats {
    private static final int MAX = 64;

    private static final class Item {
        String name, code;
        boolean on;

        Item(String name, String code, boolean on) {
            this.name = name;
            this.code = code;
            this.on = on;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("doa_cheats", Context.MODE_PRIVATE);
    }

    private static List<Item> load(Context c) {
        List<Item> list = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("list", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                list.add(new Item(o.getString("name"), o.getString("code"), o.getBoolean("on")));
            }
        } catch (JSONException ignored) {}
        return list;
    }

    private static void save(Context c, List<Item> list) {
        JSONArray a = new JSONArray();
        try {
            for (Item it : list) {
                a.put(new JSONObject().put("name", it.name).put("code", it.code).put("on", it.on));
            }
        } catch (JSONException ignored) {}
        prefs(c).edit().putString("list", a.toString()).apply();
    }

    static void apply(Context c, RetroBridge bridge) {
        List<String> codes = new ArrayList<>();
        for (Item it : load(c)) if (it.on) codes.add(it.code);
        bridge.setCheats(codes.toArray(new String[0]));
    }

    static void show(Activity a, RetroBridge bridge) {
        List<Item> list = load(a);
        String[] names = new String[list.size()];
        boolean[] checked = new boolean[list.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = list.get(i).name;
            checked[i] = list.get(i).on;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(a)
                .setTitle(list.isEmpty() ? "Cheat (masih kosong)" : "Cheat")
                .setPositiveButton("Tutup", null)
                .setNeutralButton("Tambah", (d, w) -> add(a, bridge));
        if (!list.isEmpty()) {
            b.setMultiChoiceItems(names, checked, (d, i, on) -> {
                list.get(i).on = on;
                save(a, list);
                apply(a, bridge);
            });
            b.setNegativeButton("Hapus", (d, w) -> remove(a, bridge));
        }
        b.show();
    }

    private static void remove(Activity a, RetroBridge bridge) {
        List<Item> list = load(a);
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) names[i] = list.get(i).name;
        new AlertDialog.Builder(a)
                .setTitle("Hapus cheat yang mana?")
                .setItems(names, (d, i) -> {
                    list.remove(i);
                    save(a, list);
                    apply(a, bridge);
                    show(a, bridge);
                })
                .setNegativeButton("Batal", (d, w) -> show(a, bridge))
                .show();
    }

    /** Hasil: "AAAAAAAA BBBB+AAAAAAAA BBBB", atau null kalau format salah. */
    private static String parse(String text) {
        StringBuilder out = new StringBuilder();
        for (String line : text.toUpperCase(Locale.ROOT).split("\n")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if (!line.matches("[0-9A-F]{8}\\s+[0-9A-F]{4}")) return null;
            if (out.length() > 0) out.append('+');
            out.append(line.replaceAll("\\s+", " "));
        }
        // Batas buffer native 1024 byte
        return out.length() == 0 || out.length() > 1000 ? null : out.toString();
    }

    private static void add(Activity a, RetroBridge bridge) {
        EditText name = new EditText(a);
        name.setHint("Nama cheat");
        EditText code = new EditText(a);
        code.setHint("Kode GameShark, satu per baris\n80012345 0063");
        code.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setMinLines(3);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(name);
        box.addView(code);
        AlertDialog dialog = new AlertDialog.Builder(a)
                .setTitle("Tambah Cheat")
                .setView(box)
                .setPositiveButton("Simpan", null)
                .setNegativeButton("Batal", (d, w) -> show(a, bridge))
                .create();
        dialog.show();
        // Listener dipasang manual supaya dialog tidak tertutup kalau kode salah
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String parsed = parse(code.getText().toString());
            List<Item> list = load(a);
            if (parsed == null || list.size() >= MAX) {
                Toast.makeText(a, parsed == null ? "Format kode salah" : "Cheat sudah penuh",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            String title = name.getText().toString().trim();
            list.add(new Item(title.isEmpty() ? "Cheat " + (list.size() + 1) : title, parsed, true));
            save(a, list);
            apply(a, bridge);
            dialog.dismiss();
            show(a, bridge);
        });
    }
}
