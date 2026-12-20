package com.jernclient.basefinder;

public final class Finding {
    public String dimKey = "minecraft:overworld";
    public int x, y = 64, z;               // hot spot (strongest block)
    public int cx, cz;                     // centre of the whole area, in blocks
    public int minX, minZ, maxX, maxZ;     // block bounds of the covered chunks
    public float score;
    public float confidence;
    public float discount;
    public String type = "Possible base";
    public int chunks;
    public final float[] cats = new float[Cat.N];
    public boolean saved;
    public long time;

    public double distanceTo(double px, double pz) {
        double dx = cx - px, dz = cz - pz;
        return Math.sqrt(dx * dx + dz * dz);
    }
}
