package com.doa.ps1;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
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

public class MainActivity extends Activity {
    private static final int REQ_FOLDER = 101;
    private static final String PREFS = "doa_prefs";
    private static final String KEY_GAME = "game_path";

    private final RetroBridge bridge = new RetroBridge();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private SurfaceView surfaceView;
    private GamepadView pad;
    private LinearLayout launcher, topBar;
    private TextView status, fpsText;
    private Button pickBtn;
    private Thread startThread;
    private String pendingGame;
    private boolean gameStarted, surfaceReady;
    private volatile boolean usingSwan = true;
    private volatile String coreName = "SwanStation";

    private final Runnable fpsTick = new Runnable() {
        @Override
        public void run() {
            int frames = bridge.takeFrameCount();
            fpsText.setText("FPS " + frames + " | " + coreName);
            if (!bridge.netActive()) Netplay.releaseWifi();
            if (bridge.netStatus() < 0) {
                toast("Mabar terputus");
                Cheats.apply(MainActivity.this, bridge);
            }
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        DoaLog.install(this);
        DoaLog.saveAsync(this); // ikut menyimpan jejak crash sebelumnya
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams wlp = getWindow().getAttributes();
            wlp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(wlp);
        }
        hideSystemUI();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surfaceView = new SurfaceView(this) {
            @Override
            protected void onMeasure(int ws, int hs) {
                int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
                float ratio = !"PCSX".equals(coreName) ? GraphicsSettings.displayRatio(getContext()) : 4f / 3f;
                int tw = (int) (h * ratio), th = h;
                if (tw > w) {
                    tw = w;
                    th = (int) (w / ratio);
                }
                setMeasuredDimension(tw, th);
            }
        };
        root.addView(surfaceView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                surfaceReady = true;
                bridge.setSurface(holder.getSurface());
                if (pendingGame != null) {
                    String path = pendingGame;
                    pendingGame = null;
                    startCore(path);
                }
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
                bridge.setSurface(holder.getSurface());
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                surfaceReady = false;
                bridge.setSurface(null);
            }
        });

        pad = new GamepadView(this, bridge::setButtons);
        root.addView(pad, new FrameLayout.LayoutParams(-1, -1));

        topBar = new LinearLayout(this);
        topBar.addView(button("SAVE", v -> {
            if (netBlocked()) return;
            bridge.saveState(AppSettings.slot(this));
            toast("Simpan slot " + AppSettings.slot(this));
        }));
        topBar.addView(button("LOAD", v -> {
            if (netBlocked()) return;
            bridge.loadState(AppSettings.slot(this));
            toast("Muat slot " + AppSettings.slot(this));
        }));
        topBar.addView(button("FF", v -> {
            if (netBlocked()) return;
            bridge.setFastForward(!bridge.isFastForward());
            toast(bridge.isFastForward() ? "Fast forward aktif" : "Fast forward mati");
        }));
        topBar.addView(button("MENU", v -> showMenu()));
        root.addView(topBar, new FrameLayout.LayoutParams(-2, -2,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL));

        fpsText = new TextView(this);
        fpsText.setTextColor(Color.GREEN);
        fpsText.setTextSize(11f);
        FrameLayout.LayoutParams fpsLp = new FrameLayout.LayoutParams(-2, -2,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        fpsLp.topMargin = dp(40);
        root.addView(fpsText, fpsLp);

        launcher = new LinearLayout(this);
        launcher.setOrientation(LinearLayout.VERTICAL);
        launcher.setGravity(Gravity.CENTER);
        launcher.setBackgroundColor(Color.rgb(16, 16, 24));
        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(24), dp(12), dp(24), dp(12));
        status.setText("Pilih folder berisi game PS1 dan BIOS");
        launcher.addView(status);
        pickBtn = button("PILIH FOLDER DOA_PS1", v -> openPicker());
        launcher.addView(pickBtn);
        root.addView(launcher, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);
        showGameUi(false);

        String saved = prefs().getString(KEY_GAME, null);
        if (saved != null && new File(saved).exists()) {
            showGameUi(true);
            pendingGame = saved;
        }
        handler.post(fpsTick);
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private void showGameUi(boolean game) {
        launcher.setVisibility(game ? View.GONE : View.VISIBLE);
        pad.setVisibility(game ? View.VISIBLE : View.GONE);
        topBar.setVisibility(game ? View.VISIBLE : View.GONE);
        fpsText.setVisibility(game && AppSettings.showFps(this) ? View.VISIBLE : View.GONE);
    }

    private Button button(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(11f);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.argb(140, 60, 30, 50));
        b.setPadding(dp(12), dp(4), dp(12), dp(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(34));
        lp.setMargins(dp(4), dp(4), dp(4), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        return b;
    }

    // Aksi yang bikin kedua HP beda kondisi dimatikan saat mabar
    private boolean netBlocked() {
        if (!bridge.netActive()) return false;
        toast("Tidak bisa dipakai saat mabar");
        return true;
    }

    private void showMenu() {
        String[] items = {"Lanjut Main", "Setting Grafis", "Setting Aplikasi", "Reset Game",
                "Pilih Ulang Folder", "Sembunyikan / Tampilkan Tombol", "Cheat", "Tekstur", "Mabar", "Simpan Log", "Keluar", "Daftar File Disc", "Ambil RAM (rangka)"};
        new AlertDialog.Builder(this)
                .setTitle("Pause")
                .setItems(items, (d, i) -> {
                    if (i == 1) {
                        GraphicsSettings.show(this, bridge::setOption, surfaceView::requestLayout);
                    } else if (i == 2) {
                        AppSettings.show(this, bridge, pad, () -> showGameUi(true));
                    } else if (i == 3) {
                        if (!netBlocked()) bridge.reset();
                    } else if (i == 4) {
                        openPicker();
                    } else if (i == 5) {
                        pad.setVisibility(pad.getVisibility() == View.VISIBLE
                                ? View.GONE : View.VISIBLE);
                    } else if (i == 6) {
                        if (!netBlocked()) Cheats.show(this, bridge);
                    } else if (i == 7) {
                        Textures.show(this);
                    } else if (i == 8) {
                        if (!"SwanStation".equals(coreName)) {
                            toast("Matikan Mode Tekstur dulu untuk mabar");
                        } else if (bridge.netActive()) {
                            toast("Mabar sedang berjalan");
                        } else {
                            Netplay.show(this, bridge);
                        }
                    } else if (i == 9) {
                        DoaLog.saveAndTell(this);
                    } else if (i == 10) {
                        finish();
                    } else if (i == 11) {
                        DiscList.run(this);
                    } else if (i == 12) {
                        DiscList.dumpRam(this, bridge);
                    }
                })
                .show();
    }

    @Override
    public void onBackPressed() {
        if (launcher.getVisibility() == View.VISIBLE) super.onBackPressed();
        else showMenu();
    }

    private void openPicker() {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) return;
        String current = prefs().getString(KEY_GAME, null);
        if (current != null && Textures.onResult(this, request, data.getData(), new File(current))) return;
        if (request != REQ_FOLDER) return;
        Uri tree = data.getData();
        Textures.rememberFolder(this, tree);
        stopCore();
        showGameUi(false);
        pickBtn.setEnabled(false);
        status.setText("Memeriksa folder...");
        new Thread(() -> {
            try {
                Backup.restore(this, tree);
                File game = GameImporter.run(getContentResolver(), tree, getFilesDir(),
                        msg -> runOnUiThread(() -> status.setText(msg)));
                prefs().edit().putString(KEY_GAME, game.getAbsolutePath()).apply();
                runOnUiThread(() -> {
                    pickBtn.setEnabled(true);
                    showGameUi(true);
                    if (surfaceReady) startCore(game.getAbsolutePath());
                    else pendingGame = game.getAbsolutePath();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    pickBtn.setEnabled(true);
                    status.setText("Gagal: " + e.getMessage());
                });
            }
        }).start();
    }

    private String corePath(String name) {
        return new File(getApplicationInfo().nativeLibraryDir,
                "lib" + name + "_libretro_android.so").getAbsolutePath();
    }

    private void startCore(String game) {
        if (gameStarted) return;
        gameStarted = true;
        usingSwan = true;
        surfaceView.requestLayout();
        File sys = new File(getFilesDir(), "system");
        File saves = new File(getFilesDir(), "saves");
        sys.mkdirs();
        saves.mkdirs();
        GraphicsSettings.applyAll(this, bridge::setOption);
        AppSettings.applyAll(this, bridge, pad);
        Cheats.apply(this, bridge);
        boolean texture = Textures.enabled(this);
        if (texture) {
            Textures.apply(this, bridge, new File(game));
            usingSwan = false;
            coreName = "Beetle HW";
            surfaceView.requestLayout();
        }
        startThread = new Thread(() -> {
            boolean ok = false;
            if (texture) {
                coreName = "Beetle HW";
                ok = bridge.start(corePath("mednafen_psx_hw"), game,
                        sys.getAbsolutePath(), saves.getAbsolutePath());
                if (!ok) runOnUiThread(() -> toast("Mode tekstur (Vulkan) gagal"));
            }
            if (!ok) {
                usingSwan = true;
                coreName = "SwanStation";
                ok = bridge.start(corePath("swanstation"), game,
                        sys.getAbsolutePath(), saves.getAbsolutePath());
                runOnUiThread(() -> surfaceView.requestLayout());
            }
            if (!ok) {
                usingSwan = false;
                coreName = "PCSX";
                ok = bridge.start(corePath("pcsx_rearmed"), game,
                        sys.getAbsolutePath(), saves.getAbsolutePath());
                if (ok) runOnUiThread(() -> {
                    surfaceView.requestLayout();
                    toast("SwanStation gagal, memakai PCSX");
                });
            }
            if (!ok) runOnUiThread(() -> {
                gameStarted = false;
                showGameUi(false);
                status.setText("Gagal memuat game");
            });
        });
        startThread.start();
    }

    private void stopCore() {
        if (startThread != null) {
            try { startThread.join(); } catch (InterruptedException ignored) {}
            startThread = null;
        }
        bridge.stop();
        bridge.releaseAudio();
        gameStarted = false;
        pendingGame = null;
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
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

    // Dialog mengambil fokus, jadi game otomatis pause
    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        bridge.setPaused(!focus);
        if (focus) hideSystemUI();
    }

    @Override
    protected void onPause() {
        super.onPause();
        bridge.setPaused(true);
    }

    @Override
    protected void onStop() {
        super.onStop();
        DoaLog.saveAsync(this);
        Backup.exportAsync(this);
        String game = prefs().getString(KEY_GAME, null);
        if (game != null) Textures.autoSync(this, new File(game));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(fpsTick);
        stopCore();
    }
}
