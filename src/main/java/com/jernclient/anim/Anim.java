package com.jernclient.anim;

/** Time-based eased value. Frame-rate independent; updates itself lazily on get(). */
public final class Anim {
    private float value;
    private float target;
    private long last = System.nanoTime();
    private final float speed;

    public Anim(float initial) { this(initial, 14f); }

    public Anim(float initial, float speed) {
        this.value = initial;
        this.target = initial;
        this.speed = speed;
    }

    public void set(float target) { this.target = target; }

    public void snap(float v) { this.value = v; this.target = v; }

    public float target() { return target; }

    public float get() {
        long now = System.nanoTime();
        float dt = Math.min(0.1f, (now - last) / 1_000_000_000f);
        last = now;
        if (value != target) {
            value += (target - value) * (1f - (float) Math.exp(-speed * dt));
            if (Math.abs(target - value) < 0.002f) value = target;
        }
        return value;
    }

    public static float easeOutCubic(float t) {
        t = Math.max(0f, Math.min(1f, t));
        float u = 1f - t;
        return 1f - u * u * u;
    }
}
