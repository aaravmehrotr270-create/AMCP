package io.github.amcp;

/** Wall-clock server TPS sampled from ServerTickEvent.Post. */
public final class TpsSampler {
    private long windowStartNanos = -1;
    private int ticks;
    private double tps = 20.0;

    public void tick(long nowNanos) {
        if (windowStartNanos < 0) {
            windowStartNanos = nowNanos;
            ticks = 0;
            return;
        }
        ticks++;
        long elapsed = nowNanos - windowStartNanos;
        if (elapsed >= 1_000_000_000L) {
            tps = ticks * 1_000_000_000.0 / elapsed;
            ticks = 0;
            windowStartNanos = nowNanos;
        }
    }

    public double tps() {
        return tps;
    }

    public int ticksInWindow() {
        return ticks;
    }
}
