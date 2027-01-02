package com.doa.ps1;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Dump dan ganti tekstur lewat Beetle PSX HW (Vulkan). */
final class Textures {
    private static final int REQ_IMPORT = 102;
    private static final int REQ_EXPORT = 103;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("doa_tex", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) {
        return prefs(c).getBoolean("mode", false);
    }

    /** Folder yang dicari Beetle: di sebelah game, memakai nama file game. */
    private static File folder(File game, String suffix) {
        String name = game.getName();
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        File dir = new File(game.getParentFile(), name + suffix);
        dir.mkdirs();
        return dir;
    }

    static void apply(Context c, RetroBridge bridge, File game) {
        folder(game, "-texture-dump");
        folder(game, "-texture-replacements");
        boolean dump = prefs(c).getBoolean("dump", false);
        boolean replace = prefs(c).getBoolean("replace", true);
        bridge.setOption("beetle_psx_hw_renderer", "hardware_vk");
        // Ikut setting Resolusi Internal (Beetle tidak punya 3x dan 5x)
        String scale = c.getSharedPreferences("doa_gfx", Context.MODE_PRIVATE)
                .getString("swanstation_GPU_ResolutionScale", "2");
        bridge.setOption("beetle_psx_hw_internal_resolution",
                "1".equals(scale) ? "1x(native)" : "2".equals(scale) ? "2x" : "4x");
        // Tinggi gambar ditentukan eksplisit (NTSC dan PAL)
        bridge.setOption("beetle_psx_hw_initial_scanline", "0");
        bridge.setOption("beetle_psx_hw_last_scanline", "239");
        bridge.setOption("beetle_psx_hw_initial_scanline_pal", "0");
        bridge.setOption("beetle_psx_hw_last_scanline_pal", "287");
        bridge.setOption("beetle_psx_hw_use_mednafen_memcard0_method", "mednafen");
        bridge.setOption("beetle_psx_hw_track_textures", onOff(dump || replace));
        bridge.setOption("beetle_psx_hw_dump_textures", onOff(dump));
        bridge.setOption("beetle_psx_hw_replace_textures", onOff(replace));
    }

    private static String onOff(boolean on) {
        return on ? "enabled" : "disabled";
    }

    private static final String[] CATEGORIES = {"belum_disortir", "karakter", "ui", "stage"};
    private static final String DIR_MIME = DocumentsContract.Document.MIME_TYPE_DIR;

    /** Simpan izin tulis ke folder game pilihan user. */
    static void rememberFolder(Context c, Uri tree) {
        try {
            c.getContentResolver().takePersistableUriPermission(tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            prefs(c).edit().putString("tree", tree.toString()).apply();
        } catch (SecurityException ignored) {}
    }

    static void show(Activity a) {
        String[] names = {"Mode Tekstur (Vulkan)", "Dump tekstur", "Pakai tekstur custom"};
        String[] keys = {"mode", "dump", "replace"};
        boolean[] on = {enabled(a), prefs(a).getBoolean("dump", false),
                prefs(a).getBoolean("replace", true)};
        new AlertDialog.Builder(a)
                .setTitle("Tekstur")
                .setMultiChoiceItems(names, on, (d, i, v) -> on[i] = v)
                .setPositiveButton("Terapkan (restart)", (d, w) -> {
                    SharedPreferences.Editor e = prefs(a).edit();
                    for (int i = 0; i < keys.length; i++) e.putBoolean(keys[i], on[i]);
                    e.apply();
                    a.recreate();
                })
                .setNegativeButton("Impor custom", (d, w) -> run(a, REQ_IMPORT))
                .setNeutralButton("Salin dump", (d, w) -> run(a, REQ_EXPORT))
                .show();
    }

    /** Langsung jalan kalau folder game sudah diizinkan, kalau belum minta pilih. */
    private static void run(Activity a, int request) {
        String tree = prefs(a).getString("tree", null);
        String game = a.getSharedPreferences("doa_prefs", Context.MODE_PRIVATE)
                .getString("game_path", null);
        if (game == null) return;
        if (tree != null) {
            work(a, request, Uri.parse(tree), new File(game));
        } else {
            Toast.makeText(a, "Pilih folder game-mu (DOA_PS1)", Toast.LENGTH_LONG).show();
            a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), request);
        }
    }

    static boolean onResult(Activity a, int request, Uri tree, File game) {
        if (request != REQ_IMPORT && request != REQ_EXPORT) return false;
        rememberFolder(a, tree);
        work(a, request, tree, game);
        return true;
    }

    static void autoSync(Context c, File game) {
        String tree = prefs(c).getString("tree", null);
        if (tree == null || !enabled(c) || !prefs(c).getBoolean("dump", false)) return;
        ContentResolver cr = c.getApplicationContext().getContentResolver();
        new Thread(() -> {
            try {
                export(cr, Uri.parse(tree), folder(game, "-texture-dump"));
            } catch (Exception e) {
                Log.e("DOA-PS1", "Salin dump gagal", e);
            }
        }).start();
    }

    private static void work(Activity a, int request, Uri tree, File game) {
        Toast.makeText(a, "Memproses...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String msg;
            try {
                if (request == REQ_IMPORT) {
                    int n = importCustom(a.getContentResolver(), tree,
                            folder(game, "-texture-replacements"));
                    msg = n + " PNG diimpor dari texture_custom, tekan Terapkan";
                } else {
                    int n = export(a.getContentResolver(), tree, folder(game, "-texture-dump"));
                    msg = n + " tekstur baru disalin ke texture_dump";
                }
            } catch (Exception e) {
                msg = "Gagal: " + e.getMessage();
            }
            String text = msg;
            a.runOnUiThread(() -> Toast.makeText(a, text, Toast.LENGTH_LONG).show());
        }).start();
    }

    /** Isi satu folder: {documentId, nama, mime}. */
    private static List<String[]> list(ContentResolver cr, Uri tree, String dirId) {
        List<String[]> out = new ArrayList<>();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId);
        try (Cursor c = cr.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            while (c != null && c.moveToNext()) {
                out.add(new String[]{c.getString(0), c.getString(1), c.getString(2)});
            }
        }
        return out;
    }

    private static String subDir(ContentResolver cr, Uri tree, String parentId, String name)
            throws Exception {
        for (String[] e : list(cr, tree, parentId)) {
            if (name.equals(e[1]) && DIR_MIME.equals(e[2])) return e[0];
        }
        Uri made = DocumentsContract.createDocument(cr,
                DocumentsContract.buildDocumentUriUsingTree(tree, parentId), DIR_MIME, name);
        if (made == null) throw new Exception("tidak bisa membuat folder " + name);
        return DocumentsContract.getDocumentId(made);
    }

    /** Semua PNG di folder dan subfoldernya: nama file -> documentId. */
    private static void scan(ContentResolver cr, Uri tree, String dirId, Map<String, String> out) {
        for (String[] e : list(cr, tree, dirId)) {
            if (DIR_MIME.equals(e[2])) scan(cr, tree, e[0], out);
            else if (e[1] != null && e[1].toLowerCase(Locale.ROOT).endsWith(".png")) {
                out.put(e[1], e[0]);
            }
        }
    }

    private static synchronized int importCustom(ContentResolver cr, Uri tree, File dir)
            throws Exception {
        String root = subDir(cr, tree, DocumentsContract.getTreeDocumentId(tree), "texture_custom");
        for (String c : CATEGORIES) if (!c.equals(CATEGORIES[0])) subDir(cr, tree, root, c);
        Map<String, String> found = new HashMap<>();
        scan(cr, tree, root, found);
        // Beetle hanya membaca satu folder datar, jadi subfolder digabung
        for (Map.Entry<String, String> e : found.entrySet()) {
            Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, e.getValue());
            try (InputStream in = cr.openInputStream(uri);
                 OutputStream out = new FileOutputStream(
                         new File(dir, new File(e.getKey()).getName()))) {
                copy(in, out);
            }
        }
        return found.size();
    }

    private static synchronized int export(ContentResolver cr, Uri tree, File dir)
            throws Exception {
        String root = subDir(cr, tree, DocumentsContract.getTreeDocumentId(tree), "texture_dump");
        String unsorted = null;
        for (String c : CATEGORIES) {
            String id = subDir(cr, tree, root, c);
            if (unsorted == null) unsorted = id;
        }
        // Lewati yang sudah ada, termasuk yang sudah dipindah user ke kategori lain
        Map<String, String> existing = new HashMap<>();
        scan(cr, tree, root, existing);
        File[] files = dir.listFiles();
        if (files == null) return 0;
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, unsorted);
        int count = 0;
        for (File f : files) {
            if (existing.containsKey(f.getName())) continue;
            Uri dst = DocumentsContract.createDocument(cr, parent, "image/png", f.getName());
            if (dst == null) continue;
            try (InputStream in = new FileInputStream(f);
                 OutputStream out = cr.openOutputStream(dst)) {
                copy(in, out);
            }
            count++;
        }
        return count;
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
