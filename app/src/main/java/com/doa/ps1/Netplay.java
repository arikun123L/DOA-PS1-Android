package com.doa.ps1;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.text.InputType;
import android.widget.EditText;
import android.widget.Toast;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Collections;

/** Menyambungkan dua HP (WiFi yang sama atau ZeroTier). Sinkronisasi ada di native. */
final class Netplay {
    private static final int PORT = 55355;
    private static int delay = 0;
    private static WifiManager.WifiLock wifiLock;

    // Mencegah WiFi hemat daya, penyebab umum paket telat
    private static void lockWifi(Activity a) {
        releaseWifi();
        WifiManager wm = (WifiManager) a.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        int mode = Build.VERSION.SDK_INT >= 29
                ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
        wifiLock = wm.createWifiLock(mode, "doa-mabar");
        wifiLock.acquire();
    }

    static void releaseWifi() {
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        wifiLock = null;
    }

    static void show(Activity a, RetroBridge bridge) {
        new AlertDialog.Builder(a)
                .setTitle("Mabar")
                .setItems(new String[]{"Buat Room (jadi P1)", "Gabung (jadi P2)"}, (d, i) -> {
                    if (i == 0) chooseDelay(a, bridge);
                    else join(a, bridge);
                })
                .show();
    }

    private static void chooseDelay(Activity a, RetroBridge bridge) {
        int[] values = {0, 3, 6, 12, 20};
        String[] labels = {"Otomatis sesuai ping (disarankan)", "3 (WiFi bagus)",
                "6 (WiFi biasa)", "12 (online)", "20 (ping tinggi)"};
        new AlertDialog.Builder(a)
                .setTitle("Delay input")
                .setItems(labels, (d, i) -> {
                    delay = values[i];
                    host(a, bridge);
                })
                .show();
    }

    private static void host(Activity a, RetroBridge bridge) {
        ServerSocket server;
        try {
            server = new ServerSocket(PORT);
        } catch (IOException e) {
            toast(a, "Gagal membuat room: " + e.getMessage());
            return;
        }
        AlertDialog wait = new AlertDialog.Builder(a)
                .setTitle("Menunggu teman...")
                .setMessage("Beri salah satu IP ini ke temanmu:\n" + addresses())
                .setNegativeButton("Batal", null)
                .setCancelable(false)
                .create();
        // Menutup dialog (Batal) ikut menutup server
        wait.setOnDismissListener(d -> close(server));
        wait.show();
        new Thread(() -> {
            try (Socket s = server.accept()) {
                connected(a, bridge, s, true);
                a.runOnUiThread(wait::dismiss);
            } catch (IOException ignored) {
                // dibatalkan
            } finally {
                close(server);
            }
        }).start();
    }

    private static void join(Activity a, RetroBridge bridge) {
        EditText ip = new EditText(a);
        ip.setHint("IP host, contoh 192.168.1.5");
        ip.setInputType(InputType.TYPE_CLASS_PHONE);
        new AlertDialog.Builder(a)
                .setTitle("Gabung Room")
                .setView(ip)
                .setNegativeButton("Batal", null)
                .setPositiveButton("Gabung", (d, w) -> {
                    String address = ip.getText().toString().trim();
                    toast(a, "Menyambung...");
                    new Thread(() -> {
                        try (Socket s = new Socket()) {
                            s.connect(new InetSocketAddress(address, PORT), 8000);
                            connected(a, bridge, s, false);
                        } catch (Exception e) {
                            a.runOnUiThread(() -> toast(a, "Gagal tersambung"));
                        }
                    }).start();
                })
                .show();
    }

    /** Serahkan salinan file descriptor ke native; socket Java boleh ditutup. */
    private static void connected(Activity a, RetroBridge bridge, Socket s, boolean host)
            throws IOException {
        s.setTcpNoDelay(true);
        int fd = ParcelFileDescriptor.fromSocket(s).detachFd();
        a.runOnUiThread(() -> {
            bridge.setCheats(new String[0]);
            bridge.setFastForward(false);
            lockWifi(a);
            bridge.startNetplay(fd, host, delay);
            toast(a, "Tersambung, menyinkronkan... tunggu sebentar");
        });
    }

    private static String addresses() {
        StringBuilder out = new StringBuilder();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress ad : Collections.list(n.getInetAddresses())) {
                    if (ad instanceof Inet4Address) {
                        out.append(ad.getHostAddress()).append("  (").append(n.getName()).append(")\n");
                    }
                }
            }
        } catch (Exception ignored) {}
        return out.length() == 0 ? "Tidak ada jaringan" : out.toString();
    }

    private static void close(ServerSocket server) {
        try { server.close(); } catch (IOException ignored) {}
    }

    private static void toast(Activity a, String msg) {
        Toast.makeText(a, msg, Toast.LENGTH_SHORT).show();
    }
}
