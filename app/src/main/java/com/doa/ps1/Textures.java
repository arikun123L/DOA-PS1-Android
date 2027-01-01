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
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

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
        bridge.setOption("beetle_psx_hw_internal_resolution", "2x");
        bridge.setOption("beetle_psx_hw_use_mednafen_memcard0_method", "mednafen");
        bridge.setOption("beetle_psx_hw_track_textures", onOff(dump || replace));
        bridge.setOption("beetle_psx_hw_dump_textures", onOff(dump));
        bridge.setOption("beetle_psx_hw_replace_textures", onOff(replace));
    }

    private static String onOff(boolean on) {
        return on ? "enabled" : "disabled";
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
                .setNegativeButton("Impor PNG", (d, w) -> pick(a, REQ_IMPORT))
                .setNeutralButton("Ekspor dump", (d, w) -> pick(a, REQ_EXPORT))
                .show();
    }

    private static void pick(Activity a, int request) {
        a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), request);
    }

    static boolean onResult(Activity a, int request, Uri tree, File game) {
        if (request != REQ_IMPORT && request != REQ_EXPORT) return false;
        new Thread(() -> {
            String msg;
            try {
                if (request == REQ_IMPORT) {
                    int n = importPng(a.getContentResolver(), tree,
                            folder(game, "-texture-replacements"));
                    msg = n + " PNG diimpor, buka ulang game";
                } else {
                    int n = export(a.getContentResolver(), tree, folder(game, "-texture-dump"));
                    msg = n + " tekstur diekspor";
                }
            } catch (Exception e) {
                msg = "Gagal: " + e.getMessage();
            }
            String text = msg;
            a.runOnUiThread(() -> Toast.makeText(a, text, Toast.LENGTH_LONG).show());
        }).start();
        return true;
    }

    private static int importPng(ContentResolver cr, Uri tree, File dir) throws Exception {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree));
        int count = 0;
        try (Cursor c = cr.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            while (c != null && c.moveToNext()) {
                String name = c.getString(1);
                if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(".png")) continue;
                Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0));
                try (InputStream in = cr.openInputStream(uri);
                     OutputStream out = new FileOutputStream(new File(dir, new File(name).getName()))) {
                    copy(in, out);
                }
                count++;
            }
        }
        return count;
    }

    private static int export(ContentResolver cr, Uri tree, File dir) throws Exception {
        File[] files = dir.listFiles();
        if (files == null) return 0;
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree));
        int count = 0;
        for (File f : files) {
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
