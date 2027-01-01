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
        return Math.round(v * getResources().getDisplayMetrics().densi
