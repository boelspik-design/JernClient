package com.jernclient.perf;

import net.minecraft.client.MinecraftClient;

import java.util.Arrays;

/** Lightweight frame-time and memory monitor. Fed once per rendered HUD frame. */
public final class PerfMonitor {
    private static final long[] BUF = new long[240];
    private static int idx;
    private static int count;
    private static long last;

    private PerfMonitor() {}

    public static void frame() {
        long now = System.nanoTime();
        if (last != 0) {
            long dt = now - last;
            if (dt > 0 && dt < 1_000_000_000L) {
                BUF[idx] = dt;
                idx = (idx + 1) % BUF.length;
                count = Math.min(count + 1, BUF.length);
            }
        }
        last = now;
    }

    public static int fps() { return MinecraftClient.getInstance().getCurrentFps(); }

    public static double avgFrameMs() {
        if (count == 0) return 0;
        long sum = 0;
        for (int i = 0; i < count; i++) sum += BUF[i];
        return sum / (double) count / 1_000_000.0;
    }

    /** Average FPS of the slowest 1% of recorded frames. */
    public static int onePercentLowFps() {
        if (count == 0) return 0;
        long[] copy = Arrays.copyOf(BUF, count);
        Arrays.sort(copy);
        int n = Math.max(1, count / 100);
        long sum = 0;
        for (int i = count - n; i < count; i++) sum += copy[i];
        double avg = sum / (double) n;
        return (int) Math.round(1_000_000_000.0 / avg);
    }

    public static long usedMemoryMb() {
        Runtime r = Runtime.getRuntime();
        return (r.totalMemory() - r.freeMemory()) / (1024 * 1024);
    }

    public static long maxMemoryMb() { return Runtime.getRuntime().maxMemory() / (1024 * 1024); }

    /** Most recent frame times in ms, oldest first. */
    public static float[] recentMs(int n) {
        n = Math.min(n, count);
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            int pos = (idx - n + i + BUF.length * 2) % BUF.length;
            out[i] = BUF[pos] / 1_000_000f;
        }
        return out;
    }
}
