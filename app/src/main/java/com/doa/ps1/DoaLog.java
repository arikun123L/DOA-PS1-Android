package com.doa.ps1;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.widget.Toast;
import android.provider.DocumentsContract;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Date;

/** Menulis doa.log ke folder game (boleh di SD card): info HP, crash terakhir, logcat app. */
final class DoaLog {
    private static final String NAME = "doa.log";
    private static boolean installed;

    static synchronized void install(Context context) {
        if (installed) return;
        installed = true;
        Context app = context.getApplicationContext();
        Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                String crash = new Date() + " thread=" + thread.getName() + "\n"
                        + Log.getStackTraceString(error);
                try (OutputStream out = new FileOutputStream(new File(app.getFilesDir(), "crash.txt"))) {
                    out.write(crash.getBytes(StandardCharsets.UTF_8));
                }
                save(app);
            } catch (Throwable ignored) {}
            if (old != null) old.uncaughtException(thread, error);
        });
    }

    static boolean hasFolder(Context c) {
        return c.getSharedPreferences("doa_tex", Context.MODE_PRIVATE).contains("tree");
    }

    static void saveAsync(Context context) {
        Context app = context.getApplicationContext();
        new Thread(() -> save(app)).start();
    }

    /** Simpan lalu beri tahu user hasilnya (dipakai menu). */
    static void saveAndTell(Context context) {
        Context app = context.getApplicationContext();
        new Thread(() -> {
            String where = save(app);
            new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(app,
                    where == null ? "Gagal menyimpan log" : "Log disimpan di " + where,
                    Toast.LENGTH_LONG).show());
        }).start();
    }

    /** Folder Download publik, tanpa izin tambahan (Android 10 ke atas). */
    private static boolean toDownloads(Context c, byte[] report) {
        if (Build.VERSION.SDK_INT < 29) return false;
        try {
            ContentResolver cr = c.getContentResolver();
            String old = c.getSharedPreferences("doa_log", Context.MODE_PRIVATE)
                    .getString("uri", null);
            if (old != null) {
                try (OutputStream out = cr.openOutputStream(Uri.parse(old), "wt")) {
                    out.write(report);
                    return true;
                } catch (Exception ignored) {} // file sudah dihapus user, buat baru
            }
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, NAME);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            try (OutputStream out = cr.openOutputStream(uri)) {
                out.write(report);
            }
            c.getSharedPreferences("doa_log", Context.MODE_PRIVATE)
                    .edit().putString("uri", uri.toString()).apply();
            return true;
        } catch (Exception e) {
            Log.e("DOA-PS1", "Gagal menulis ke Download", e);
            return false;
        }
    }

    /** Mengembalikan lokasi log, atau null kalau gagal total. */
    private static synchronized String save(Context c) {
        String where = null;
        try {
            byte[] report = report(c).getBytes(StandardCharsets.UTF_8);
            File backup = c.getExternalFilesDir(null);
            if (backup != null) {
                try (OutputStream out = new FileOutputStream(new File(backup, NAME))) {
                    out.write(report);
                    where = "Android/data/com.doa.ps1/files";
                }
            }
            if (toDownloads(c, report)) where = "folder Download";
            String saved = c.getSharedPreferences("doa_tex", Context.MODE_PRIVATE)
                    .getString("tree", null);
            if (saved != null) {
                Uri tree = Uri.parse(saved);
                ContentResolver cr = c.getContentResolver();
                try (OutputStream out = cr.openOutputStream(logFile(cr, tree), "wt")) {
                    out.write(report);
                }
            }
        } catch (Exception e) {
            Log.e("DOA-PS1", "Gagal menulis log", e);
        }
        return where;
    }

    private static Uri logFile(ContentResolver cr, Uri tree) throws Exception {
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId);
        try (Cursor cur = cr.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            while (cur != null && cur.moveToNext()) {
                if (NAME.equals(cur.getString(1))) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, cur.getString(0));
                }
            }
        }
        return DocumentsContract.createDocument(cr,
                DocumentsContract.buildDocumentUriUsingTree(tree, rootId),
                "application/octet-stream", NAME);
    }

    private static String report(Context c) throws Exception {
        StringBuilder s = new StringBuilder();
        s.append("Waktu: ").append(new Date())
                .append("\nHP: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append("\nAndroid: ").append(Build.VERSION.RELEASE)
                .append("\n\n=== Crash Java terakhir ===\n");
        File crash = new File(c.getFilesDir(), "crash.txt");
        if (crash.exists()) {
            try (InputStream in = new FileInputStream(crash)) {
                append(s, in);
            }
        }
        s.append("\n=== Logcat ===\n");
        Process p = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-v", "time", "-t", "3000"});
        try (InputStream in = p.getInputStream()) {
            append(s, in);
        }
        return s.toString();
    }

    private static void append(StringBuilder s, InputStream in) throws Exception {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String line;
        while ((line = r.readLine()) != null) s.append(line).append('\n');
    }
}
