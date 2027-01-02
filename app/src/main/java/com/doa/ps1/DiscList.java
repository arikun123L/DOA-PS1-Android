package com.doa.ps1;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Menulis daftar file di dalam disc ke disc_files.txt di folder game. */
final class DiscList {
    private static final String NAME = "disc_files.txt";

    static void run(Activity a) {
        String[] items = {"Buat daftar file", "Tukar paket (percobaan mod)",
                "Kembalikan paket asli", "Buat peta gambar", "Ekspor paket mentah"};
        new AlertDialog.Builder(a)
                .setTitle("Alat Mod")
                .setItems(items, (d, i) -> {
                    if (i == 0) list(a);
                    else if (i == 1) askSwap(a);
                    else if (i == 2) mod(a, -1, -1);
                    else if (i == 3) gallery(a);
                    else askExport(a);
                })
                .show();
    }

    private static void gallery(Activity a) {
        Toast.makeText(a, "Menggambar paket, tunggu...", Toast.LENGTH_LONG).show();
        new Thread(() -> {
            String result;
            try {
                File game = new File(a.getFilesDir(), "game");
                String listing = read(game);
                File disc = new File(game, listing.substring(6, listing.indexOf('\n')));
                Map<Integer, int[]> packs = new HashMap<>(); // nomor -> {ukuran, sektor}
                for (String line : listing.substring(listing.indexOf("ISI PS_DOA.BIN"))
                        .split("\n")) {
                    String[] f = line.split(" \\| ");
                    if (f.length == 5 && f[0].matches("\\d+")) {
                        packs.put(Integer.parseInt(f[0]),
                                new int[]{Integer.parseInt(f[1]), Integer.parseInt(f[2])});
                    }
                }
                int start = -1;
                for (String line : listing.split("\n")) {
                    if (line.endsWith("| PS_DOA.BIN;1")) {
                        start = Integer.parseInt(line.split(" \\| ")[1]);
                    }
                }
                int base = start;
                try (RandomAccessFile in = new RandomAccessFile(disc, "r")) {
                    int[] mode = detect(in);
                    Gallery.make(a, n -> {
                        int[] pack = packs.get(n);
                        if (pack == null) return null;
                        byte[] data = new byte[(pack[0] + 2047) / 2048 * 2048];
                        for (int s = 0; s < data.length / 2048; s++) {
                            System.arraycopy(sector(in, mode, base + pack[1] + s), 0,
                                    data, s * 2048, 2048);
                        }
                        return data;
                    });
                }
                result = "Peta selesai, cek folder game";
            } catch (Exception | OutOfMemoryError e) {
                result = "Gagal: " + e.getMessage();
            }
            String msg = result;
            a.runOnUiThread(() -> Toast.makeText(a, msg, Toast.LENGTH_LONG).show());
        }).start();
    }

    private static void askExport(Activity a) {
        EditText input = new EditText(a);
        input.setHint("Nomor paket, mis. 54,55,56");
        new AlertDialog.Builder(a)
                .setTitle("Ekspor paket")
                .setView(input)
                .setNegativeButton("Batal", null)
                .setPositiveButton("Ekspor", (d, w) -> export(a, input.getText().toString()))
                .show();
    }

    /** Menyalin isi paket apa adanya ke paket_NNN.bin di folder game. */
    private static void export(Activity a, String numbers) {
        Toast.makeText(a, "Mengekspor...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String result;
            try {
                File game = new File(a.getFilesDir(), "game");
                String listing = read(game);
                File disc = new File(game, listing.substring(6, listing.indexOf('\n')));
                int start = -1;
                for (String line : listing.split("\n")) {
                    if (line.endsWith("| PS_DOA.BIN;1")) {
                        start = Integer.parseInt(line.split(" \\| ")[1]);
                    }
                }
                int count = 0;
                try (RandomAccessFile in = new RandomAccessFile(disc, "r")) {
                    int[] mode = detect(in);
                    for (String part : numbers.split(",")) {
                        int n = Integer.parseInt(part.trim());
                        // Baris tabel paket: No | Ukuran | Sektor | TIM | hex
                        for (String line : listing.substring(listing.indexOf("ISI PS_DOA.BIN"))
                                .split("\n")) {
                            String[] f = line.split(" \\| ");
                            if (f.length != 5 || !f[0].equals(String.valueOf(n))) continue;
                            int size = Integer.parseInt(f[1]), at = Integer.parseInt(f[2]);
                            byte[] data = new byte[(size + 2047) / 2048 * 2048];
                            for (int s = 0; s < data.length / 2048; s++) {
                                System.arraycopy(sector(in, mode, start + at + s), 0,
                                        data, s * 2048, 2048);
                            }
                            saveBytes(a, String.format(Locale.ROOT, "paket_%03d.bin", n),
                                    data, size);
                            count++;
                        }
                    }
                }
                result = count + " paket tersimpan di folder game";
            } catch (Exception e) {
                result = "Gagal: " + e.getMessage();
            }
            String msg = result;
            a.runOnUiThread(() -> Toast.makeText(a, msg, Toast.LENGTH_LONG).show());
        }).start();
    }

    private static void saveBytes(Context c, String name, byte[] data, int size) throws Exception {
        String saved = c.getSharedPreferences("doa_tex", Context.MODE_PRIVATE)
                .getString("tree", null);
        if (saved == null) throw new IOException("pilih ulang folder game dulu");
        Uri tree = Uri.parse(saved);
        ContentResolver cr = c.getContentResolver();
        Uri target = DocumentsContract.createDocument(cr,
                DocumentsContract.buildDocumentUriUsingTree(tree,
                        DocumentsContract.getTreeDocumentId(tree)),
                "application/octet-stream", name);
        if (target == null) throw new IOException("tidak bisa membuat " + name);
        try (OutputStream out = cr.openOutputStream(target, "wt")) {
            out.write(data, 0, size);
        }
    }

    private static int[] detect(RandomAccessFile in) throws IOException {
        for (int[] m : new int[][]{{2352, 24}, {2048, 0}, {2352, 16}}) {
            if ("CD001".equals(new String(sector(in, m, 16), 1, 5, StandardCharsets.US_ASCII))) {
                return m;
            }
        }
        throw new IOException("format disc tidak dikenali");
    }

    private static void askSwap(Activity a) {
        EditText from = new EditText(a);
        from.setInputType(InputType.TYPE_CLASS_NUMBER);
        from.setHint("Paket yang diganti, mis. 54");
        EditText to = new EditText(a);
        to.setInputType(InputType.TYPE_CLASS_NUMBER);
        to.setHint("Diisi dengan paket, mis. 100");
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(from);
        box.addView(to);
        new AlertDialog.Builder(a)
                .setTitle("Tukar paket")
                .setView(box)
                .setNegativeButton("Batal", null)
                .setPositiveButton("Terapkan", (d, w) -> {
                    try {
                        mod(a, Integer.parseInt(from.getText().toString()),
                                Integer.parseInt(to.getText().toString()));
                    } catch (NumberFormatException e) {
                        Toast.makeText(a, "Isi dua nomor", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    /** Mengubah tabel PS_DOA.BIN pada salinan disc di aplikasi. from < 0 = pulihkan. */
    private static void mod(Activity a, int from, int to) {
        new Thread(() -> {
            String result;
            try {
                patch(a.getFilesDir(), from, to);
                result = "Berhasil. Tutup aplikasi lalu buka lagi";
            } catch (Exception e) {
                result = "Gagal: " + e.getMessage();
            }
            String msg = result;
            a.runOnUiThread(() -> Toast.makeText(a, msg, Toast.LENGTH_LONG).show());
        }).start();
    }

    private static void patch(File files, int from, int to) throws Exception {
        if (from >= 512 || to >= 512) throw new IOException("nomor paket 0-511");
        File game = new File(files, "game");
        String listing = read(game);
        File disc = new File(game, listing.substring(6, listing.indexOf('\n')));
        int start = -1;
        for (String line : listing.split("\n")) {
            if (line.endsWith("| PS_DOA.BIN;1")) start = Integer.parseInt(line.split(" \\| ")[1]);
        }
        if (start < 0) throw new IOException("PS_DOA.BIN tidak ada");
        File backup = new File(files, "table.bak");
        try (RandomAccessFile io = new RandomAccessFile(disc, "rw")) {
            int[] mode = null;
            for (int[] m : new int[][]{{2352, 24}, {2048, 0}, {2352, 16}}) {
                if ("CD001".equals(new String(sector(io, m, 16), 1, 5,
                        StandardCharsets.US_ASCII))) {
                    mode = m;
                    break;
                }
            }
            if (mode == null) throw new IOException("format disc tidak dikenali");
            byte[] table = new byte[4096];
            System.arraycopy(sector(io, mode, start), 0, table, 0, 2048);
            System.arraycopy(sector(io, mode, start + 1), 0, table, 2048, 2048);
            if (from < 0) {
                if (!backup.exists()) throw new IOException("belum ada yang diubah");
                try (RandomAccessFile in = new RandomAccessFile(backup, "r")) {
                    in.readFully(table);
                }
            } else {
                if (int32(table, from * 8) <= 0 || int32(table, to * 8) <= 0) {
                    throw new IOException("paket kosong");
                }
                if (!backup.exists()) {
                    try (FileOutputStream out = new FileOutputStream(backup)) {
                        out.write(table);
                    }
                }
                System.arraycopy(table, to * 8, table, from * 8, 8);
            }
            for (int s = 0; s < 2; s++) {
                io.seek((long) (start + s) * mode[0] + mode[1]);
                io.write(table, s * 2048, 2048);
            }
        }
    }

    private static void list(Activity a) {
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
                dumpEntries(in, mode, out);
                return out.toString();
            }
        }
        throw new IOException("format disc tidak dikenali");
    }

    /** Isi PS_DOA.BIN. Tabel: 8 byte per entri (ukuran, menit/detik/frame BCD). */
    private static void dumpEntries(RandomAccessFile in, int[] mode, StringBuilder out)
            throws IOException {
        int start = -1;
        for (String line : out.toString().split("\n")) {
            if (line.endsWith("| PS_DOA.BIN;1")) {
                start = Integer.parseInt(line.split(" \\| ")[1]);
            }
        }
        if (start < 0) return;
        byte[] table = new byte[4096];
        System.arraycopy(sector(in, mode, start), 0, table, 0, 2048);
        System.arraycopy(sector(in, mode, start + 1), 0, table, 2048, 2048);
        out.append("\nISI PS_DOA.BIN\nNo | Ukuran | Sektor | Jumlah TIM | 48 byte pertama\n");
        for (int i = 0; i < 512; i++) {
            int size = int32(table, i * 8);
            if (size <= 0 || size > 8000000) continue;
            int at = (bcd(table[i * 8 + 4]) * 60 + bcd(table[i * 8 + 5])) * 75
                    + bcd(table[i * 8 + 6]);
            byte[] data = new byte[(size + 2047) / 2048 * 2048];
            for (int s = 0; s < data.length / 2048; s++) {
                System.arraycopy(sector(in, mode, start + at + s), 0, data, s * 2048, 2048);
            }
            int tims = 0; // TIM = format gambar PS1
            for (int p = 0; p + 8 <= size; p += 4) {
                int flag = int32(data, p + 4);
                if (int32(data, p) == 0x10 && (flag == 2 || flag == 8 || flag == 9)) tims++;
            }
            out.append(i).append(" | ").append(size).append(" | ").append(at)
                    .append(" | ").append(tims).append(" | ");
            for (int p = 0; p < 48; p++) {
                out.append(String.format(Locale.ROOT, "%02X", data[p] & 255));
            }
            out.append('\n');
        }
    }

    private static int bcd(byte b) {
        return ((b & 255) >> 4) * 10 + (b & 15);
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
