package com.doa.ps1;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

class RetroBridge {
    static {
        System.loadLibrary("retro_bridge");
    }

    private AudioTrack track;
    private int currentRate = 0;
    private int currentBufferMs = 0;
    private volatile int bufferMs = 80;
    private volatile float volume = 1f;
    private volatile boolean fastForward = false;

    native boolean start(String corePath, String gamePath, String sysDir, String saveDir);
    native void setSurface(Object surface);
    native void setOption(String key, String value);
    native void setButtons(int mask);
    native void setPaused(boolean paused);
    native void reset();
    native void saveState(int slot);
    native void loadState(int slot);
    native void dumpRam(String path);
    native int takeFrameCount();
    native void stop();
    native void startNetplay(int fd, boolean host, int delay);
    native int netStatus();
    native boolean netActive();
    native void setCheats(String[] codes);

    void setVolume(int percent) {
        volume = Math.max(0, Math.min(100, percent)) / 100f;
        AudioTrack t = track;
        if (t != null) t.setVolume(volume);
    }

    void setBufferMs(int ms) {
        bufferMs = ms;
    }

    void setFastForward(boolean on) {
        fastForward = on;
    }

    boolean isFastForward() {
        return fastForward;
    }

    synchronized void initAudio(int sampleRate) {
        if (sampleRate <= 0) sampleRate = 44100;
        if (track != null && currentRate == sampleRate && currentBufferMs == bufferMs) return;
        releaseAudio();
        int minBuf = AudioTrack.getMinBufferSize(sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        int ms = bufferMs;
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
                .setBufferSizeInBytes(Math.max(minBuf, sampleRate * ms / 1000 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        track.setVolume(volume);
        track.play();
        currentRate = sampleRate;
        currentBufferMs = ms;
    }

    // Dipanggil dari thread emulator
    void writeAudio(short[] samples, int count) {
        if (fastForward) return;
        if (currentBufferMs != bufferMs && currentRate > 0) initAudio(currentRate);
        AudioTrack t = track;
        if (t != null && count > 0) t.write(samples, 0, count, AudioTrack.WRITE_BLOCKING);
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
