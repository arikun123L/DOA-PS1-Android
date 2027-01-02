package com.doa.ps1;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Menulis daftar file di dalam disc ke disc_files.txt di folder game. */
final class DiscList {
    private static final String NAME = "disc_files.txt";

    static void run(Activity a) {
        Toast.makeText(a, "Membaca disc...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String result;
            try {
                save(a, read(new File(a.getFilesDir(), "game")));
                result = NAME + " tersimpan di folder game";
            } catch (Exception e) {
                result = "Gagal: " + e.getMessage();
            }
            String msg = result;
            a.runOnUiThread(() -> Toast.makeText(a, msg, Toast.LENGTH_LONG).show());
        }).start();
    }

    private static String read(File dir) throws Exception {
        File disc = null;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                String n = f.getName().toLowerCase(Locale.ROOT);
                if ((n.endsWith(".bin") || n.endsWith(".img") || n.endsWith(".iso"))
                        && (disc == null || f.length() > disc.length())) {
                    disc = f;
                }
            }
        }
        if (disc == null) throw new IOException("perlu .bin atau .iso (.chd/.pbp belum bisa)");
        try (RandomAccessFile in = new RandomAccessFile(disc, "r")) {
            // {ukuran sektor, posisi data di dalam sektor}
            for (int[] mode : new int[][]{{2352, 24}, {2048, 0}, {2352, 16}}) {
                byte[] pvd = sector(in, mode, 16);
                if (!"CD001".equals(new String(pvd, 1, 5, StandardCharsets.US_ASCII))) continue;
                StringBuilder out = new StringBuilder("Disc: " + disc.getName()
                        + "\nUkuran | LBA | 16 byte pertama | Nama\n\n");
                walk(in, mode, int32(pvd, 158), int32(pvd, 166), "", out, 0);
                dumpHeader(in, mode, out);
                return out.toString();
            }
        }
        throw new IOException("format disc tidak dikenali");
    }

    /** 4 KB awal PS_DOA.BIN dalam hex, untuk mencari tabel isinya. */
    private static void dumpHeader(RandomAccessFile in, int[] mode, StringBuilder out)
            throws IOException {
        int start = -1;
        for (String line : out.toString().split("\n")) {
            if (line.endsWith("| PS_DOA.BIN;1")) {
                start = Integer.parseInt(line.split(" \\| ")[1]);
            }
        }
        if (start < 0) return;
        out.append("\nHEADER PS_DOA.BIN\n");
        for (int s = 0; s < 2; s++) {
            byte[] d = sector(in, mode, start + s);
            for (int i = 0; i < d.length; i++) {
                out.append(String.format(Locale.ROOT, "%02X", d[i] & 255));
                if (i % 32 == 31) out.append('\n');
            }
        }
    }

    private static byte[] sector(RandomAccessFile in, int[] mode, long lba) throws IOException {
        byte[] data = new byte[2048];
        in.seek(lba * mode[0] + mode[1]);
        in.readFully(data);
        return data;
    }

    private static int int32(byte[] b, int p) {
        return (b[p] & 255) | (b[p + 1] & 255) << 8 | (b[p + 2] & 255) << 16 | (b[p + 3] & 255) << 24;
    }

    private static void walk(RandomAccessFile in, int[] mode, int lba, int size, String path,
                             StringBuilder out, int depth) throws IOException {
        for (int s = 0; s < (size + 2047) / 2048 && depth < 8; s++) {
            byte[] d = sector(in, mode, lba + s);
            for (int p = 0; p < 2048 && d[p] != 0; p += d[p] & 255) {
                int nameLen = d[p + 32] & 255;
                if (nameLen == 1 && (d[p + 33] == 0 || d[p + 33] == 1)) continue; // . dan ..
                String name = path + new String(d, p + 33, nameLen, StandardCharsets.US_ASCII);
                int start = int32(d, p + 2), length = int32(d, p + 10);
                if ((d[p + 25] & 2) != 0) {
                    out.append("[folder] ").append(name).append('\n');
                    walk(in, mode, start, length, name + "/", out, depth + 1);
                } else {
                    out.append(length).append(" | ").append(start).append(" | ")
                            .append(head(in, mode, start)).append(" | ").append(name).append('\n');
                }
            }
        }
    }

    private static String head(RandomAccessFile in, int[] mode, int lba) {
        try {
            byte[] d = sector(in, mode, lba);
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < 16; i++) s.append(String.format(Locale.ROOT, "%02X", d[i] & 255));
            return s.toString();
        } catch (IOException e) {
            return "-"; // mis. file audio di luar track data
        }
    }

    private static void save(Context c, String text) throws Exception {
        String saved = c.getSharedPreferences("doa_tex", Context.MODE_PRIVATE)
                .getString("tree", null);
        if (saved == null) throw new IOException("pilih ulang folder game dulu");
        Uri tree = Uri.parse(saved);
        ContentResolver cr = c.getContentResolver();
        String root = DocumentsContract.getTreeDocumentId(tree);
        Uri target = null;
        try (Cursor q = cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, root),
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            while (q != null && q.moveToNext()) {
                if (NAME.equals(q.getString(1))) {
                    target = DocumentsContract.buildDocumentUriUsingTree(tree, q.getString(0));
                }
            }
        }
        if (target == null) {
            target = DocumentsContract.createDocument(cr,
                    DocumentsContract.buildDocumentUriUsingTree(tree, root), "text/plain", NAME);
        }
        try (OutputStream out = cr.openOutputStream(target, "wt")) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
