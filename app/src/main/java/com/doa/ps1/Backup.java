package com.doa.ps1;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Menyalin save dan setting ke folder game/doa_backup, dan memulihkannya. */
final class Backup {
    private static final String DIR = "doa_backup";
    private static final String SETTINGS = "settings.json";
    private static final String[] PREFS = {"doa_gfx", "doa_ctrl", "doa_cheats", "doa_tex"};
    private static final String DIR_MIME = DocumentsContract.Document.MIME_TYPE_DIR;

    private static SharedPreferences state(Context c) {
        return c.getSharedPreferences("doa_backup", Context.MODE_PRIVATE);
    }

    static void exportAsync(Context context) {
        Context app = context.getApplicationContext();
        new Thread(() -> export(app)).start();
    }

    private static synchronized void export(Context c) {
        String saved = c.getSharedPreferences("doa_tex", Context.MODE_PRIVATE)
                .getString("tree", null);
        // Jangan menimpa backup kalau pemulihan sebelumnya gagal
        if (saved == null || state(c).getBoolean("blocked", false)) return;
        try {
            Uri tree = Uri.parse(saved);
            ContentResolver cr = c.getContentResolver();
            String dir = folder(cr, tree);
            Map<String, String> existing = list(cr, tree, dir);
            File[] files = new File(c.getFilesDir(), "saves").listFiles();
            if (files != null) {
                for (File f : files) {
                    if (!f.isFile() || f.getName().endsWith(".tmp")) continue;
                    try (InputStream in = new FileInputStream(f);
                         OutputStream out = open(cr, tree, dir, existing, f.getName())) {
                        copy(in, out);
                    }
                }
            }
            try (OutputStream out = open(cr, tree, dir, existing, SETTINGS)) {
                out.write(settings(c).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            Log.e("DOA-PS1", "Backup gagal", e);
        }
    }

    /** Hanya memulihkan kalau aplikasi belum punya save (habis pasang ulang). */
    static synchronized void restore(Context c, Uri tree) {
        File saves = new File(c.getFilesDir(), "saves");
        saves.mkdirs();
        File[] local = saves.listFiles();
        if (local != null && local.length > 0) {
            state(c).edit().putBoolean("blocked", false).commit();
            return;
        }
        try {
            ContentResolver cr = c.getContentResolver();
            Map<String, String> found = list(cr, tree, folder(cr, tree));
            for (Map.Entry<String, String> e : found.entrySet()) {
                Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, e.getValue());
                try (InputStream in = cr.openInputStream(uri)) {
                    if (SETTINGS.equals(e.getKey())) {
                        ByteArrayOutputStream text = new ByteArrayOutputStream();
                        copy(in, text);
                        apply(c, new String(text.toByteArray(), StandardCharsets.UTF_8));
                    } else {
                        File dst = new File(saves, new File(e.getKey()).getName());
                        try (OutputStream out = new FileOutputStream(dst)) {
                            copy(in, out);
                        }
                    }
                }
            }
            state(c).edit().putBoolean("blocked", false).commit();
        } catch (Exception e) {
            state(c).edit().putBoolean("blocked", true).commit();
            Log.e("DOA-PS1", "Pemulihan gagal", e);
        }
    }

    private static String settings(Context c) throws Exception {
        JSONObject all = new JSONObject();
        for (String name : PREFS) {
            JSONObject one = new JSONObject();
            Map<String, ?> map = c.getSharedPreferences(name, Context.MODE_PRIVATE).getAll();
            for (Map.Entry<String, ?> e : map.entrySet()) {
                if (e.getKey().equals("tree")) continue; // izin folder tidak bisa dipindah
                Object v = e.getValue();
                one.put(e.getKey(), v instanceof Set ? new JSONArray((Set<?>) v) : v);
            }
            all.put(name, one);
        }
        return all.toString();
    }

    private static void apply(Context c, String text) throws Exception {
        JSONObject all = new JSONObject(text);
        for (String name : PREFS) {
            JSONObject one = all.optJSONObject(name);
            if (one == null) continue;
            SharedPreferences.Editor edit =
                    c.getSharedPreferences(name, Context.MODE_PRIVATE).edit();
            JSONArray keys = one.names();
            for (int i = 0; keys != null && i < keys.length(); i++) {
                String key = keys.getString(i);
                Object v = one.get(key);
                if (v instanceof Boolean) edit.putBoolean(key, (Boolean) v);
                else if (v instanceof Integer) edit.putInt(key, (Integer) v);
                else if (v instanceof String) edit.putString(key, (String) v);
                else if (v instanceof JSONArray) {
                    Set<String> set = new HashSet<>();
                    JSONArray a = (JSONArray) v;
                    for (int j = 0; j < a.length(); j++) set.add(a.getString(j));
                    edit.putStringSet(key, set);
                }
            }
            edit.commit();
        }
    }

    private static Map<String, String> list(ContentResolver cr, Uri tree, String dirId)
            throws Exception {
        Map<String, String> out = new HashMap<>();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId);
        try (Cursor c = cr.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c == null) throw new Exception("folder tidak bisa dibaca");
            while (c.moveToNext()) out.put(c.getString(1), c.getString(0));
        }
        return out;
    }

    private static String folder(ContentResolver cr, Uri tree) throws Exception {
        String root = DocumentsContract.getTreeDocumentId(tree);
        String found = list(cr, tree, root).get(DIR);
        if (found != null) return found;
        Uri made = DocumentsContract.createDocument(cr,
                DocumentsContract.buildDocumentUriUsingTree(tree, root), DIR_MIME, DIR);
        if (made == null) throw new Exception("tidak bisa membuat " + DIR);
        return DocumentsContract.getDocumentId(made);
    }

    private static OutputStream open(ContentResolver cr, Uri tree, String dir,
                                     Map<String, String> existing, String name) throws Exception {
        String id = existing.get(name);
        Uri uri = id != null
                ? DocumentsContract.buildDocumentUriUsingTree(tree, id)
                : DocumentsContract.createDocument(cr,
                        DocumentsContract.buildDocumentUriUsingTree(tree, dir),
                        "application/octet-stream", name);
        return cr.openOutputStream(uri, "wt");
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
