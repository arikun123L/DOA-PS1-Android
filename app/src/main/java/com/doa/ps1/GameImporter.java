package com.doa.ps1;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class GameImporter {
    interface Status { void show(String msg); }

    static File run(ContentResolver cr, Uri tree, File filesDir, Status status) throws Exception {
        File gameDir = new File(filesDir, "game");
        File sysDir = new File(filesDir, "system");
        gameDir.mkdirs();
        sysDir.mkdirs();
        File[] old = gameDir.listFiles();
        if (old != null) for (File f : old) f.delete();

        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree));
        List<String[]> docs = new ArrayList<>();
        try (Cursor c = cr.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            while (c != null && c.moveToNext()) {
                docs.add(new String[]{c.getString(0), c.getString(1)});
            }
        }

        boolean compressed = false;
        for (String[] doc : docs) {
            String name = doc[1];
            if (name == null) continue;
            String lower = name.toLowerCase(Locale.ROOT);
            Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, doc[0]);

            if (lower.endsWith(".rar") || lower.endsWith(".7z")) {
                compressed = true;
            } else if ((lower.startsWith("scph") && lower.endsWith(".bin"))
                    || lower.equals("psxonpsp660.bin")) {
                status.show("Menyalin BIOS: " + name);
                copy(cr, uri, new File(sysDir, name));
                File lowerCopy = new File(sysDir, lower);
                if (!lowerCopy.exists()) copy(cr, uri, lowerCopy);
            } else if (lower.endsWith(".zip")) {
                status.show("Mengekstrak: " + name);
                unzip(cr, uri, gameDir);
            } else if (lower.matches(".*\\.(bin|cue|iso|chd|pbp|img|ccd|sub|m3u)")) {
                status.show("Menyalin: " + name);
                copy(cr, uri, new File(gameDir, name));
            }
        }

        File chosen = pick(gameDir);
        if (chosen == null) {
            throw new Exception(compressed
                    ? "File masih .rar / .7z, ekstrak dulu."
                    : "File game PS1 tidak ditemukan di folder ini.");
        }
        return chosen;
    }

    private static File pick(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return null;
        for (String ext : new String[]{".m3u", ".cue", ".chd", ".pbp", ".iso", ".img"}) {
            for (File f : files) {
                if (f.getName().toLowerCase(Locale.ROOT).endsWith(ext)) return f;
            }
        }
        File largest = null;
        for (File f : files) {
            if (f.getName().toLowerCase(Locale.ROOT).endsWith(".bin")
                    && (largest == null || f.length() > largest.length())) {
                largest = f;
            }
        }
        return largest;
    }

    private static void write(InputStream in, File dst) throws Exception {
        byte[] buf = new byte[65536];
        try (OutputStream out = new FileOutputStream(dst)) {
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static void copy(ContentResolver cr, Uri uri, File dst) throws Exception {
        try (InputStream in = cr.openInputStream(uri)) {
            if (in != null) write(in, dst);
        }
    }

    private static void unzip(ContentResolver cr, Uri uri, File dir) throws Exception {
        try (ZipInputStream zip = new ZipInputStream(cr.openInputStream(uri))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    write(zip, new File(dir, new File(entry.getName()).getName()));
                }
            }
        }
    }
}
