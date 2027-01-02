package com.doa.ps1;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.widget.Toast;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Lembar contoh gambar (TIM) tiap paket: peta_paket_01.png dst. di folder game. */
final class Gallery {
    interface Source {
        /** Isi paket, atau null kalau nomor itu kosong. */
        byte[] pack(int number) throws Exception;
    }

    private static final int CELL = 72, LABEL = 60, COLS = 12, ROWS = 30;

    static void make(Activity a, Source source) throws Exception {
        Bitmap sheet = Bitmap.createBitmap(LABEL + COLS * CELL, ROWS * CELL,
                Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(sheet);
        canvas.drawColor(Color.DKGRAY);
        Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        text.setColor(Color.WHITE);
        text.setTextSize(22f);
        Map<String, String> existing = files(a);
        int row = 0, page = 1;
        for (int n = 0; n < 512; n++) {
            byte[] data = source.pack(n);
            if (data == null) continue;
            List<Bitmap> images = decode(data);
            if (images.isEmpty()) continue;
            // Gambar terbesar didahulukan
            Collections.sort(images, (x, y) ->
                    y.getWidth() * y.getHeight() - x.getWidth() * x.getHeight());
            canvas.drawText(String.valueOf(n), 6, row * CELL + CELL / 2f + 8, text);
            for (int i = 0; i < images.size() && i < COLS; i++) {
                Bitmap b = images.get(i);
                float scale = (CELL - 2f) / Math.max(b.getWidth(), b.getHeight());
                int left = LABEL + i * CELL, top = row * CELL;
                canvas.drawBitmap(b, null, new Rect(left, top,
                        left + Math.max(1, (int) (b.getWidth() * scale)),
                        top + Math.max(1, (int) (b.getHeight() * scale))), null);
            }
            for (Bitmap b : images) b.recycle();
            if (++row == ROWS) {
                write(a, existing, page++, sheet);
                canvas.drawColor(Color.DKGRAY);
                row = 0;
            }
        }
        if (row > 0) write(a, existing, page, sheet);
        sheet.recycle();
    }

    private static List<Bitmap> decode(byte[] d) {
        List<Bitmap> out = new ArrayList<>();
        for (int p = 0; p + 20 <= d.length && out.size() < 80; p += 4) {
            if (u32(d, p) != 0x10) continue;
            int flag = u32(d, p + 4);
            if (flag != 2 && flag != 8 && flag != 9) continue;
            int q = p + 8, clut = -1;
            if (flag != 2) {
                int length = u32(d, q);
                if (length < 44 || length > 20000 || q + length > d.length) continue;
                clut = q + 12;
                q += length;
            }
            if (q + 12 > d.length) continue;
            int units = u16(d, q + 8), h = u16(d, q + 10);
            if (units < 1 || units > 512 || h < 1 || h > 512
                    || q + 12 + units * h * 2 > d.length) continue;
            int w = flag == 8 ? units * 4 : flag == 9 ? units * 2 : units;
            if (flag == 9 && clut + 512 > d.length) continue;
            int[] pixels = new int[w * h];
            for (int y = 0; y < h; y++) {
                int line = q + 12 + y * units * 2;
                for (int x = 0; x < w; x++) {
                    int c;
                    if (flag == 2) {
                        c = u16(d, line + x * 2);
                    } else {
                        int index = flag == 9 ? d[line + x] & 255
                                : (d[line + x / 2] >> ((x & 1) * 4)) & 15;
                        c = u16(d, clut + index * 2);
                    }
                    pixels[y * w + x] = Color.rgb((c & 31) << 3, ((c >> 5) & 31) << 3,
                            ((c >> 10) & 31) << 3);
                }
            }
            out.add(Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888));
        }
        return out;
    }

    private static int u16(byte[] d, int p) {
        return (d[p] & 255) | (d[p + 1] & 255) << 8;
    }

    private static int u32(byte[] d, int p) {
        return u16(d, p) | u16(d, p + 2) << 16;
    }

    private static Uri tree(Context c) throws IOException {
        String saved = c.getSharedPreferences("doa_tex", Context.MODE_PRIVATE)
                .getString("tree", null);
        if (saved == null) throw new IOException("pilih ulang folder game dulu");
        return Uri.parse(saved);
    }

    private static Map<String, String> files(Context c) throws Exception {
        Uri tree = tree(c);
        Map<String, String> out = new HashMap<>();
        try (Cursor q = c.getContentResolver().query(
                DocumentsContract.buildChildDocumentsUriUsingTree(tree,
                        DocumentsContract.getTreeDocumentId(tree)),
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            while (q != null && q.moveToNext()) out.put(q.getString(1), q.getString(0));
        }
        return out;
    }

    private static void write(Activity a, Map<String, String> existing, int page, Bitmap sheet)
            throws Exception {
        String name = "peta_paket_" + (page < 10 ? "0" : "") + page + ".png";
        Uri tree = tree(a);
        ContentResolver cr = a.getContentResolver();
        String id = existing.get(name);
        Uri target = id != null
                ? DocumentsContract.buildDocumentUriUsingTree(tree, id)
                : DocumentsContract.createDocument(cr,
                        DocumentsContract.buildDocumentUriUsingTree(tree,
                                DocumentsContract.getTreeDocumentId(tree)),
                        "image/png", name);
        try (OutputStream out = cr.openOutputStream(target, "wt")) {
            sheet.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        a.runOnUiThread(() ->
                Toast.makeText(a, name + " selesai", Toast.LENGTH_SHORT).show());
    }
}
