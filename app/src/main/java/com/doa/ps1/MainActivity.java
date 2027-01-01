package com.doa.ps1;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

class RetroBridge {
    static {
        System.loadLibrary("retro_bridge");
    }

    private AudioTrack track;
    private int currentRate = 0;

    native boolean start(String corePath, String gamePath, String sysDir, String saveDir);
    native void setSurface(Object surface);
    native void setButtons(int mask);
    native void setPaused(boolean paused);
    native void reset();
    native void saveState();
    native void loadState();
    native void stop();

    synchronized void initAudio(int sampleRate) {
        if (sampleRate <= 0) sampleRate = 44100;
        if (track != null && currentRate == sampleRate) return;
        releaseAudio();
        int minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT);
        int bufBytes = Math.max(minBuf, (sampleRate / 12) * 4);
        track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build())
                .setBufferSizeInBytes(bufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        track.play();
        currentRate = sampleRate;
    }

    void writeAudio(short[] samples, int count) {
        AudioTrack t = track;
        if (t != null && count > 0) {
            t.write(samples, 0, count, AudioTrack.WRITE_BLOCKING);
        }
    }

    synchronized void releaseAudio() {
        if (track != null) {
            try { track.stop(); } catch (Exception ignored) {}
            try { track.release(); } catch (Exception ignored) {}
            track = null;
            currentRate = 0;
        }
    }
}

public class MainActivity extends Activity {
    private static final int REQ_PICK_FOLDER = 101;
    private static final String PREFS = "doa_prefs";
    private static final String KEY_GAME_PATH = "game_path";

    private final RetroBridge bridge = new RetroBridge();
    private SurfaceView surfaceView;
    private GamepadView gamepadView;
    private LinearLayout launcherOverlay;
    private LinearLayout topBar;
    private TextView statusText;
    private Button pickBtn;

    private boolean gameStarted = false;
    private boolean surfaceReady = false;
    private String pendingGamePath = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUI();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surfaceView = new SurfaceView(this) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int w = MeasureSpec.getSize(widthMeasureSpec);
                int h = MeasureSpec.getSize(heightMeasureSpec);
                int targetW = (int) (h * 4.0f / 3.0f);
                int targetH = h;
                if (targetW > w) {
                    targetW = w;
                    targetH = (int) (w * 3.0f / 4.0f);
                }
                setMeasuredDimension(targetW, targetH);
            }
        };
        FrameLayout.LayoutParams svLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER);
        root.addView(surfaceView, svLp);

        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                surfaceReady = true;
                bridge.setSurface(holder.getSurface());
                if (pendingGamePath != null && !gameStarted) {
                    String path = pendingGamePath;
                    pendingGamePath = null;
                    startCore(path);
                }
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                bridge.setSurface(holder.getSurface());
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                surfaceReady = false;
                bridge.setSurface(null);
            }
        });

        gamepadView = new GamepadView(this, bridge::setButtons);
        gamepadView.setVisibility(View.GONE);
        root.addView(gamepadView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        topBar = buildTopBar();
        topBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams tbLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tbLp.topMargin = dp(6);
        root.addView(topBar, tbLp);

        launcherOverlay = buildLauncherOverlay();
        root.addView(launcherOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        setContentView(root);

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        String saved = sp.getString(KEY_GAME_PATH, null);
        if (saved != null && new File(saved).exists()) {
            launcherOverlay.setVisibility(View.GONE);
            gamepadView.setVisibility(View.VISIBLE);
            topBar.setVisibility(View.VISIBLE);
            if (surfaceReady) {
                startCore(saved);
            } else {
                pendingGamePath = saved;
            }
        }
    }

    private LinearLayout buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.addView(makeSmallBtn("SAVE", v -> {
            bridge.saveState();
            Toast.makeText(this, "State disimpan", Toast.LENGTH_SHORT).show();
        }));
        bar.addView(makeSmallBtn("LOAD", v -> {
            bridge.loadState();
            Toast.makeText(this, "State dimuat", Toast.LENGTH_SHORT).show();
        }));
        bar.addView(makeSmallBtn("MENU", v -> showMenu()));
        return bar;
    }

    private Button makeSmallBtn(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(10f);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.argb(120, 30, 30, 40));
        b.setPadding(dp(10), dp(2), dp(10), dp(2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(28));
        lp.leftMargin = dp(4);
        lp.rightMargin = dp(4);
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        return b;
    }

    private void showMenu() {
        String[] items = {
                "Reset Game",
                "Pilih Ulang Folder DOA_PS1",
                "Sembunyikan / Tampilkan Tombol",
                "Keluar"
        };
        new AlertDialog.Builder(this)
                .setTitle("Dead or Alive (PS1)")
                .setItems(items, (d, which) -> {
                    if (which == 0) bridge.reset();
                    else if (which == 1) openFolderPicker();
                    else if (which == 2) {
                        gamepadView.setVisibility(
                                gamepadView.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                    } else if (which == 3) finish();
                })
                .show();
    }

    private LinearLayout buildLauncherOverlay() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.rgb(16, 16, 24));
        box.setPadding(dp(32), dp(24), dp(32), dp(24));

        TextView title = new TextView(this);
        title.setText("DEAD OR ALIVE (PS1)");
        title.setTextColor(Color.WHITE);
        title.setTextSize(24f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        box.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Pilih folder DOA_PS1 yang berisi file game\n(.bin/.cue, .chd, .iso, .pbp, atau .zip).\nOpsional: taruh BIOS SCPH1001.BIN di folder yang sama.");
        sub.setTextColor(Color.rgb(190, 195, 210));
        sub.setTextSize(13f);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(10), 0, dp(20));
        box.addView(sub);

        pickBtn = new Button(this);
        pickBtn.setText("PILIH FOLDER DOA_PS1");
        pickBtn.setTextColor(Color.WHITE);
        pickBtn.setBackgroundColor(Color.rgb(200, 35, 55));
        pickBtn.setPadding(dp(24), dp(12), dp(24), dp(12));
        pickBtn.setOnClickListener(v -> openFolderPicker());
        box.addView(pickBtn);

        statusText = new TextView(this);
        statusText.setText("");
        statusText.setTextColor(Color.rgb(255, 210, 90));
        statusText.setTextSize(13f);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, dp(16), 0, 0);
        box.addView(statusText);

        return box;
    }

    private void openFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(intent, REQ_PICK_FOLDER);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_FOLDER && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importFolder(data.getData());
        }
    }

    private void importFolder(Uri treeUri) {
        launcherOverlay.setVisibility(View.VISIBLE);
        gamepadView.setVisibility(View.GONE);
        topBar.setVisibility(View.GONE);
        pickBtn.setEnabled(false);
        statusText.setText("Memeriksa folder DOA_PS1...");

        new Thread(() -> {
            try {
                File gameDir = new File(getFilesDir(), "game");
                File sysDir = new File(getFilesDir(), "system");
                cleanDir(gameDir);
                gameDir.mkdirs();
                sysDir.mkdirs();

                ContentResolver cr = getContentResolver();
                Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                        treeUri, DocumentsContract.getTreeDocumentId(treeUri));

                List<String> docIds = new ArrayList<>();
                List<String> docNames = new ArrayList<>();
                try (Cursor c = cr.query(childrenUri, new String[]{
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME
                }, null, null, null)) {
                    if (c != null) {
                        while (c.moveToNext()) {
                            docIds.add(c.getString(0));
                            docNames.add(c.getString(1));
                        }
                    }
                }

                boolean foundRarOr7z = false;
                for (int i = 0; i < docIds.size(); i++) {
                    String name = docNames.get(i);
                    if (name == null) continue;
                    String lower = name.toLowerCase(Locale.ROOT);
                    Uri fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docIds.get(i));

                    if (lower.endsWith(".rar") || lower.endsWith(".7z")) {
                        foundRarOr7z = true;
                        continue;
                    }

                    boolean isBios = (lower.startsWith("scph") && lower.endsWith(".bin"))
                            || lower.equals("psxonpsp660.bin");
                    if (isBios) {
                        setStatus("Menyalin BIOS: " + name);
                        copyUriToFile(cr, fileUri, new File(sysDir, name));
                        File lowerCopy = new File(sysDir, lower);
                        if (!lowerCopy.exists()) {
                            copyUriToFile(cr, fileUri, lowerCopy);
                        }
                        continue;
                    }

                    if (lower.endsWith(".zip")) {
                        setStatus("Mengekstrak: " + name + "...");
                        unzipUri(cr, fileUri, gameDir);
                        continue;
                    }

                    if (lower.endsWith(".bin") || lower.endsWith(".cue") || lower.endsWith(".iso")
                            || lower.endsWith(".chd") || lower.endsWith(".pbp") || lower.endsWith(".img")
                            || lower.endsWith(".ccd") || lower.endsWith(".sub") || lower.endsWith(".m3u")) {
                        setStatus("Menyalin: " + name + "...");
                        copyUriToFile(cr, fileUri, new File(gameDir, name));
                    }
                }

                File chosen = pickBestGameFile(gameDir);
                if (chosen == null) {
                    String msg = foundRarOr7z
                            ? "File masih .rar / .7z! Ekstrak dulu pakai ZArchiver ke folder DOA_PS1."
                            : "Tidak ditemukan file game PS1 (.cue/.bin/.chd/.iso/.pbp) di folder ini.";
                    runOnUiThread(() -> {
                        pickBtn.setEnabled(true);
                        statusText.setText(msg);
                    });
                    return;
                }

                getSharedPreferences(PREFS, MODE_PRIVATE)
                        .edit().putString(KEY_GAME_PATH, chosen.getAbsolutePath()).apply();

                runOnUiThread(() -> {
                    pickBtn.setEnabled(true);
                    statusText.setText("");
                    launcherOverlay.setVisibility(View.GONE);
                    gamepadView.setVisibility(View.VISIBLE);
                    topBar.setVisibility(View.VISIBLE);
                    if (gameStarted) {
                        bridge.stop();
                        bridge.releaseAudio();
                        gameStarted = false;
                    }
                    if (surfaceReady) {
                        startCore(chosen.getAbsolutePath());
                    } else {
                        pendingGamePath = chosen.getAbsolutePath();
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    pickBtn.setEnabled(true);
                    statusText.setText("Gagal membaca folder: " + e.getMessage());
                });
            }
        }).start();
    }

    private void startCore(String gamePath) {
        if (gameStarted) return;
        gameStarted = true;
        File sysDir = new File(getFilesDir(), "system");
        File saveDir = new File(getFilesDir(), "saves");
        sysDir.mkdirs();
        saveDir.mkdirs();
        String corePath = new File(getApplicationInfo().nativeLibraryDir,
                "libpcsx_rearmed_libretro_android.so").getAbsolutePath();

        new Thread(() -> {
            boolean ok = bridge.start(corePath, gamePath, sysDir.getAbsolutePath(), saveDir.getAbsolutePath());
            if (!ok) {
                gameStarted = false;
                runOnUiThread(() -> {
                    launcherOverlay.setVisibility(View.VISIBLE);
                    gamepadView.setVisibility(View.GONE);
                    topBar.setVisibility(View.GONE);
                    statusText.setText("Gagal memuat game. Pastikan file PS1 valid (coba format .chd atau .bin/.cue lengkap).");
                });
            }
        }).start();
    }

    private File pickBestGameFile(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return null;
        String[] exts = {".m3u", ".cue", ".chd", ".pbp", ".iso", ".img"};
        for (String ext : exts) {
            for (File f : files) {
                if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(ext)) return f;
            }
        }
        File largestBin = null;
        for (File f : files) {
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (f.isFile() && n.endsWith(".bin") && !n.startsWith("scph")) {
                if (largestBin == null || f.length() > largestBin.length()) largestBin = f;
            }
        }
        return largestBin;
    }

    private void copyUriToFile(ContentResolver cr, Uri uri, File dst) throws Exception {
        byte[] buf = new byte[65536];
        try (InputStream in = cr.openInputStream(uri);
             OutputStream out = new FileOutputStream(dst)) {
            if (in == null) return;
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private void unzipUri(ContentResolver cr, Uri uri, File outDir) throws Exception {
        byte[] buf = new byte[65536];
        try (InputStream in = cr.openInputStream(uri);
             ZipInputStream zis = new ZipInputStream(in)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String baseName = new File(entry.getName()).getName();
                File outFile = new File(outDir, baseName);
                try (OutputStream out = new FileOutputStream(outFile)) {
                    int n;
                    while ((n = zis.read(buf)) > 0) out.write(buf, 0, n);
                }
                zis.closeEntry();
            }
        }
    }

    private void cleanDir(File dir) {
        if (!dir.exists()) return;
        File[] list = dir.listFiles();
        if (list != null) {
            for (File f : list) {
                if (f.isDirectory()) cleanDir(f);
                else f.delete();
            }
        }
    }

    private void setStatus(String msg) {
        runOnUiThread(() -> statusText.setText(msg));
    }

    private int dp(int v) {
                return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void hideSystemUI() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUI();
    }

    @Override
    protected void onPause() {
        super.onPause();
        bridge.setPaused(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUI();
        bridge.setPaused(false);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (gameStarted) {
            bridge.stop();
            bridge.releaseAudio();
            gameStarted = false;
        }
    }

    static class GamepadView extends View {
        interface Listener { void onButtonsChanged(int mask); }

        private static final int BIT_B = 0;
        private static final int BIT_Y = 1;
        private static final int BIT_SELECT = 2;
        private static final int BIT_START = 3;
        private static final int BIT_UP = 4;
        private static final int BIT_DOWN = 5;
        private static final int BIT_LEFT = 6;
        private static final int BIT_RIGHT = 7;
        private static final int BIT_A = 8;
        private static final int BIT_X = 9;
        private static final int BIT_L1 = 10;
        private static final int BIT_R1 = 11;
        private static final int BIT_L2 = 12;
        private static final int BIT_R2 = 13;

        private final Listener listener;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int lastMask = 0;

        private float dpadX, dpadY, dpadR;
        private float btnCX, btnCY, btnR, btnSpread;
        private final RectF rL2 = new RectF(), rL1 = new RectF(), rR1 = new RectF(), rR2 = new RectF();
        private final RectF rSel = new RectF(), rSta = new RectF();

        GamepadView(Context ctx, Listener listener) {
            super(ctx);
            this.listener = listener;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(3f);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(Typeface.DEFAULT_BOLD);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            float unit = Math.min(w, h);
            float margin = unit * 0.05f;
            dpadR = unit * 0.19f;
            dpadX = margin + dpadR;
            dpadY = h - margin - dpadR;

            btnR = unit * 0.075f;
            btnSpread = unit * 0.135f;
            btnCX = w - margin - btnSpread - btnR;
            btnCY = h - margin - btnSpread - btnR;

            float bw = unit * 0.18f, bh = unit * 0.095f;
            rL2.set(margin, margin, margin + bw, margin + bh);
            rL1.set(margin, margin + bh + margin * 0.5f, margin + bw, margin + bh * 2 + margin * 0.5f);
            rR2.set(w - margin - bw, margin, w - margin, margin + bh);
            rR1.set(w - margin - bw, margin + bh + margin * 0.5f, w - margin, margin + bh * 2 + margin * 0.5f);

            float sw = unit * 0.16f, sh = unit * 0.075f;
            rSel.set(w * 0.5f - sw - margin * 0.5f, h - sh - margin * 0.6f, w * 0.5f - margin * 0.5f, h - margin * 0.6f);
            rSta.set(w * 0.5f + margin * 0.5f, h - sh - margin * 0.6f, w * 0.5f + sw + margin * 0.5f, h - margin * 0.6f);
            text.setTextSize(unit * 0.048f);
        }

        private void drawCircleBtn(Canvas c, float cx, float cy, float r, String label, int activeColor, boolean active) {
            fill.setColor(active ? Color.argb(180, Color.red(activeColor), Color.green(activeColor), Color.blue(activeColor))
                                 : Color.argb(95, 25, 25, 35));
            c.drawCircle(cx, cy, r, fill);
            stroke.setColor(Color.argb(170, Color.red(activeColor), Color.green(activeColor), Color.blue(activeColor)));
            c.drawCircle(cx, cy, r, stroke);
            text.setColor(Color.argb(230, 255, 255, 255));
            Paint.FontMetrics fm = text.getFontMetrics();
            c.drawText(label, cx, cy - (fm.ascent + fm.descent) * 0.5f, text);
        }

        private void drawRectBtn(Canvas c, RectF r, String label, boolean active) {
            fill.setColor(active ? Color.argb(185, 220, 60, 80) : Color.argb(95, 25, 25, 35));
            c.drawRoundRect(r, 16f, 16f, fill);
            stroke.setColor(Color.argb(150, 220, 220, 235));
            c.drawRoundRect(r, 16f, 16f, stroke);
            text.setColor(Color.argb(225, 255, 255, 255));
            Paint.FontMetrics fm = text.getFontMetrics();
            c.drawText(label, r.centerX(), r.centerY() - (fm.ascent + fm.descent) * 0.5f, text);
        }

        @Override
        protected void onDraw(Canvas c) {
            fill.setColor(Color.argb(85, 25, 25, 35));
            c.drawCircle(dpadX, dpadY, dpadR, fill);
            stroke.setColor(Color.argb(140, 220, 220, 235));
            c.drawCircle(dpadX, dpadY, dpadR, stroke);

            float dOff = dpadR * 0.52f;
            float dr = dpadR * 0.30f;
            drawCircleBtn(c, dpadX, dpadY - dOff, dr, "▲", Color.WHITE, (lastMask & (1 << BIT_UP)) != 0);
            drawCircleBtn(c, dpadX, dpadY + dOff, dr, "▼", Color.WHITE, (lastMask & (1 << BIT_DOWN)) != 0);
            drawCircleBtn(c, dpadX - dOff, dpadY, dr, "◀", Color.WHITE, (lastMask & (1 << BIT_LEFT)) != 0);
            drawCircleBtn(c, dpadX + dOff, dpadY, dr, "▶", Color.WHITE, (lastMask & (1 << BIT_RIGHT)) != 0);

            drawCircleBtn(c, btnCX, btnCY - btnSpread, btnR, "△", Color.rgb(60, 210, 140), (lastMask & (1 << BIT_X)) != 0);
            drawCircleBtn(c, btnCX + btnSpread, btnCY, btnR, "○", Color.rgb(240, 85, 95), (lastMask & (1 << BIT_A)) != 0);
            drawCircleBtn(c, btnCX, btnCY + btnSpread, btnR, "✕", Color.rgb(95, 165, 255), (lastMask & (1 << BIT_B)) != 0);
            drawCircleBtn(c, btnCX - btnSpread, btnCY, btnR, "□", Color.rgb(225, 120, 220), (lastMask & (1 << BIT_Y)) != 0);

            drawRectBtn(c, rL2, "L2", (lastMask & (1 << BIT_L2)) != 0);
            drawRectBtn(c, rL1, "L1", (lastMask & (1 << BIT_L1)) != 0);
            drawRectBtn(c, rR2, "R2", (lastMask & (1 << BIT_R2)) != 0);
            drawRectBtn(c, rR1, "R1", (lastMask & (1 << BIT_R1)) != 0);
            drawRectBtn(c, rSel, "SELECT", (lastMask & (1 << BIT_SELECT)) != 0);
            drawRectBtn(c, rSta, "START", (lastMask & (1 << BIT_START)) != 0);
        }

        private boolean hitCircle(float x, float y, float cx, float cy, float r) {
            float dx = x - cx, dy = y - cy;
            return dx * dx + dy * dy <= r * r;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int action = e.getActionMasked();
            int upIdx = (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP)
                    ? e.getActionIndex() : -1;
            int mask = 0;

            if (action != MotionEvent.ACTION_CANCEL) {
                for (int i = 0; i < e.getPointerCount(); i++) {
                    if (i == upIdx) continue;
                    float x = e.getX(i);
                    float y = e.getY(i);

                    float dx = x - dpadX, dy = y - dpadY;
                    if (dx * dx + dy * dy <= (dpadR * 1.25f) * (dpadR * 1.25f)) {
                        float dead = dpadR * 0.25f;
                        if (dy < -dead) mask |= (1 << BIT_UP);
                        if (dy > dead) mask |= (1 << BIT_DOWN);
                        if (dx < -dead) mask |= (1 << BIT_LEFT);
                        if (dx > dead) mask |= (1 << BIT_RIGHT);
                    }

                    float hitR = btnR * 1.35f;
                    if (hitCircle(x, y, btnCX, btnCY - btnSpread, hitR)) mask |= (1 << BIT_X);
                    if (hitCircle(x, y, btnCX + btnSpread, btnCY, hitR)) mask |= (1 << BIT_A);
                    if (hitCircle(x, y, btnCX, btnCY + btnSpread, hitR)) mask |= (1 << BIT_B);
                    if (hitCircle(x, y, btnCX - btnSpread, btnCY, hitR)) mask |= (1 << BIT_Y);

                    if (rL2.contains(x, y)) mask |= (1 << BIT_L2);
                    if (rL1.contains(x, y)) mask |= (1 << BIT_L1);
                    if (rR2.contains(x, y)) mask |= (1 << BIT_R2);
                    if (rR1.contains(x, y)) mask |= (1 << BIT_R1);
                    if (rSel.contains(x, y)) mask |= (1 << BIT_SELECT);
                    if (rSta.contains(x, y)) mask |= (1 << BIT_START);
                }
            }

            if (mask != lastMask) {
                lastMask = mask;
                listener.onButtonsChanged(mask);
                invalidate();
            }
            return true;
        }
    }
}
