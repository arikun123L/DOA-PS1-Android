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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Cheat GameShark: disimpan di SharedPreferences, dikirim ke core libretro. */
final class Cheats {
    private static final int MAX = 64;

    // CHEAT BAWAAN {"Nama", "KODE+KODE"}. Nama harus unik.
    private static final String[][] BUILTIN = {
            {"Darah Tak Terbatas P1", "80093C30 00A0"},
            {"Darah Sedikit P1", "80093C30 0001"},
            {"Darah Tak Terbatas P2", "80093C88 00A0"},
            {"Darah Sedikit P2", "80093C88 0001"},
            {"Suara Ekstra: Zack", "80092F98 0001"},
            {"Suara Ekstra: Tina", "80092F9A 0001"},
            {"Suara Ekstra: Jann Lee", "80092F9C 0001"},
            {"Suara Ekstra: Hayabusa", "80092F9E 0001"},
            {"Suara Ekstra: Kasumi", "80092FA0 0001"},
            {"Suara Ekstra: Gen Fu", "80092FA2 0001"},
            {"Suara Ekstra: Bayman", "80092FA4 0001"},
            {"Suara Ekstra: Lei Fang", "80092FA6 0001"},
            {"Suara Ekstra: Raidou", "80092FA8 0001"},
            {"Suara Ekstra: Ayane", "80092FAA 0001"},
            {"Suara Ekstra: Bass", "80092FAC 0001"},
            {"Kostum Ekstra: Zack", "30092F84 000F"},
            {"Kostum Ekstra: Tina", "30092F85 000F"},
            {"Kostum Ekstra: Jann Lee", "30092F86 000F"},
            {"Kostum Ekstra: Hayabusa", "30092F87 000F"},
            {"Kostum Ekstra: Kasumi", "30092F88 000F"},
            {"Kostum Ekstra: Gen Fu", "30092F89 000F"},
            {"Kostum Ekstra: Bayman", "30092F8A 000F"},
            {"Kostum Ekstra: Lei Fang", "30092F8B 000F"},
            {"Kostum Ekstra: Raidou", "30092F8C 000F"},
            {"Kostum Ekstra: Ayane", "30092F8D 000F"},
            {"Kostum Ekstra: Bass", "30092F8E 000F"},
            {"Extra Config (versi 1)", "80092CE2 7F40"},
            {"Extra Config (versi 2)", "80092CDA 7F40"},
            {"Total Waktu Main 00:00", "80092F58 0000"},
            {"Buka Raidou", "30092CC8 0001"},
            {"Buka Ayane", "30092CC9 0001"},
            {"Buka Raidou & Ayane", "80092CC8 0101"},
            {"P1 Cukup 1 Kemenangan", "80093C12 0200"},
            {"P1 Tidak Pernah Menang", "80093C12 0000"},
            {"Semua Suara Ekstra (GS 2.2)", "50000B02 0000+80092F90 0001"},
            {"Semua Kostum Ekstra (GS 2.2)", "50000B01 0000+30092F84 000F"},
            {"Serangan Melukai P1, P2 Lebih Kuat", "8009A35C 0000+8009A35E 2473+800D8CB4 0000+800D8CB6 2450"},
            {"Serangan Melukai P2, P1 Lebih Kuat", "8009A35C 0058+8009A35E 2473+800D8CB4 0058+800D8CB6 2450"},
            {"No Skirt Mode", "800F4ED0 0000"},
            {"Grandma Mode", "800F7EF0 0118"},
            {"Arena Baru", "80085A14 0001"},
            {"Kamera Udara", "800F656C 0200"},
            {"Mulai Sambil Duduk P1 & P2", "800EF934 0101+800EF936 0101"},
            {"Matrix Mode P1 (SELECT)", "D008E390 0100+800FD4E2 0000"},
            {"Matrix Mode P2 (SELECT)", "D008E398 0100+800FD4E6 0000"},
            {"Moon Jump P1 (SELECT)", "D008E390 0100+800F71C2 0000"},
            {"Moon Jump P2 (SELECT)", "D008E398 0100+800F71C6 0000"},
            {"Rapid Fire P1", "800F7F28 0000+800F7F30 0000"},
            {"Rapid Fire P2", "800F7F74 0000+800F7F7C 0000"},
    };

    private static final class Item {
        String name, code;
        boolean on, builtin;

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
        Set<String> enabled = prefs(c).getStringSet("builtin_on", new HashSet<>());
        for (String[] b : BUILTIN) {
            Item it = new Item(b[0], b[1], enabled.contains(b[0]));
            it.builtin = true;
            list.add(it);
        }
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
        Set<String> enabled = new HashSet<>();
        try {
            for (Item it : list) {
                if (it.builtin) {
                    if (it.on) enabled.add(it.name);
                    continue;
                }
                a.put(new JSONObject().put("name", it.name).put("code", it.code).put("on", it.on));
            }
        } catch (JSONException ignored) {}
        prefs(c).edit().putString("list", a.toString())
                .putStringSet("builtin_on", enabled).apply();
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
        // Cheat bawaan tidak bisa dihapus
        List<Item> manual = new ArrayList<>();
        for (Item it : list) if (!it.builtin) manual.add(it);
        String[] names = new String[manual.size()];
        for (int i = 0; i < names.length; i++) names[i] = manual.get(i).name;
        new AlertDialog.Builder(a)
                .setTitle("Hapus cheat yang mana?")
                .setItems(names, (d, i) -> {
                    list.remove(manual.get(i));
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
            if (parsed == null || list.size() - BUILTIN.length >= MAX) {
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
